package com.kizuna.shift.application;

import com.kizuna.cast.application.CastService;
import com.kizuna.settings.application.BusinessDateService;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.exception.IntegrityViolations;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.persistence.Timestamps;
import com.kizuna.shift.application.ShiftCommand.CorrectAttendance;
import com.kizuna.shift.application.ShiftCommand.RecordAttendance;
import com.kizuna.shift.domain.Attendance;
import com.kizuna.shift.domain.AttendanceCorrection;
import com.kizuna.shift.domain.AttendanceCorrectionRepository;
import com.kizuna.shift.domain.AttendanceRepository;
import com.kizuna.shift.domain.Shift;
import com.kizuna.shift.domain.ShiftRepository;
import com.kizuna.shift.domain.ShiftStatus;
import com.kizuna.user.application.BusinessAudit;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 当日実績（実際に出勤した事実）の記録・訂正・取消のユースケース。
 *
 * <p>記録は店舗側（SHIFT_MANAGE）が行い、キャスト本人の打刻も事後補記の時限も無い。行の存在そのものが出勤確認で、 確認フラグや状態機械は持たない（ADR 0014）。
 *
 * <p>物理削除の口はここに無い。法定保存（労基法 109 条）の対象なので、誤建行は取消標記で導出・照会から外すだけである。
 */
@Service
@RequiredArgsConstructor
public class AttendanceService {

  /**
   * 未取消の実績の一意性（1 シフトにつき 1 行・1 営業日 1 キャストにつき 1 行）を破った書き込みの写像。
   *
   * <p>事前照会は置かない。置いても並行の敗者は結局この索引に当たるので、判定を二重に持たずに DB の一枚で受ける。
   */
  private static final Map<DbConstraint, Supplier<RuntimeException>> DUPLICATE_ACTIVE_ATTENDANCE =
      Map.of(
          DbConstraint.UQ_T_ATTENDANCES_ACTIVE_SHIFT,
          () -> new ConflictException("このシフトの実績は既に記録されています"),
          DbConstraint.UQ_T_ATTENDANCES_ACTIVE_CAST_BUSINESS_DATE,
          () -> new ConflictException("このキャストの当該営業日の実績は既に記録されています"));

  private final AttendanceRepository attendanceRepository;
  private final AttendanceCorrectionRepository correctionRepository;
  private final ShiftRepository shiftRepository;
  private final CastService castService;
  private final BusinessDateService businessDateService;
  private final BusinessAudit audit;

  /** （キャスト・店舗・営業日）での照会。取消済みは常に除外される。 */
  @Transactional(readOnly = true)
  public List<Attendance> list(Long storeId, LocalDate businessDate, String castId) {
    return castId == null
        ? attendanceRepository
            .findByStoreIdAndBusinessDateAndCancelledAtIsNullOrderByActualStartAtAscIdAsc(
                storeId, businessDate)
        : attendanceRepository
            .findByStoreIdAndBusinessDateAndCastIdAndCancelledAtIsNullOrderByActualStartAtAscIdAsc(
                storeId, businessDate, castId);
  }

  @Transactional
  public Attendance record(Long storeId, RecordAttendance command, long actorId) {
    // 実績行はキャストとシフトの両方を指す。押さえる順序は系全体で キャスト → シフト に揃える
    // （逆順に押さえるとキャスト削除の連鎖と環になる。契約は CastEnrollmentRepository#findByIdAndStoreIdForUpdate）。
    if (!castService.existsInStoreForUpdate(storeId, command.castId())) {
      throw new NotFoundException("キャストが見つかりません: " + command.castId());
    }
    Attendance attendance =
        Attendance.record(
            storeId,
            command.castId(),
            command.shiftId(),
            resolveBusinessDate(storeId, command),
            command.actualStartAt(),
            command.actualEndAt(),
            command.waitingPlace(),
            actorId);
    saveWithinUniqueness(attendance);
    audit.record(
        actorId,
        attendance.getStoreId(),
        "ATTENDANCE_RECORDED",
        "ATTENDANCE",
        attendance.getId(),
        null,
        null,
        Map.of(),
        ShiftAuditSnapshot.of(attendance).after(null));
    return attendance;
  }

