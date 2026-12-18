package com.kizuna.shift.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.kizuna.cast.domain.CastEnrollment;
import com.kizuna.cast.domain.CastEnrollmentRepository;
import com.kizuna.settings.application.BusinessDateService;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shift.application.ShiftViews.InboxRequest;
import com.kizuna.shift.domain.AttendanceRepository;
import com.kizuna.shift.domain.Shift;
import com.kizuna.shift.domain.ShiftPatch;
import com.kizuna.shift.domain.ShiftRepository;
import com.kizuna.shift.domain.ShiftRequest;
import com.kizuna.shift.domain.ShiftRequestRepository;
import com.kizuna.shift.domain.ShiftRequestStateException;
import com.kizuna.shift.domain.ShiftRequestStatus;
import com.kizuna.shift.domain.ShiftRequestType;
import com.kizuna.shift.domain.ShiftStatus;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.user.application.BusinessAudit;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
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
class ShiftRequestServiceTest {
  @Mock private StoreRepository storeRepository;

  @Mock private CastEnrollmentRepository enrollments;

  private static final Long STORE_ID = 1L;

  @BeforeEach
  void membership() {
    CastEnrollment enrollment = CastEnrollment.builder().build();
    enrollment.setId("c1");
    lenient()
        .when(enrollments.findByIdAndStoreIdForUpdate(any(), eq(STORE_ID)))
        .thenReturn(Optional.of(enrollment));
    lenient()
        .when(enrollments.findByIdInAndStoreId(any(), eq(STORE_ID)))
        .thenReturn(List.of(enrollment));
  }

  @Mock private ShiftRequestRepository shiftRequestRepository;
  @Mock private ShiftRepository shiftRepository;
  @Mock private AttendanceRepository attendanceRepository;
  @Mock private BusinessDateService businessDateService;

  @Mock private BusinessAudit audit;

  @InjectMocks private ShiftRequestService shiftRequestService;

  private static final long ACTOR_ID = 42L;
  private static final String DUPLICATE_SLOT_ON_APPROVAL = "同じキャストの同じ日時のシフトが既に登録されているため承認できません";

  /** 固定具の希望日（2999-08-01 / 08-02）の前後。一覧は営業日を 1 回だけ解決するのでこの 1 本で全行の可否が決まる。 */
  private static final LocalDate BEFORE_REQUESTED_DATES = LocalDate.of(2026, 8, 18);

  private static final LocalDate AFTER_REQUESTED_DATES = LocalDate.of(3000, 1, 1);

  private void givenCurrentBusinessDate(LocalDate businessDate) {
    when(businessDateService.currentBusinessDate()).thenReturn(businessDate);
  }

  private static final long VERSION = 2L;

  /** 承認・却下が押さえて読む申請と、その前に下見する押さえ先を置く。 */
  private void stubRequest(String id, ShiftRequest request) {
    ReflectionTestUtils.setField(request, "version", VERSION);
    String castId = request.getCastId();
    String shiftId = request.getShiftId();
    lenient()
        .when(shiftRequestRepository.findLockTargets(id, STORE_ID))
        .thenReturn(
            Optional.of(
                new ShiftRequestRepository.LockTargets() {
                  @Override
                  public String getCastId() {
                    return castId;
                  }

                  @Override
                  public String getShiftId() {
                    return shiftId;
                  }
                }));
    when(shiftRequestRepository.findByIdAndStoreIdForUpdate(id, STORE_ID))
        .thenReturn(Optional.of(request));
  }

  private ShiftRequest pendingRequest() {
    ShiftRequest request =
        ShiftRequest.builder()
            .castId("c1")
            .workDate(LocalDate.of(2999, 8, 1))
            .startTime(LocalTime.of(18, 0))
            .endTime(LocalTime.of(23, 0))
            .build();
    request.setId("sr1");
    request.setStoreId(STORE_ID);
    return request;
  }

