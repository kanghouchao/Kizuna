package com.kizuna.shift.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kizuna.cast.application.CastService;
import com.kizuna.settings.application.BusinessDateService;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shift.application.ShiftCommand.CorrectAttendance;
import com.kizuna.shift.application.ShiftCommand.RecordAttendance;
import com.kizuna.shift.domain.Attendance;
import com.kizuna.shift.domain.AttendanceCorrection;
import com.kizuna.shift.domain.AttendanceCorrectionRepository;
import com.kizuna.shift.domain.AttendanceRepository;
import com.kizuna.shift.domain.AttendanceStateException;
import com.kizuna.shift.domain.Shift;
import com.kizuna.shift.domain.ShiftRepository;
import com.kizuna.shift.domain.ShiftStatus;
import com.kizuna.user.application.BusinessAudit;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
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
class AttendanceServiceTest {

  private static final long ACTOR_ID = 42L;
  private static final String CAST_ID = "cast-1";
  private static final Long STORE_ID = 1L;
  private static final String SHIFT_ID = "shift-1";

  /** シフトの勤務日。飛び込みの判定が返す営業日とは別の値にして、どちらを継承したのかを断言で区別できるようにする。 */
  private static final LocalDate SHIFT_WORK_DATE = LocalDate.of(2026, 8, 18);

  private static final LocalDate DERIVED_BUSINESS_DATE = LocalDate.of(2026, 8, 17);
  private static final LocalDateTime START = LocalDateTime.of(2026, 8, 19, 1, 30);

  @Mock private AttendanceRepository attendanceRepository;
  @Mock private AttendanceCorrectionRepository correctionRepository;
  @Mock private ShiftRepository shiftRepository;
  @Mock private CastService castService;
  @Mock private BusinessDateService businessDateService;

  @Mock private BusinessAudit audit;

  @BeforeEach
  void saveCorrectionIdentity() {
    lenient()
        .when(correctionRepository.save(any(AttendanceCorrection.class)))
        .thenAnswer(call -> call.getArgument(0));
  }

  @InjectMocks private AttendanceService attendanceService;

  private Shift shift(String castId) {
    return shift(castId, ShiftStatus.CONFIRMED);
  }

  private Shift shift(String castId, ShiftStatus status) {
    return Shift.builder()
        .castId(castId)
        .workDate(SHIFT_WORK_DATE)
        .startTime(LocalTime.of(19, 0))
        .endTime(LocalTime.of(2, 0))
        .status(status)
        .published(true)
        .build();
  }

  private RecordAttendance createRequest(String shiftId) {
    return new RecordAttendance(CAST_ID, shiftId, START, null, null);
  }

  private CorrectAttendance correctionRequest(LocalDate businessDate) {
    return new CorrectAttendance(businessDate, START, START.plusHours(4), "2番待機室");
  }

  private static final long VERSION = 4L;

  /** 訂正・取消が下見するシフトの参照と、押さえて読む実績を置く。 */
  private void stubLocked(Attendance attendance) {
    ReflectionTestUtils.setField(attendance, "version", VERSION);
    String shiftId = attendance.getShiftId();
    lenient()
        .when(attendanceRepository.findShiftLink("att-1", STORE_ID))
        .thenReturn(Optional.of(() -> shiftId));
    when(attendanceRepository.findByIdAndStoreIdForUpdate("att-1", STORE_ID))
        .thenReturn(Optional.of(attendance));
  }

  private Attendance saved() {
    ArgumentCaptor<Attendance> captor = ArgumentCaptor.forClass(Attendance.class);
    verify(attendanceRepository).saveAndFlush(captor.capture());
    return captor.getValue();
  }

