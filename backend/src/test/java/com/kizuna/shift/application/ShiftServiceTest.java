package com.kizuna.shift.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.kizuna.cast.domain.CastEnrollment;
import com.kizuna.cast.domain.CastEnrollmentRepository;
import com.kizuna.cast.domain.CastProfile;
import com.kizuna.cast.domain.CastProfileRepository;
import com.kizuna.settings.application.BusinessDateService;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ResourceLockedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shift.api.dto.ShiftCreateRequest;
import com.kizuna.shift.api.dto.ShiftUpdateRequest;
import com.kizuna.shift.application.ShiftViews.PublicShift;
import com.kizuna.shift.application.ShiftViews.ShiftView;
import com.kizuna.shift.domain.AttendanceRepository;
import com.kizuna.shift.domain.Shift;
import com.kizuna.shift.domain.ShiftRepository;
import com.kizuna.shift.domain.ShiftRequestRepository;
import com.kizuna.shift.domain.ShiftStatus;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.user.application.BusinessAudit;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class ShiftServiceTest {

  @Mock private ShiftRepository shiftRepository;
  @Mock private AttendanceRepository attendanceRepository;
  @Mock private CastEnrollmentRepository enrollments;
  @Mock private StoreRepository storeRepository;
  @Mock private CastProfileRepository castRepository;
  @Mock private BusinessDateService businessDateService;

  @Mock private BusinessAudit audit;

  @Mock private ShiftRequestRepository requests;

  @InjectMocks private ShiftService shiftService;

  private static final long ACTOR_ID = 42L;
  private static final Long STORE_ID = 1L;
  private static final long VERSION = 3L;
  private static final String DUPLICATE_SLOT = "同じキャストの同じ日時のシフトが既に登録されています";

  private CastEnrollment enrollment(String id) {
    CastEnrollment enrollment = CastEnrollment.builder().build();
    enrollment.setId(id);
    return enrollment;
  }

  private ShiftCreateRequest validCreateRequest() {
    ShiftCreateRequest req = new ShiftCreateRequest();
    req.setCastId("c1");
    req.setWorkDate(LocalDate.of(2026, 7, 8));
    req.setStartTime(LocalTime.of(18, 0));
    req.setEndTime(LocalTime.of(23, 0));
    return req;
  }

  @Test
  void list_returnsShiftsInRange() {
    LocalDate from = LocalDate.of(2026, 7, 1);
    LocalDate to = LocalDate.of(2026, 7, 31);
    Shift s = Shift.builder().castId("c1").build();

    when(shiftRepository.findByStoreIdAndWorkDateBetween(STORE_ID, from, to))
        .thenReturn(List.of(s));

    List<ShiftView> result = shiftService.list(STORE_ID, from, to);
    assertThat(result).hasSize(1);
    assertThat(result.get(0).shift()).isSameAs(s);
  }

  @Test
  void create_savesAndReturns() {
    ShiftCreateRequest req = validCreateRequest();
    when(enrollments.findByIdAndStoreIdForUpdate("c1", STORE_ID))
        .thenReturn(Optional.of(enrollment("c1")));
    when(shiftRepository.save(any()))
        .thenAnswer(
            i -> {
              Shift s = i.getArgument(0);
              s.setId("s_new");
              return s;
            });

    ShiftView res = shiftService.create(STORE_ID, req.command(), ACTOR_ID);
    var locks = inOrder(storeRepository, enrollments);
    locks.verify(storeRepository).lockAgainstDeletion(STORE_ID);
    locks.verify(enrollments).findByIdAndStoreIdForUpdate("c1", STORE_ID);
    Shift entity = res.shift();
    assertThat(entity.getId()).isEqualTo("s_new");
    assertThat(entity.getCreatedBy()).as("作成の実行者は渡された利用者 ID であること").isEqualTo(ACTOR_ID);
    assertThat(entity.getUpdatedBy()).as("書き換えの実行者は作成時には無い").isNull();
    assertThat(entity.getStoreId()).as("店舗 id を生成時に明示設定すること").isEqualTo(STORE_ID);
    assertThat(entity.getStatus()).as("status の省略は下書きで出生させること").isEqualTo(ShiftStatus.TENTATIVE);
    assertThat(entity.isPublished()).as("公開可否の省略は公開可で出生させること").isTrue();
  }

  @Test
  void create_keepsTheRequestedStatusAndPublication() {
    ShiftCreateRequest req = validCreateRequest();
    req.setStatus(ShiftStatus.CONFIRMED);
    req.setPublished(false);
    when(enrollments.findByIdAndStoreIdForUpdate("c1", STORE_ID))
        .thenReturn(Optional.of(enrollment("c1")));
    when(shiftRepository.save(any())).thenAnswer(i -> i.getArgument(0));

    Shift entity = shiftService.create(STORE_ID, req.command(), ACTOR_ID).shift();

    assertThat(entity.getStatus()).isEqualTo(ShiftStatus.CONFIRMED);
    assertThat(entity.isPublished()).isFalse();
  }

  @Test
  void create_rejectsWhenEndEqualsStart() {
    ShiftCreateRequest req = validCreateRequest();
    req.setStartTime(LocalTime.of(20, 0));
    req.setEndTime(LocalTime.of(20, 0));

    assertThatThrownBy(() -> shiftService.create(STORE_ID, req.command(), ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("開始時刻と終了時刻");
  }

  @Test
  void create_rejectsWhenCastNotInStore() {
    ShiftCreateRequest req = validCreateRequest();

    when(enrollments.findByIdAndStoreIdForUpdate("c1", STORE_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> shiftService.create(STORE_ID, req.command(), ACTOR_ID))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("キャストが見つかりません");
  }

  @Test
  void create_translatesTheSlotConstraintToADuplicateOfStartTime() {
    ShiftCreateRequest req = validCreateRequest();
    when(enrollments.findByIdAndStoreIdForUpdate("c1", STORE_ID))
        .thenReturn(Optional.of(enrollment("c1")));
    doThrow(slotViolation()).when(shiftRepository).flush();

    assertThatThrownBy(() -> shiftService.create(STORE_ID, req.command(), ACTOR_ID))
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("start_time", DUPLICATE_SLOT)))
        .hasMessage(DUPLICATE_SLOT);
    verifyNoInteractions(audit);
  }

  @Test
  void update_translatesTheSlotConstraintToADuplicateOfStartTime() {
    Shift s = Shift.builder().castId("c1").status(ShiftStatus.TENTATIVE).build();
    s.setId("s1");
    stubAssignee("c1");
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));
    doThrow(slotViolation()).when(shiftRepository).flush();
    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setStartTime(LocalTime.of(10, 0));

    assertThatThrownBy(() -> shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID))
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("start_time", DUPLICATE_SLOT)))
        .hasMessage(DUPLICATE_SLOT);
    verifyNoInteractions(audit);
  }

  private static DataIntegrityViolationException slotViolation() {
    return new DataIntegrityViolationException(
        "flush failed",
        new ConstraintViolationException(
            "duplicate", new SQLException("duplicate"), DbConstraint.UQ_T_SHIFTS_SLOT.sqlName()));
  }

  @Test
  void update_appliesPatchAndSaves() {
    Shift s = Shift.builder().castId("c1").status(ShiftStatus.TENTATIVE).build();
    s.setId("s1");
    stubAssignee("c1");
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));
    when(shiftRepository.save(any())).thenReturn(s);

    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setStatus(ShiftStatus.CONFIRMED);

    ShiftView result = shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID);
    assertThat(result.shift()).isSameAs(s);
    assertThat(s.getStatus()).isEqualTo(ShiftStatus.CONFIRMED);
    assertThat(s.getUpdatedBy()).as("直接編集は updated_by に実行者を印字すること").isEqualTo(ACTOR_ID);
  }

  @Test
  void update_throwsWhenNotFound() {
    when(shiftRepository.findCastIdByIdAndStoreId("missing", STORE_ID))
        .thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                shiftService.update(
                    STORE_ID, "missing", VERSION, new ShiftUpdateRequest().command(), ACTOR_ID))
        .isInstanceOf(NotFoundException.class)
        .hasMessage("シフトが見つかりません: missing");
    verifyNoInteractions(enrollments);
    verify(shiftRepository, never()).findByIdAndStoreIdForUpdate(any(), any());
  }

  @Test
  void update_rejectsWhenCastNotInStore() {
    stubAssignee("c1");
    when(enrollments.findByIdAndStoreIdForUpdate("foreign", STORE_ID)).thenReturn(Optional.empty());
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(shiftWithAttribution())));

    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setCastId("foreign");

    assertThatThrownBy(() -> shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID))
        .isInstanceOf(NotFoundException.class)
        .hasMessage("キャストが見つかりません: foreign");
    verify(shiftRepository, never()).save(any());
  }

  @Test
  @DisplayName("編集は押さえたシフトの版が古ければ、行き先の不在や業務上の拒否より先に 412 で止まること")
  void update_rejectsAStaleVersionBeforeAnyBusinessRejection() {
    stubAssignee("c1");
    when(enrollments.findByIdAndStoreIdForUpdate("foreign", STORE_ID)).thenReturn(Optional.empty());
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(shiftWithAttribution())));
    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setCastId("foreign");
    req.setStartTime(LocalTime.of(23, 0));

    assertThatThrownBy(
            () -> shiftService.update(STORE_ID, "s1", VERSION - 1, req.command(), ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    verify(shiftRepository, never()).save(any());
    verifyNoInteractions(audit, attendanceRepository);
  }

  @Test
  @DisplayName("公開切替は押さえて読んだシフトの版が古ければ 412 で、何も書かないこと")
  void changePublication_rejectsAStaleVersion() {
    Shift shift = shiftWithAttribution();
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(shift)));

    assertThatThrownBy(
            () -> shiftService.changePublication(STORE_ID, "s1", VERSION + 1, false, ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    assertThat(shift.isPublished()).isTrue();
    verify(shiftRepository, never()).save(any());
    verifyNoInteractions(audit);
  }

  @Test
  @DisplayName("今と同じ公開可否の指定は監査を残さず、実行者の印字だけを従来どおり行うこと")
  void changePublication_toTheCurrentValueRecordsNoAudit() {
    Shift shift = shiftWithAttribution();
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(shift)));
    when(shiftRepository.save(shift)).thenReturn(shift);

    shiftService.changePublication(STORE_ID, "s1", VERSION, true, ACTOR_ID);

    assertThat(shift.isPublished()).isTrue();
    assertThat(shift.getUpdatedBy()).isEqualTo(ACTOR_ID);
    verifyNoInteractions(audit);
  }

  @Test
  @DisplayName("削除は版が古ければ、実績の参照による 409 より先に 412 で止まること")
  void delete_rejectsAStaleVersionBeforeTheAttendanceConflict() {
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(shiftWithAttribution())));

    assertThatThrownBy(() -> shiftService.delete(STORE_ID, "s1", VERSION - 1, ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    verify(shiftRepository, never()).delete(any());
    verifyNoInteractions(attendanceRepository, requests, audit);
  }

  @Test
  void update_rejectsWhenEndEqualsStart() {
    Shift s = Shift.builder().castId("c1").build();
    s.setId("s1");
    stubAssignee("c1");
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));

    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setStartTime(LocalTime.of(20, 0));
    req.setEndTime(LocalTime.of(20, 0));

    assertThatThrownBy(() -> shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("開始時刻と終了時刻");
  }

  @Test
  void update_rejectsWhenPartialUpdateMergesToEqualTimes() {
    // 既存 18:00-22:00 に start だけ 22:00 → 既存 end 22:00 とマージで一致 → 拒否
    Shift s =
        Shift.builder()
            .castId("c1")
            .startTime(LocalTime.of(18, 0))
            .endTime(LocalTime.of(22, 0))
            .build();
    s.setId("s1");
    stubAssignee("c1");
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));

    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setStartTime(LocalTime.of(22, 0));

    assertThatThrownBy(() -> shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("開始時刻と終了時刻");
  }

  @Test
  void update_rejectsWorkDateChangeWhenActiveAttendanceExists() {
    Shift s = shiftWithAttribution();
    stubAssignee("c1");
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));
    when(attendanceRepository.hasActiveAttendance(STORE_ID, "s1")).thenReturn(true);

    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setWorkDate(LocalDate.of(2026, 7, 9));

    assertThatThrownBy(() -> shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("勤務日とキャストは変更できません");
    verify(shiftRepository, never()).save(any());
  }

  @Test
  void update_rejectsCastChangeWhenActiveAttendanceExists() {
    Shift s = shiftWithAttribution();
    stubAssignee("c1");
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));
    when(enrollments.findByIdAndStoreIdForUpdate("c2", STORE_ID))
        .thenReturn(Optional.of(enrollment("c2")));
    when(attendanceRepository.hasActiveAttendance(STORE_ID, "s1")).thenReturn(true);

    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setCastId("c2");

    assertThatThrownBy(() -> shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("勤務日とキャストは変更できません");
    verify(shiftRepository, never()).save(any());
  }

  @Test
  void update_allowsTimeAndStatusChangeWhenActiveAttendanceExists() {
    // 実績の有無と無関係に通す面。禁改が時刻・status まで巻き込んでいれば赤になる。
    // 実績「あり」を敷いたうえで通ることが主張なので、短絡で呼ばれない stub は lenient で置く。
    Shift s = shiftWithAttribution();
    stubAssignee("c1");
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));
    lenient().when(attendanceRepository.hasActiveAttendance(STORE_ID, "s1")).thenReturn(true);
    when(shiftRepository.save(any())).thenReturn(s);

    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setStartTime(LocalTime.of(19, 0));
    req.setStatus(ShiftStatus.TENTATIVE);

    shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID);

    assertThat(s.getStartTime()).isEqualTo(LocalTime.of(19, 0));
    assertThat(s.getStatus()).isEqualTo(ShiftStatus.TENTATIVE);
  }

  @Test
  void update_allowsResendingTheSameAttributionWhenActiveAttendanceExists() {
    // 同値の再送は変更ではない。全項目を送り返す客体を禁改が誤って撥ねないこと。
    Shift s = shiftWithAttribution();
    stubAssignee("c1");
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));
    lenient().when(attendanceRepository.hasActiveAttendance(STORE_ID, "s1")).thenReturn(true);
    when(shiftRepository.save(any())).thenReturn(s);

    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setCastId("c1");
    req.setWorkDate(LocalDate.of(2026, 7, 8));

    shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID);

    verify(shiftRepository).save(s);
  }

  @Test
  void update_allowsAttributionChangeWhenAttendanceWasCancelled() {
    // 取消後は変更できる。逃げ道（取消 → 変更 → 再記録）が塞がっていないこと。
    Shift s = shiftWithAttribution();
    stubAssignee("c1");
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));
    when(attendanceRepository.hasActiveAttendance(STORE_ID, "s1")).thenReturn(false);
    when(shiftRepository.save(any())).thenReturn(s);

    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setWorkDate(LocalDate.of(2026, 7, 9));

    shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID);

    assertThat(s.getWorkDate()).isEqualTo(LocalDate.of(2026, 7, 9));
  }

  @Test
  void update_locksTheCurrentCastsEnrollmentBeforeTheShiftOnATimeOnlyEdit() {
    Shift s = shiftWithAttribution();
    stubAssignee("c1");
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));
    when(shiftRepository.save(any())).thenReturn(s);
    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setStartTime(LocalTime.of(19, 0));

    shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID);

    var order = inOrder(shiftRepository, storeRepository, enrollments);
    order.verify(shiftRepository).findCastIdByIdAndStoreId("s1", STORE_ID);
    order.verify(storeRepository).lockAgainstDeletion(STORE_ID);
    order.verify(enrollments).findByIdAndStoreIdForUpdate("c1", STORE_ID);
    order.verify(shiftRepository).findByIdAndStoreIdForUpdate("s1", STORE_ID);
  }

  @Test
  void update_locksBothEnrollmentsInIdOrderWhenTheTargetSortsAfterTheCurrentCast() {
    assertReassignmentLocksInIdOrder("c1", "c2");
  }

  @Test
  void update_locksBothEnrollmentsInIdOrderWhenTheTargetSortsBeforeTheCurrentCast() {
    assertReassignmentLocksInIdOrder("c2", "c1");
  }

  /** 逆向きの付け替え同士が在籍行で環にならないよう、押さえる順は今のキャストか行き先かに依らず id 順である。 */
  private void assertReassignmentLocksInIdOrder(String current, String destination) {
    Shift s = Shift.builder().castId(current).status(ShiftStatus.TENTATIVE).build();
    s.setId("s1");
    stubAssignee(current);
    when(enrollments.findByIdAndStoreIdForUpdate(destination, STORE_ID))
        .thenReturn(Optional.of(enrollment(destination)));
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));
    when(shiftRepository.save(any())).thenReturn(s);
    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setCastId(destination);

    shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID);

    var order = inOrder(enrollments, shiftRepository);
    order.verify(enrollments).findByIdAndStoreIdForUpdate("c1", STORE_ID);
    order.verify(enrollments).findByIdAndStoreIdForUpdate("c2", STORE_ID);
    order.verify(shiftRepository).findByIdAndStoreIdForUpdate("s1", STORE_ID);
    assertThat(s.getCastId()).isEqualTo(destination);
  }

  @Test
  void update_isLockedWhenTheCastChangedBetweenThePreviewAndTheLockedRead() {
    // 下見は c1 を読んだが、押さえて読んだ時には c9 へ付け替えが確定している。
    Shift s = Shift.builder().castId("c9").startTime(LocalTime.of(18, 0)).build();
    s.setId("s1");
    stubAssignee("c1");
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(s)));
    ShiftUpdateRequest req = new ShiftUpdateRequest();
    req.setStartTime(LocalTime.of(19, 0));

    assertThatThrownBy(() -> shiftService.update(STORE_ID, "s1", VERSION, req.command(), ACTOR_ID))
        .isInstanceOf(ResourceLockedException.class)
        .hasMessage("同じシフトへの別の変更と競合しました。時間をおいて再試行してください");
    assertThat(s.getStartTime()).isEqualTo(LocalTime.of(18, 0));
    verify(shiftRepository, never()).save(any());
    verifyNoInteractions(audit);
  }

  @Test
  void delete_removes() {
    Shift shift = Shift.builder().build();
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(shift)));
    shiftService.delete(STORE_ID, "s1", VERSION, ACTOR_ID);
    verify(shiftRepository).delete(shift);
  }

  @Test
  void delete_rejectsWhenAnyAttendanceReferencesTheShift() {
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(Shift.builder().build())));
    when(attendanceRepository.existsByStoreIdAndShiftId(STORE_ID, "s1")).thenReturn(true);

    assertThatThrownBy(() -> shiftService.delete(STORE_ID, "s1", VERSION, ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("実績が記録されているシフトは削除できません");
    verify(shiftRepository, never()).delete(any());
  }

  @Test
  void delete_throwsWhenNotFound() {
    when(shiftRepository.findByIdAndStoreIdForUpdate("missing", STORE_ID))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> shiftService.delete(STORE_ID, "missing", VERSION, ACTOR_ID))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("シフトが見つかりません");
  }

  private static Shift versioned(Shift shift) {
    ReflectionTestUtils.setField(shift, "version", VERSION);
    return shift;
  }

  /** 下見で読まれるシフトの今のキャストと、その在籍行の押さえを置く。 */
  private void stubAssignee(String castId) {
    when(shiftRepository.findCastIdByIdAndStoreId("s1", STORE_ID)).thenReturn(Optional.of(castId));
    when(enrollments.findByIdAndStoreIdForUpdate(castId, STORE_ID))
        .thenReturn(Optional.of(enrollment(castId)));
  }

  /** 実績が物化する帰属（勤務日・キャスト）を持つ既存シフト。禁改の主題はこの 2 欄だけである。 */
  private static Shift shiftWithAttribution() {
    Shift shift =
        Shift.builder()
            .castId("c1")
            .workDate(LocalDate.of(2026, 7, 8))
            .startTime(LocalTime.of(18, 0))
            .endTime(LocalTime.of(23, 0))
            .status(ShiftStatus.CONFIRMED)
            .build();
    shift.setId("s1");
    return shift;
  }

  private CastProfile activeCast(String id, String name, String photoUrl) {
    CastProfile cast = CastProfile.builder().name(name).enrollmentId(id).photoUrl(photoUrl).build();
    cast.setId(id);
    return cast;
  }

  @Test
  void changePublication_flipsFlagAndStampsActor() {
    Shift shift = Shift.builder().castId("c1").status(ShiftStatus.CONFIRMED).build();
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(shift)));
    when(shiftRepository.save(shift)).thenReturn(shift);

    shiftService.changePublication(STORE_ID, "s1", VERSION, false, ACTOR_ID);

    assertThat(shift.isPublished()).isFalse();
    assertThat(shift.getUpdatedBy()).isEqualTo(ACTOR_ID);
  }

  @Test
  void changePublication_leavesStatusAndSlotUntouched() {
    Shift shift =
        Shift.builder()
            .castId("c1")
            .workDate(LocalDate.of(2026, 7, 8))
            .startTime(LocalTime.of(18, 0))
            .endTime(LocalTime.of(23, 0))
            .status(ShiftStatus.CONFIRMED)
            .build();
    when(shiftRepository.findByIdAndStoreIdForUpdate("s1", STORE_ID))
        .thenReturn(Optional.of(versioned(shift)));
    when(shiftRepository.save(shift)).thenReturn(shift);

    shiftService.changePublication(STORE_ID, "s1", VERSION, false, ACTOR_ID);

    assertThat(shift.getStatus()).as("公開可否は状態機械の一部ではない").isEqualTo(ShiftStatus.CONFIRMED);
    assertThat(shift.getStartTime()).isEqualTo(LocalTime.of(18, 0));
    assertThat(shift.getEndTime()).isEqualTo(LocalTime.of(23, 0));
  }

  @Test
  void changePublication_rejectsUnknownShift() {
    when(shiftRepository.findByIdAndStoreIdForUpdate("missing", STORE_ID))
        .thenReturn(Optional.empty());

    assertThatThrownBy(
            () -> shiftService.changePublication(STORE_ID, "missing", VERSION, false, ACTOR_ID))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void listPublicToday_joinsCastInfoAndPreservesRepoOrder() {
    when(businessDateService.currentBusinessDate())
        .thenReturn(LocalDate.now(ZoneId.of("Asia/Tokyo")));
    Shift first =
        Shift.builder()
            .castId("cA")
            .startTime(LocalTime.of(18, 0))
            .endTime(LocalTime.of(20, 0))
            .build();
    Shift second =
        Shift.builder()
            .castId("cB")
            .startTime(LocalTime.of(21, 0))
            .endTime(LocalTime.of(23, 0))
            .build();
    when(shiftRepository.findByStoreIdAndWorkDateAndStatusAndPublishedTrueOrderByStartTimeAsc(
            eq(STORE_ID), any(), any()))
        .thenReturn(List.of(first, second));
    when(castRepository.findPublished(STORE_ID))
        .thenReturn(List.of(activeCast("cA", "キャストA", "urlA"), activeCast("cB", "キャストB", "urlB")));

    List<PublicShift> result = shiftService.listPublicToday(STORE_ID);

    assertThat(result).hasSize(2);
    assertThat(result.get(0).castId()).isEqualTo("cA");
    assertThat(result.get(0).castName()).isEqualTo("キャストA");
    assertThat(result.get(0).castPhotoUrl()).isEqualTo("urlA");
    assertThat(result.get(0).startTime()).isEqualTo(LocalTime.of(18, 0));
    assertThat(result.get(0).endTime()).isEqualTo(LocalTime.of(20, 0));
    assertThat(result.get(1).castId()).isEqualTo("cB");
    assertThat(result.get(1).castName()).isEqualTo("キャストB");
    assertThat(result.get(1).castPhotoUrl()).isEqualTo("urlB");
  }

  @Test
  void listPublicToday_queriesTodayInConfiguredTimezoneWithPublicationGate() {
    when(businessDateService.currentBusinessDate())
        .thenReturn(LocalDate.now(ZoneId.of("Asia/Tokyo")));
    LocalDate expectedToday = LocalDate.now(ZoneId.of("Asia/Tokyo"));
    when(shiftRepository.findByStoreIdAndWorkDateAndStatusAndPublishedTrueOrderByStartTimeAsc(
            eq(STORE_ID), any(), any()))
        .thenReturn(List.of());

    shiftService.listPublicToday(STORE_ID);

    ArgumentCaptor<LocalDate> dateCaptor = ArgumentCaptor.forClass(LocalDate.class);
    ArgumentCaptor<ShiftStatus> statusCaptor = ArgumentCaptor.forClass(ShiftStatus.class);
    verify(shiftRepository)
        .findByStoreIdAndWorkDateAndStatusAndPublishedTrueOrderByStartTimeAsc(
            eq(STORE_ID), dateCaptor.capture(), statusCaptor.capture());
    assertThat(dateCaptor.getValue()).isEqualTo(expectedToday);
    assertThat(statusCaptor.getValue()).isEqualTo(ShiftStatus.CONFIRMED);
  }

  @Test
  void listPublicToday_excludesShiftsWhoseCastIsNotActive() {
    when(businessDateService.currentBusinessDate())
        .thenReturn(LocalDate.now(ZoneId.of("Asia/Tokyo")));
    Shift active =
        Shift.builder()
            .castId("cA")
            .startTime(LocalTime.of(18, 0))
            .endTime(LocalTime.of(20, 0))
            .build();
    Shift orphan =
        Shift.builder()
            .castId("cGhost")
            .startTime(LocalTime.of(19, 0))
            .endTime(LocalTime.of(21, 0))
            .build();
    when(shiftRepository.findByStoreIdAndWorkDateAndStatusAndPublishedTrueOrderByStartTimeAsc(
            eq(STORE_ID), any(), any()))
        .thenReturn(List.of(active, orphan));
    when(castRepository.findPublished(STORE_ID))
        .thenReturn(List.of(activeCast("cA", "キャストA", "urlA")));

    List<PublicShift> result = shiftService.listPublicToday(STORE_ID);

    assertThat(result).hasSize(1);
    assertThat(result.get(0).castId()).isEqualTo("cA");
  }

  @Test
  void listPublicToday_returnsEmptyWhenNoConfirmedShifts() {
    when(businessDateService.currentBusinessDate())
        .thenReturn(LocalDate.now(ZoneId.of("Asia/Tokyo")));
    when(shiftRepository.findByStoreIdAndWorkDateAndStatusAndPublishedTrueOrderByStartTimeAsc(
            eq(STORE_ID), any(), any()))
        .thenReturn(List.of());

    assertThat(shiftService.listPublicToday(STORE_ID)).isEmpty();
  }
}