  /** 記入の誤りを訂正し、同一トランザクションで編集前の姿を訂正履歴へ残す。 */
  @Transactional
  public Attendance correct(
      Long storeId, String id, long version, CorrectAttendance command, long actorId) {
    // 押さえる順序はシフト → 実績（ADR 0016）。シフトの参照は不変なので、下見の値で先に押さえてよい。
    String shiftId =
        attendanceRepository
            .findShiftLink(id, storeId)
            .orElseThrow(() -> new NotFoundException("実績が見つかりません: " + id))
            .getShiftId();
    Shift shift = shiftId == null ? null : findShiftForUpdate(storeId, shiftId);
    Attendance attendance = findAttendanceForUpdate(storeId, id, version);
    requireInheritedBusinessDate(shift, command.businessDate());

    var before = ShiftAuditSnapshot.of(attendance);
    var correction =
        correctionRepository.save(
            AttendanceCorrection.snapshotOf(attendance, actorId, Timestamps.now()));
    attendance.correct(
        command.businessDate(),
        command.actualStartAt(),
        command.actualEndAt(),
        command.waitingPlace(),
        actorId);
    saveWithinUniqueness(attendance);
    audit.record(
        actorId,
        attendance.getStoreId(),
        "ATTENDANCE_CORRECTED",
        "ATTENDANCE",
        attendance.getId(),
        "ATTENDANCE_CORRECTION",
        correction.getId(),
        before.values(),
        ShiftAuditSnapshot.of(attendance).after(before));
    return attendance;
  }

  /** 誤建の実績に取消標記を付ける。行は残り、導出・照会から外れるだけである。 */
  @Transactional
  public void cancel(Long storeId, String id, long version, String reason, long actorId) {
    Attendance attendance = findAttendanceForUpdate(storeId, id, version);
    var before = ShiftAuditSnapshot.of(attendance);
    attendance.cancel(reason, actorId, Timestamps.now());
    attendanceRepository.save(attendance);
    attendanceRepository.flush();
    audit.record(
        actorId,
        attendance.getStoreId(),
        "ATTENDANCE_CANCELLED",
        "ATTENDANCE",
        attendance.getId(),
        null,
        null,
        before.values(),
        ShiftAuditSnapshot.of(attendance).after(before));
  }

  /** 帰属営業日を決める。優先順があり、シフトに紐づく実績はシフトの勤務日を継承する — 実開始が日付変更時刻を跨いでも 予実は同じ営業日に居る。飛び込みだけが実開始時刻から判定される。 */
  private LocalDate resolveBusinessDate(Long storeId, RecordAttendance command) {
    if (command.shiftId() == null) {
      return businessDateService.businessDateOf(command.actualStartAt());
    }
    Shift shift = findShiftForUpdate(storeId, command.shiftId());
    if (!shift.getCastId().equals(command.castId())) {
      throw new ConflictException(
          "シフトのキャストと実績のキャストが一致しません", Map.of("shift_id", "シフトのキャストと実績のキャストが一致しません"));
    }
    // 実績が指せるのは確定シフトだけ（ADR 0014）。下書きに実績を付けると、店舗内で消せるはずの
    // 下書きが法定保存対象に参照され、以後 #732 の禁改・削除拒否から出られなくなる。
    if (shift.getStatus() != ShiftStatus.CONFIRMED) {
      throw new ConflictException(
          "確定していないシフトには実績を紐づけられません", Map.of("shift_id", "確定していないシフトには実績を紐づけられません"));
    }
    return shift.getWorkDate();
  }

  /** シフト紐づきの実績の営業日は継承であって選択ではない。訂正でずらせてしまうと予実が別の営業日へ割れる。 */
  private static void requireInheritedBusinessDate(Shift shift, LocalDate businessDate) {
    if (shift == null) {
      return;
    }
    if (!shift.getWorkDate().equals(businessDate)) {
      throw new ConflictException(
          "シフトに紐づく実績の営業日はシフトの勤務日と一致していなければなりません",
          Map.of("business_date", "シフトに紐づく実績の営業日はシフトの勤務日と一致していなければなりません"));
    }
  }

  private Attendance saveWithinUniqueness(Attendance attendance) {
    return IntegrityViolations.translateOnFailure(
        () -> attendanceRepository.saveAndFlush(attendance), DUPLICATE_ACTIVE_ATTENDANCE);
  }

  private Attendance findAttendanceForUpdate(Long storeId, String id, long version) {
    Attendance attendance =
        attendanceRepository
            .findByIdAndStoreIdForUpdate(id, storeId)
            .orElseThrow(() -> new NotFoundException("実績が見つかりません: " + id));
    attendance.requireVersion(version);
    return attendance;
  }

  /**
   * 営業日の継承元になるシフトを押さえて引く。記録も訂正もここを通る。
   *
   * <p>押さえる理由と契約は {@link ShiftRepository#findByIdAndStoreIdForUpdate} にある。読むだけに見えて、読んだ値を
   * 自分の行へ物化する以上、シフト側の更新と直列でなければ食い違う。
   */
  private Shift findShiftForUpdate(Long storeId, String shiftId) {
    return shiftRepository
        .findByIdAndStoreIdForUpdate(shiftId, storeId)
        .orElseThrow(() -> new NotFoundException("シフトが見つかりません: " + shiftId));
  }
}