  @Test
  @DisplayName("シフト紐づきの実績が営業日をシフトの勤務日から継承すること")
  void shiftLinkedAttendanceInheritsWorkDate() {
    when(castService.existsInStoreForUpdate(STORE_ID, CAST_ID)).thenReturn(true);
    when(shiftRepository.findByIdAndStoreIdForUpdate(SHIFT_ID, STORE_ID))
        .thenReturn(Optional.of(shift(CAST_ID)));
    when(attendanceRepository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

    attendanceService.record(STORE_ID, createRequest(SHIFT_ID), ACTOR_ID);

    // 実開始 01:30 は暦日でも判定でも 8/19 側だが、シフトの勤務日 8/18 が勝つ。
    Attendance attendance = saved();
    assertThat(attendance.getBusinessDate()).isEqualTo(SHIFT_WORK_DATE);
    assertThat(attendance.getStoreId()).as("店舗 id を生成時に明示設定すること").isEqualTo(STORE_ID);
    verify(businessDateService, never()).businessDateOf(any());
  }

  @Test
  @DisplayName("飛び込み（シフトなし）の営業日が実開始時刻から自動判定されること")
  void walkInAttendanceDerivesBusinessDateFromActualStart() {
    when(castService.existsInStoreForUpdate(STORE_ID, CAST_ID)).thenReturn(true);
    when(businessDateService.businessDateOf(START)).thenReturn(DERIVED_BUSINESS_DATE);
    when(attendanceRepository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

    attendanceService.record(STORE_ID, createRequest(null), ACTOR_ID);

    Attendance attendance = saved();
    assertThat(attendance.getBusinessDate()).isEqualTo(DERIVED_BUSINESS_DATE);
    assertThat(attendance.getShiftId()).isNull();
    assertThat(attendance.getCreatedBy()).isEqualTo(ACTOR_ID);
  }

  @Test
  @DisplayName("他人のシフトへ紐づけた記録を拒否すること")
  void rejectsAttendanceLinkedToAnotherCastsShift() {
    when(castService.existsInStoreForUpdate(STORE_ID, CAST_ID)).thenReturn(true);
    when(shiftRepository.findByIdAndStoreIdForUpdate(SHIFT_ID, STORE_ID))
        .thenReturn(Optional.of(shift("cast-2")));

    assertThatThrownBy(() -> attendanceService.record(STORE_ID, createRequest(SHIFT_ID), ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("キャスト");
  }

  @Test
  @DisplayName("下書き（TENTATIVE）のシフトへ紐づけた記録を拒否すること")
  void rejectsAttendanceLinkedToATentativeShift() {
    when(castService.existsInStoreForUpdate(STORE_ID, CAST_ID)).thenReturn(true);
    when(shiftRepository.findByIdAndStoreIdForUpdate(SHIFT_ID, STORE_ID))
        .thenReturn(Optional.of(shift(CAST_ID, ShiftStatus.TENTATIVE)));

    assertThatThrownBy(() -> attendanceService.record(STORE_ID, createRequest(SHIFT_ID), ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("確定");
  }

  @Test
  @DisplayName("現店舗に居ないキャストの記録が 404 になること")
  void rejectsAttendanceForUnknownCast() {
    when(castService.existsInStoreForUpdate(STORE_ID, CAST_ID)).thenReturn(false);

    assertThatThrownBy(() -> attendanceService.record(STORE_ID, createRequest(null), ACTOR_ID))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  @DisplayName("未取消の一意性違反が 409 へ写り、当たった索引で文言が分かれること")
  void translatesActiveUniquenessViolations() {
    when(castService.existsInStoreForUpdate(STORE_ID, CAST_ID)).thenReturn(true);
    when(businessDateService.businessDateOf(START)).thenReturn(DERIVED_BUSINESS_DATE);
    when(attendanceRepository.saveAndFlush(any()))
        .thenThrow(uniqueViolation("uq_t_attendances_active_cast_business_date"))
        .thenThrow(uniqueViolation("uq_t_attendances_active_shift"));

    assertThatThrownBy(() -> attendanceService.record(STORE_ID, createRequest(null), ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("営業日");
    assertThatThrownBy(() -> attendanceService.record(STORE_ID, createRequest(null), ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("シフト");
  }

  @Test
  @DisplayName("訂正が編集前のスナップショットを残してから就地更新すること")
  void correctionPersistsThePreEditSnapshot() {
    Attendance attendance =
        Attendance.record(
            STORE_ID, CAST_ID, null, DERIVED_BUSINESS_DATE, START, null, "1番待機室", ACTOR_ID);
    stubLocked(attendance);
    when(attendanceRepository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

    attendanceService.correct(
        STORE_ID, "att-1", VERSION, correctionRequest(SHIFT_WORK_DATE), ACTOR_ID);

    ArgumentCaptor<AttendanceCorrection> captor =
        ArgumentCaptor.forClass(AttendanceCorrection.class);
    verify(correctionRepository).save(captor.capture());
    AttendanceCorrection snapshot = captor.getValue();
    assertThat(snapshot.getBusinessDate()).isEqualTo(DERIVED_BUSINESS_DATE);
    assertThat(snapshot.getActualEndAt()).isNull();
    assertThat(snapshot.getWaitingPlace()).isEqualTo("1番待機室");
    assertThat(snapshot.getCorrectedBy()).isEqualTo(ACTOR_ID);
    assertThat(snapshot.getCorrectedAt()).isNotNull();
    assertThat(snapshot.getStoreId()).as("訂正履歴は実績の店舗を写すこと").isEqualTo(STORE_ID);

    assertThat(attendance.getBusinessDate()).isEqualTo(SHIFT_WORK_DATE);
    assertThat(attendance.getActualEndAt()).isEqualTo(START.plusHours(4));
  }

  @Test
  @DisplayName("シフト紐づきの実績の営業日をシフトの勤務日からずらす訂正を拒否すること")
  void correctionCannotDetachBusinessDateFromTheShift() {
    Attendance attendance =
        Attendance.record(
            STORE_ID, CAST_ID, SHIFT_ID, SHIFT_WORK_DATE, START, null, null, ACTOR_ID);
    stubLocked(attendance);
    when(shiftRepository.findByIdAndStoreIdForUpdate(SHIFT_ID, STORE_ID))
        .thenReturn(Optional.of(shift(CAST_ID)));

    assertThatThrownBy(
            () ->
                attendanceService.correct(
                    STORE_ID,
                    "att-1",
                    VERSION,
                    correctionRequest(SHIFT_WORK_DATE.minusDays(1)),
                    ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("営業日");
    verify(correctionRepository, never()).save(any());
  }

  @Test
  @DisplayName("取消が標記だけを付け、行を消さないこと")
  void cancellationMarksTheRow() {
    Attendance attendance =
        Attendance.record(
            STORE_ID, CAST_ID, null, DERIVED_BUSINESS_DATE, START, null, null, ACTOR_ID);
    stubLocked(attendance);

    attendanceService.cancel(STORE_ID, "att-1", VERSION, "誤って記録したため", ACTOR_ID);

    assertThat(attendance.isCancelled()).isTrue();
    assertThat(attendance.getCancelledBy()).isEqualTo(ACTOR_ID);
    assertThat(attendance.getCancelledReason()).isEqualTo("誤って記録したため");
    verify(attendanceRepository).save(attendance);
  }

  @Test
  @DisplayName("照会がキャスト指定の有無で読み口を切り替え、どちらも取消済みを除外すること")
  void lookupSwitchesOnCastAndAlwaysExcludesCancelled() {
    Attendance attendance =
        Attendance.record(
            STORE_ID, CAST_ID, null, DERIVED_BUSINESS_DATE, START, null, null, ACTOR_ID);
    when(attendanceRepository
            .findByStoreIdAndBusinessDateAndCancelledAtIsNullOrderByActualStartAtAscIdAsc(
                STORE_ID, DERIVED_BUSINESS_DATE))
        .thenReturn(List.of(attendance));
    when(attendanceRepository
            .findByStoreIdAndBusinessDateAndCastIdAndCancelledAtIsNullOrderByActualStartAtAscIdAsc(
                STORE_ID, DERIVED_BUSINESS_DATE, CAST_ID))
        .thenReturn(List.of());

    assertThat(attendanceService.list(STORE_ID, DERIVED_BUSINESS_DATE, null)).hasSize(1);
    assertThat(attendanceService.list(STORE_ID, DERIVED_BUSINESS_DATE, CAST_ID)).isEmpty();
  }

  private static DataIntegrityViolationException uniqueViolation(String constraintName) {
    return new DataIntegrityViolationException(
        "duplicate key",
        new ConstraintViolationException(
            "duplicate key",
            null,
            ConstraintViolationException.ConstraintKind.UNIQUE,
            constraintName));
  }

  @Test
  @DisplayName("訂正はシフト → 実績の順に押さえ、版が古ければ営業日の拒否より先に 412 で止まること")
  void correctionLocksTheShiftBeforeTheAttendanceAndChecksTheVersionFirst() {
    Attendance attendance =
        Attendance.record(
            STORE_ID, CAST_ID, SHIFT_ID, SHIFT_WORK_DATE, START, null, null, ACTOR_ID);
    stubLocked(attendance);
    when(shiftRepository.findByIdAndStoreIdForUpdate(SHIFT_ID, STORE_ID))
        .thenReturn(Optional.of(shift(CAST_ID)));

    assertThatThrownBy(
            () ->
                attendanceService.correct(
                    STORE_ID,
                    "att-1",
                    VERSION - 1,
                    correctionRequest(SHIFT_WORK_DATE.minusDays(1)),
                    ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);

    var order = inOrder(attendanceRepository, shiftRepository);
    order.verify(attendanceRepository).findShiftLink("att-1", STORE_ID);
    order.verify(shiftRepository).findByIdAndStoreIdForUpdate(SHIFT_ID, STORE_ID);
    order.verify(attendanceRepository).findByIdAndStoreIdForUpdate("att-1", STORE_ID);
    verify(correctionRepository, never()).save(any());
  }

  @Test
  @DisplayName("訂正は実績が無ければ 404 で、何も押さえないこと")
  void correctionOfAnUnknownAttendanceIsNotFound() {
    when(attendanceRepository.findShiftLink("missing", STORE_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                attendanceService.correct(
                    STORE_ID, "missing", VERSION, correctionRequest(SHIFT_WORK_DATE), ACTOR_ID))
        .isInstanceOf(NotFoundException.class);
    verify(shiftRepository, never()).findByIdAndStoreIdForUpdate(any(), any());
  }

  @Test
  @DisplayName("取消は版が古ければ、取消済みの拒否より先に 412 で止まり、標記を書き換えないこと")
  void cancellationRejectsAStaleVersionBeforeTheStateRejection() {
    Attendance attendance =
        Attendance.record(
            STORE_ID, CAST_ID, null, DERIVED_BUSINESS_DATE, START, null, null, ACTOR_ID);
    attendance.cancel("最初の理由", 7L, OffsetDateTime.now());
    stubLocked(attendance);

    assertThatThrownBy(
            () -> attendanceService.cancel(STORE_ID, "att-1", VERSION + 1, "二度目", ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    assertThat(attendance.getCancelledReason()).isEqualTo("最初の理由");

    assertThatThrownBy(() -> attendanceService.cancel(STORE_ID, "att-1", VERSION, "二度目", ACTOR_ID))
        .isInstanceOf(AttendanceStateException.class)
        .hasMessage("既に取消済みの実績です");
    verify(attendanceRepository, never()).save(any());
  }
}