  private ShiftRequest pendingChangeRequest() {
    // original_* は confirmedShift() の時間帯と一致させる（申請時点の対象シフトの控え）
    ShiftRequest request =
        ShiftRequest.builder()
            .castId("c1")
            .type(ShiftRequestType.CHANGE)
            .shiftId("sh1")
            .originalWorkDate(LocalDate.of(2999, 8, 1))
            .originalStartTime(LocalTime.of(18, 0))
            .originalEndTime(LocalTime.of(23, 0))
            .workDate(LocalDate.of(2999, 8, 2))
            .startTime(LocalTime.of(19, 0))
            .endTime(LocalTime.of(22, 0))
            .build();
    request.setId("sr2");
    request.setStoreId(STORE_ID);
    return request;
  }

  private Shift confirmedShift() {
    Shift shift =
        Shift.builder()
            .castId("c1")
            .workDate(LocalDate.of(2999, 8, 1))
            .startTime(LocalTime.of(18, 0))
            .endTime(LocalTime.of(23, 0))
            .status(ShiftStatus.CONFIRMED)
            .build();
    shift.setId("sh1");
    shift.setStoreId(STORE_ID);
    return shift;
  }

  @Test
  void list_returnsAllWhenStatusNull() {
    givenCurrentBusinessDate(BEFORE_REQUESTED_DATES);
    when(shiftRequestRepository.findByStoreIdOrderByCreatedAtAsc(STORE_ID))
        .thenReturn(List.of(pendingRequest()));

    List<InboxRequest> result = shiftRequestService.list(STORE_ID, null);

    assertThat(result).hasSize(1);
    verify(shiftRequestRepository, never()).findByStoreIdAndStatusOrderByCreatedAtAsc(any(), any());
  }

  @Test
  void list_filtersByStatus() {
    givenCurrentBusinessDate(BEFORE_REQUESTED_DATES);
    when(shiftRequestRepository.findByStoreIdAndStatusOrderByCreatedAtAsc(
            STORE_ID, ShiftRequestStatus.PENDING))
        .thenReturn(List.of(pendingRequest()));

    List<InboxRequest> result = shiftRequestService.list(STORE_ID, "PENDING");

    assertThat(result).hasSize(1);
    verify(shiftRequestRepository, never()).findByStoreIdOrderByCreatedAtAsc(any());
  }

  @Test
  void list_rejectsInvalidStatus() {
    assertThatThrownBy(() -> shiftRequestService.list(STORE_ID, "BOGUS"))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("不正なステータスです");
  }

  @Test
  void approve_throwsWhenNotFound() {
    when(shiftRequestRepository.findLockTargets("missing", STORE_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(
            () -> shiftRequestService.approve(STORE_ID, "missing", VERSION, null, ACTOR_ID))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("出勤希望が見つかりません");

    verify(shiftRepository, never()).save(any());
  }

  @Test
  void approve_transitionsRequestAndCreatesConfirmedShift() {
    ShiftRequest request = pendingRequest();
    stubRequest("sr1", request);
    when(shiftRequestRepository.save(request)).thenReturn(request);
    when(shiftRepository.save(any()))
        .thenAnswer(
            invocation -> {
              Shift saved = invocation.getArgument(0);
              saved.setId("sh_new");
              return saved;
            });

    ShiftRequest result = shiftRequestService.approve(STORE_ID, "sr1", VERSION, null, ACTOR_ID);

    assertThat(result.getStatus()).isEqualTo(ShiftRequestStatus.APPROVED);
    assertThat(request.getStatus()).isEqualTo(ShiftRequestStatus.APPROVED);
    assertThat(request.getProcessedBy()).as("承認は processed_by を印字すること").isEqualTo(ACTOR_ID);
    assertThat(request.getProcessedAt()).as("承認は processed_at を印字すること").isNotNull();

    ArgumentCaptor<Shift> shiftCaptor = ArgumentCaptor.forClass(Shift.class);
    verify(shiftRepository).save(shiftCaptor.capture());
    Shift shift = shiftCaptor.getValue();
    assertThat(shift.getCastId()).isEqualTo("c1");
    assertThat(shift.getWorkDate()).isEqualTo(request.getWorkDate());
    assertThat(shift.getStartTime()).isEqualTo(request.getStartTime());
    assertThat(shift.getEndTime()).isEqualTo(request.getEndTime());
    assertThat(shift.getStatus()).isEqualTo(ShiftStatus.CONFIRMED);
    assertThat(shift.getCreatedBy()).as("承認で生まれた行は created_by が承認者であること").isEqualTo(ACTOR_ID);
    assertThat(shift.getStoreId()).as("承認で生まれた行に店舗 id を明示設定すること").isEqualTo(STORE_ID);
    assertThat(request.getShiftId()).as("生成したシフトの id が申請行へ回写されること").isEqualTo(shift.getId());
  }

  @Test
  void approve_defaultsNewShiftToPublished() {
    ShiftRequest request = pendingRequest();
    stubRequest("sr1", request);
    when(shiftRequestRepository.save(request)).thenReturn(request);
    when(shiftRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

    shiftRequestService.approve(STORE_ID, "sr1", VERSION, null, ACTOR_ID);

    ArgumentCaptor<Shift> shiftCaptor = ArgumentCaptor.forClass(Shift.class);
    verify(shiftRepository).save(shiftCaptor.capture());
    assertThat(shiftCaptor.getValue().isPublished()).as("指定なしの承認は公開可で出生させること").isTrue();
  }

  @Test
  void approve_bearsNewShiftUnpublishedWhenAsked() {
    ShiftRequest request = pendingRequest();
    stubRequest("sr1", request);
    when(shiftRequestRepository.save(request)).thenReturn(request);
    when(shiftRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

    shiftRequestService.approve(STORE_ID, "sr1", VERSION, false, ACTOR_ID);

    ArgumentCaptor<Shift> shiftCaptor = ArgumentCaptor.forClass(Shift.class);
    verify(shiftRepository).save(shiftCaptor.capture());
    Shift born = shiftCaptor.getValue();
    assertThat(born.isPublished()).as("非公開の指定は承認と同一トランザクションで効くこと").isFalse();
    assertThat(born.getStatus()).as("非公開でも確定として生まれること").isEqualTo(ShiftStatus.CONFIRMED);
  }

  @Test
  void approve_changeRequest_rejectsPublicationOverride() {
    ShiftRequest request = pendingChangeRequest();
    stubRequest("sr2", request);

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr2", VERSION, false, ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("変更申請の承認では公開可否を指定できません");

    verify(shiftRepository, never()).save(any());
  }

  @Test
  void approve_changeRequest_updatesTargetShiftPreservingStatusAndCastId() {
    ShiftRequest request = pendingChangeRequest();
    Shift target = confirmedShift();
    // 既定値（公開可）のままだと「保持された」と「既定へ戻された」が区別できないので、非公開から始める
    target.changePublication(false);
    stubRequest("sr2", request);
    when(shiftRepository.findByIdAndStoreIdForUpdate("sh1", STORE_ID))
        .thenReturn(Optional.of(target));
    when(shiftRequestRepository.save(request)).thenReturn(request);

    shiftRequestService.approve(STORE_ID, "sr2", VERSION, null, ACTOR_ID);

    assertThat(request.getStatus()).isEqualTo(ShiftRequestStatus.APPROVED);
    assertThat(target.getWorkDate()).isEqualTo(request.getWorkDate());
    assertThat(target.getStartTime()).isEqualTo(request.getStartTime());
    assertThat(target.getEndTime()).isEqualTo(request.getEndTime());
    assertThat(target.getStatus()).as("承認と独立した軸（status）は保持されること").isEqualTo(ShiftStatus.CONFIRMED);
    assertThat(target.isPublished()).as("承認と独立した軸（公開可否）は保持されること").isFalse();
    assertThat(target.getCastId()).isEqualTo("c1");
    assertThat(target.getUpdatedBy()).as("変更申請の承認は updated_by を承認者にすること").isEqualTo(ACTOR_ID);
    assertThat(request.getShiftId()).as("CHANGE の関連シフトは対象のまま").isEqualTo("sh1");

    // 対象シフトの更新のみで、新規シフトは作成されないこと
    ArgumentCaptor<Shift> shiftCaptor = ArgumentCaptor.forClass(Shift.class);
    verify(shiftRepository).save(shiftCaptor.capture());
    assertThat(shiftCaptor.getValue()).isSameAs(target);
  }

  @Test
  void approve_translatesTheSlotConstraintOfTheNewShiftToAConflictWithoutDetails() {
    ShiftRequest request = pendingRequest();
    stubRequest("sr1", request);
    when(shiftRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    doThrow(slotViolation()).when(shiftRepository).flush();

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr1", VERSION, null, ACTOR_ID))
        .isExactlyInstanceOf(ConflictException.class)
        .hasMessage(DUPLICATE_SLOT_ON_APPROVAL)
        .satisfies(e -> assertThat(((ConflictException) e).details()).isEmpty());
    verifyNoInteractions(audit);
  }

  @Test
  void approve_changeRequest_translatesTheSlotConstraintToAConflictWithoutDetails() {
    ShiftRequest request = pendingChangeRequest();
    stubRequest("sr2", request);
    when(shiftRepository.findByIdAndStoreIdForUpdate("sh1", STORE_ID))
        .thenReturn(Optional.of(confirmedShift()));
    doThrow(slotViolation()).when(shiftRepository).flush();

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr2", VERSION, null, ACTOR_ID))
        .isExactlyInstanceOf(ConflictException.class)
        .hasMessage(DUPLICATE_SLOT_ON_APPROVAL)
        .satisfies(e -> assertThat(((ConflictException) e).details()).isEmpty());
    verifyNoInteractions(audit);
  }

  private static DataIntegrityViolationException slotViolation() {
    return new DataIntegrityViolationException(
        "flush failed",
        new ConstraintViolationException(
            "duplicate", new SQLException("duplicate"), DbConstraint.UQ_T_SHIFTS_SLOT.sqlName()));
  }

  @Test
  void approve_changeRequest_rejectsWhenTargetShiftNoLongerConfirmed() {
    ShiftRequest request = pendingChangeRequest();
    Shift target = confirmedShift();
    target.apply(new ShiftPatch(null, null, null, null, ShiftStatus.TENTATIVE));
    stubRequest("sr2", request);
    when(shiftRepository.findByIdAndStoreIdForUpdate("sh1", STORE_ID))
        .thenReturn(Optional.of(target));

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr2", VERSION, null, ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("確定済みでないシフト");

    verify(shiftRepository, never()).save(any());
    verify(shiftRequestRepository, never()).save(any());
    assertThat(target.getStartTime()).as("対象シフトが書き換えられないこと").isEqualTo(LocalTime.of(18, 0));
  }

  @Test
  void approve_changeRequest_rejectsWhenTargetSlotEditedAfterSubmission() {
    ShiftRequest request = pendingChangeRequest();
    Shift target = confirmedShift();
    // 申請後に店舗がシフト編集で時間帯を動かした状態
    target.apply(new ShiftPatch(null, null, LocalTime.of(20, 0), null, null));
    stubRequest("sr2", request);
    when(shiftRepository.findByIdAndStoreIdForUpdate("sh1", STORE_ID))
        .thenReturn(Optional.of(target));

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr2", VERSION, null, ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("申請後に変更されています");

    verify(shiftRepository, never()).save(any());
    verify(shiftRequestRepository, never()).save(any());
  }

  @Test
  void approve_changeRequest_rejectsWhenTargetShiftHasActiveAttendance() {
    ShiftRequest request = pendingChangeRequest();
    Shift target = confirmedShift();
    stubRequest("sr2", request);
    when(shiftRepository.findByIdAndStoreIdForUpdate("sh1", STORE_ID))
        .thenReturn(Optional.of(target));
    when(attendanceRepository.hasActiveAttendance(STORE_ID, "sh1")).thenReturn(true);

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr2", VERSION, null, ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("実績が記録されているシフト");

    verify(shiftRepository, never()).save(any());
    verify(shiftRequestRepository, never()).save(any());
    assertThat(target.getWorkDate()).as("対象シフトが書き換えられないこと").isEqualTo(LocalDate.of(2999, 8, 1));
  }

  @Test
  void list_marksChangeRequestUnapprovableWhenTargetShiftHasActiveAttendance() {
    // 承認可否導出の面。実績以外の条件は全て満たしたうえで、実績の有無だけで true → false が翻ること。
    ShiftRequest changeRequest = pendingChangeRequest();
    givenCurrentBusinessDate(BEFORE_REQUESTED_DATES);
    when(shiftRequestRepository.findByStoreIdOrderByCreatedAtAsc(STORE_ID))
        .thenReturn(List.of(changeRequest));
    when(shiftRepository.findByIdInAndStoreId(List.of("sh1"), STORE_ID))
        .thenReturn(List.of(confirmedShift()));
    when(attendanceRepository.findShiftIdsWithActiveAttendance(STORE_ID, Set.of("sh1")))
        .thenReturn(Set.of("sh1"));

    assertThat(shiftRequestService.list(STORE_ID, null).get(0).approvable()).isFalse();
  }

  @Test
  void list_marksChangeRequestApprovableWhenTheAttendanceWasCancelled() {
    // 上と同じ固定具から実績の有無だけを外す。この対照が無いと「常に false」でも緑になる。
    ShiftRequest changeRequest = pendingChangeRequest();
    givenCurrentBusinessDate(BEFORE_REQUESTED_DATES);
    when(shiftRequestRepository.findByStoreIdOrderByCreatedAtAsc(STORE_ID))
        .thenReturn(List.of(changeRequest));
    when(shiftRepository.findByIdInAndStoreId(List.of("sh1"), STORE_ID))
        .thenReturn(List.of(confirmedShift()));
    when(attendanceRepository.findShiftIdsWithActiveAttendance(STORE_ID, Set.of("sh1")))
        .thenReturn(Set.of());

    assertThat(shiftRequestService.list(STORE_ID, null).get(0).approvable()).isTrue();
  }

  @Test
  void list_marksChangeRequestUnapprovableWhenTargetDriftedOrMissing() {
    ShiftRequest drifted = pendingChangeRequest();
    Shift editedTarget = confirmedShift();
    editedTarget.apply(new ShiftPatch(null, null, LocalTime.of(20, 0), null, null));
    // 営業日は生きている日を与える — 承認不能の理由を対象シフトのずれだけに絞る。
    givenCurrentBusinessDate(BEFORE_REQUESTED_DATES);
    when(shiftRequestRepository.findByStoreIdOrderByCreatedAtAsc(STORE_ID))
        .thenReturn(List.of(drifted));
    when(shiftRepository.findByIdInAndStoreId(List.of("sh1"), STORE_ID))
        .thenReturn(List.of(editedTarget));

    List<InboxRequest> result = shiftRequestService.list(STORE_ID, null);

    assertThat(result.get(0).approvable()).isFalse();
  }

  @Test
  void approve_changeRequest_rejectsWhenTargetShiftReassignedToAnotherCast() {
    ShiftRequest request = pendingChangeRequest();
    Shift target = confirmedShift();
    target.apply(new ShiftPatch("other-cast", null, null, null, null));
    stubRequest("sr2", request);
    when(shiftRepository.findByIdAndStoreIdForUpdate("sh1", STORE_ID))
        .thenReturn(Optional.of(target));

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr2", VERSION, null, ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("別のキャストに変更されています");

    verify(shiftRepository, never()).save(any());
    verify(shiftRequestRepository, never()).save(any());
    assertThat(target.getStartTime()).as("対象シフトが書き換えられないこと").isEqualTo(LocalTime.of(18, 0));
  }

  @Test
  void approve_changeRequest_rejectsWhenTargetShiftAlreadyDeleted() {
    // 対象シフト削除で FK（SET NULL）により shift_id が null に落ちた変更申請
    ShiftRequest request =
        ShiftRequest.builder()
            .castId("c1")
            .type(ShiftRequestType.CHANGE)
            .workDate(LocalDate.of(2999, 8, 2))
            .startTime(LocalTime.of(19, 0))
            .endTime(LocalTime.of(22, 0))
            .build();
    request.setId("sr2");
    stubRequest("sr2", request);

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr2", VERSION, null, ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("既に削除されています");

    verify(shiftRepository, never()).findByIdAndStoreIdForUpdate(any(), any());
    verify(shiftRequestRepository, never()).save(any());
  }

  @Test
  void approve_changeRequest_rejectsWhenTargetShiftVanishedBeforeTheLock() {
    // 下見の後に対象シフトの削除が確定し、押さえようとした時には行が無い。
    ShiftRequest request = pendingChangeRequest();
    stubRequest("sr2", request);
    when(shiftRepository.findByIdAndStoreIdForUpdate("sh1", STORE_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr2", VERSION, null, ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("既に削除されています");

    verify(shiftRepository, never()).save(any());
    verify(shiftRequestRepository, never()).save(any());
  }

  @Test
  void decline_changeRequest_leavesTargetShiftUntouched() {
    ShiftRequest request = pendingChangeRequest();
    stubRequest("sr2", request);
    when(shiftRequestRepository.save(request)).thenReturn(request);

    shiftRequestService.decline(STORE_ID, "sr2", VERSION, ACTOR_ID);

    assertThat(request.getStatus()).isEqualTo(ShiftRequestStatus.DECLINED);
    verify(shiftRepository, never()).findByIdAndStoreIdForUpdate(any(), any());
    verify(shiftRepository, never()).save(any());
  }

  @Test
  void list_inlinesCurrentShiftValuesOnlyForChangeRequests() {
    // 承認済みの NEW も関連シフトを持つ。引く対象がここまで広がると、差分の提示先でない行に
    // current_* が付く（問い合わせの引数がそのまま守衛なので、stub の引数一致で赤にできる）。
    ShiftRequest newRequest = pendingRequest();
    newRequest.approve(ACTOR_ID, OffsetDateTime.now());
    newRequest.linkShift("sh_generated");
    ShiftRequest changeRequest = pendingChangeRequest();
    Shift target = confirmedShift();
    givenCurrentBusinessDate(BEFORE_REQUESTED_DATES);
    when(shiftRequestRepository.findByStoreIdOrderByCreatedAtAsc(STORE_ID))
        .thenReturn(List.of(newRequest, changeRequest));
    when(shiftRepository.findByIdInAndStoreId(List.of("sh1"), STORE_ID))
        .thenReturn(List.of(target));

    List<InboxRequest> result = shiftRequestService.list(STORE_ID, null);

    assertThat(result).hasSize(2);
    InboxRequest newRow = result.get(0);
    assertThat(newRow.target()).as("承認済み NEW の関連シフトは現行日時のインライン先にしない").isNull();
    assertThat(newRow.approvable()).as("処理済みは承認できない — 押せば必ず失敗する行に可能と書かない").isFalse();
    InboxRequest changeRow = result.get(1);
    assertThat(changeRow.target()).isSameAs(target);
    assertThat(changeRow.approvable()).as("対象が申請時点のままなら適用可能").isTrue();
  }

  @Test
  void approve_whenAlreadyProcessed_throwsStateExceptionAndCreatesNoShift() {
    ShiftRequest request = pendingRequest();
    request.approve(ACTOR_ID, OffsetDateTime.now());
    stubRequest("sr1", request);

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr1", VERSION, null, ACTOR_ID))
        .isInstanceOf(ShiftRequestStateException.class);

    verify(shiftRepository, never()).save(any());
    verify(shiftRequestRepository, never()).save(any());
  }

  @Test
  void decline_transitionsRequestAndDoesNotCreateShift() {
    ShiftRequest request = pendingRequest();
    stubRequest("sr1", request);
    when(shiftRequestRepository.save(request)).thenReturn(request);

    ShiftRequest result = shiftRequestService.decline(STORE_ID, "sr1", VERSION, ACTOR_ID);

    assertThat(result.getStatus()).isEqualTo(ShiftRequestStatus.DECLINED);
    assertThat(request.getStatus()).isEqualTo(ShiftRequestStatus.DECLINED);
    assertThat(request.getProcessedBy()).as("却下も processed_by を印字すること").isEqualTo(ACTOR_ID);
    assertThat(request.getProcessedAt()).as("却下も processed_at を印字すること").isNotNull();
    verify(shiftRepository, never()).save(any());
  }

  @Test
  void decline_throwsWhenNotFound() {
    when(shiftRequestRepository.findByIdAndStoreIdForUpdate("missing", STORE_ID))
        .thenReturn(Optional.empty());

    assertThatThrownBy(() -> shiftRequestService.decline(STORE_ID, "missing", VERSION, ACTOR_ID))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("出勤希望が見つかりません");
  }

  @Test
  void approve_rejectsWhenTargetBusinessDateHasEnded() {
    ShiftRequest request = pendingRequest();
    stubRequest("sr1", request);
    when(businessDateService.hasEnded(request.getWorkDate())).thenReturn(true);

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr1", VERSION, null, ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("営業日が終了した出勤希望は承認できません");

    verify(shiftRepository, never()).save(any());
    verify(shiftRequestRepository, never()).save(any());
  }

  @Test
  void approve_changeRequest_rejectsWhenNewWorkDateBusinessDateHasEnded() {
    ShiftRequest request = pendingChangeRequest();
    stubRequest("sr2", request);
    // 判定するのは申請の新 work_date で、対象シフトの現行日付ではない。
    when(businessDateService.hasEnded(request.getWorkDate())).thenReturn(true);

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr2", VERSION, null, ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("営業日が終了した出勤希望は承認できません");

    verify(shiftRepository, never()).save(any());
  }

  @Test
  void decline_staysPossibleAfterTargetBusinessDateHasEnded() {
    // 期限切れの申請は承認できないが、却下は無期限に可能（店舗が inbox を清掃する正規の路）。
    ShiftRequest request = pendingRequest();
    stubRequest("sr1", request);
    when(shiftRequestRepository.save(request)).thenReturn(request);

    shiftRequestService.decline(STORE_ID, "sr1", VERSION, ACTOR_ID);

    assertThat(request.getStatus()).isEqualTo(ShiftRequestStatus.DECLINED);
    verify(businessDateService, never()).hasEnded(any());
  }

  @Test
  void list_marksExpiredRequestsUnapprovableForBothTypes() {
    ShiftRequest newRequest = pendingRequest();
    ShiftRequest changeRequest = pendingChangeRequest();
    givenCurrentBusinessDate(AFTER_REQUESTED_DATES);
    when(shiftRequestRepository.findByStoreIdOrderByCreatedAtAsc(STORE_ID))
        .thenReturn(List.of(newRequest, changeRequest));
    when(shiftRepository.findByIdInAndStoreId(List.of("sh1"), STORE_ID))
        .thenReturn(List.of(confirmedShift()));

    List<InboxRequest> result = shiftRequestService.list(STORE_ID, null);

    assertThat(result.get(0).approvable()).as("期限切れの NEW は承認不能").isFalse();
    assertThat(result.get(1).approvable()).as("期限切れの CHANGE は対象シフトが申請時のままでも承認不能").isFalse();
  }

  @Test
  void list_marksProcessedRequestsUnapprovable() {
    // 絞り込み無しの一覧は承認済み・却下済みも返す。日付だけを見ると、再承認が必ず失敗する行に
    // 承認可能と書いてしまう。
    ShiftRequest approved = pendingRequest();
    approved.approve(ACTOR_ID, OffsetDateTime.now());
    ShiftRequest pending = pendingRequest();
    givenCurrentBusinessDate(BEFORE_REQUESTED_DATES);
    when(shiftRequestRepository.findByStoreIdOrderByCreatedAtAsc(STORE_ID))
        .thenReturn(List.of(approved, pending));

    List<InboxRequest> result = shiftRequestService.list(STORE_ID, null);

    assertThat(result.get(0).approvable()).as("承認済みは承認不能").isFalse();
    assertThat(result.get(1).approvable()).as("正向対照: 受付済みは承認可能").isTrue();
    verify(businessDateService, times(1)).currentBusinessDate();
  }

  @Test
  @DisplayName("承認は在籍 → 対象シフト → 申請の順に押さえ、押さえて読んだ申請の版を照合すること")
  void approve_locksEnrollmentThenShiftThenTheRequest() {
    ShiftRequest request = pendingChangeRequest();
    stubRequest("sr2", request);
    when(shiftRepository.findByIdAndStoreIdForUpdate("sh1", STORE_ID))
        .thenReturn(Optional.of(confirmedShift()));
    when(shiftRequestRepository.save(request)).thenReturn(request);

    shiftRequestService.approve(STORE_ID, "sr2", VERSION, null, ACTOR_ID);

    var order = inOrder(shiftRequestRepository, storeRepository, enrollments, shiftRepository);
    order.verify(shiftRequestRepository).findLockTargets("sr2", STORE_ID);
    order.verify(storeRepository).lockAgainstDeletion(STORE_ID);
    order.verify(enrollments).findByIdAndStoreIdForUpdate("c1", STORE_ID);
    order.verify(shiftRepository).findByIdAndStoreIdForUpdate("sh1", STORE_ID);
    order.verify(shiftRequestRepository).findByIdAndStoreIdForUpdate("sr2", STORE_ID);
  }

  @Test
  @DisplayName("承認は版が古ければ、退店済み・処理済みの拒否より先に 412 で止まり、何も書かないこと")
  void approve_rejectsAStaleVersionBeforeBusinessRejections() {
    ShiftRequest request = pendingRequest();
    request.decline(ACTOR_ID, OffsetDateTime.now());
    stubRequest("sr1", request);
    when(enrollments.findByIdAndStoreIdForUpdate("c1", STORE_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(
            () -> shiftRequestService.approve(STORE_ID, "sr1", VERSION - 1, null, ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);

    verify(shiftRepository, never()).save(any());
    verify(shiftRequestRepository, never()).save(any());
    verifyNoInteractions(audit);
  }

  @Test
  @DisplayName("版が合っていれば、処理済みの申請の承認は従来どおり状態の拒否（400）であること")
  void approve_ofAProcessedRequestWithTheCurrentVersionStaysAStateRejection() {
    ShiftRequest request = pendingRequest();
    request.decline(ACTOR_ID, OffsetDateTime.now());
    stubRequest("sr1", request);

    assertThatThrownBy(() -> shiftRequestService.approve(STORE_ID, "sr1", VERSION, null, ACTOR_ID))
        .isInstanceOf(ShiftRequestStateException.class)
        .hasMessage("この出勤希望は既に処理済みです");
  }

  @Test
  @DisplayName("却下は押さえて読んだ申請の版が古ければ 412 で、状態を変えないこと")
  void decline_rejectsAStaleVersion() {
    ShiftRequest request = pendingRequest();
    stubRequest("sr1", request);

    assertThatThrownBy(() -> shiftRequestService.decline(STORE_ID, "sr1", VERSION + 1, ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);

    assertThat(request.getStatus()).isEqualTo(ShiftRequestStatus.PENDING);
    verify(shiftRequestRepository, never()).save(any());
    verifyNoInteractions(audit);
  }
}
