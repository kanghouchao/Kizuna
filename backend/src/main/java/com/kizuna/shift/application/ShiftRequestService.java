package com.kizuna.shift.application;

import com.kizuna.cast.domain.CastEnrollment;
import com.kizuna.cast.domain.CastEnrollmentRepository;
import com.kizuna.settings.application.BusinessDateService;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.exception.IntegrityViolations;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.persistence.Timestamps;
import com.kizuna.shift.application.ShiftViews.InboxRequest;
import com.kizuna.shift.domain.AttendanceRepository;
import com.kizuna.shift.domain.Shift;
import com.kizuna.shift.domain.ShiftPatch;
import com.kizuna.shift.domain.ShiftRepository;
import com.kizuna.shift.domain.ShiftRequest;
import com.kizuna.shift.domain.ShiftRequestRepository;
import com.kizuna.shift.domain.ShiftRequestStatus;
import com.kizuna.shift.domain.ShiftRequestType;
import com.kizuna.shift.domain.ShiftStatus;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.user.application.BusinessAudit;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 店舗側の出勤希望ユースケース（inbox 閲覧・承認・却下）。新規希望と変更申請の両種別を扱う。 */
@Service
@RequiredArgsConstructor
public class ShiftRequestService {

  private static final Map<DbConstraint, Supplier<RuntimeException>> SLOT_TAKEN =
      Map.of(
          DbConstraint.UQ_T_SHIFTS_SLOT,
          () -> new ConflictException("同じキャストの同じ日時のシフトが既に登録されているため承認できません"));

  private final ShiftRequestRepository shiftRequestRepository;
  private final CastEnrollmentRepository enrollments;
  private final ShiftRepository shiftRepository;
  private final AttendanceRepository attendanceRepository;
  private final BusinessDateService businessDateService;
  private final StoreRepository storeRepository;
  private final BusinessAudit audit;

  @Transactional(readOnly = true)
  public List<InboxRequest> list(Long storeId, String status) {
    List<ShiftRequest> requests =
        status == null
            ? shiftRequestRepository.findByStoreIdOrderByCreatedAtAsc(storeId)
            : shiftRequestRepository.findByStoreIdAndStatusOrderByCreatedAtAsc(
                storeId, parseStatus(status));

    // 変更申請は承認判断に「現行から何がどう変わるか」が必要なため、対象シフトの現行日時を内联する。
    // 承認済みの NEW も shift_id を持つが、そちらは系列の背骨であって差分の提示先ではないので引かない。
    Map<String, Shift> targetShifts =
        shiftRepository
            .findByIdInAndStoreId(
                requests.stream()
                    .filter(request -> request.getType() == ShiftRequestType.CHANGE)
                    .map(ShiftRequest::getShiftId)
                    .filter(Objects::nonNull)
                    .toList(),
                storeId)
            .stream()
            .collect(Collectors.toMap(Shift::getId, Function.identity()));

    // 営業日は行ごとではなく一覧に対して 1 回だけ決める。行ごとに引くと設定の読みが件数だけ走り、
    // 写像の途中で境界を跨げば同じ応答の中で承認可否の基準がずれる。
    LocalDate currentBusinessDate = businessDateService.currentBusinessDate();

    // 実績の有無も一覧に対して 1 回だけ引く。空集合を渡すと in 句が空になるので、その場合は問い合わせない。
    Set<String> shiftsWithActiveAttendance =
        targetShifts.isEmpty()
            ? Set.of()
            : attendanceRepository.findShiftIdsWithActiveAttendance(storeId, targetShifts.keySet());

    Set<String> activeEnrollments =
        enrollments
            .findByIdInAndStoreId(
                requests.stream().map(ShiftRequest::getCastId).distinct().toList(), storeId)
            .stream()
            .filter(CastEnrollment::isMembershipActive)
            .map(CastEnrollment::getId)
            .collect(Collectors.toSet());
    return requests.stream()
        .map(
            request -> {
              Shift target = targetShifts.get(request.getShiftId());
              return new InboxRequest(
                  request,
                  target,
                  activeEnrollments.contains(request.getCastId())
                      && approvable(
                          request, target, currentBusinessDate, shiftsWithActiveAttendance));
            })
        .toList();
  }

  /**
   * この申請を今も承認できるか。approve の各守衛と同じ条件の要約で、inbox が承認不能な申請に承認操作を出さないために使う。
   *
   * <p>目標営業日の終了は種別を問わず効く（NEW は work_date、CHANGE は申請の新 work_date — どちらも同じ欄）。
   * 変更申請だけはさらに適用先シフトの現況にも依る。処理済みも承認できない — 絞り込み無しの一覧は 承認済み・却下済みも返すため、状態を見ないと「押せば必ず失敗する行」に可能と書くことになる。
   *
   * @param currentBusinessDate 一覧全体で共有する現在の営業日
   * @param shiftsWithActiveAttendance 一覧全体で共有する「未取消の実績が付いたシフト」の集合
   */
  private boolean approvable(
      ShiftRequest request,
      Shift target,
      LocalDate currentBusinessDate,
      Set<String> shiftsWithActiveAttendance) {
    if (request.getStatus() != ShiftRequestStatus.PENDING) {
      return false;
    }
    if (request.getWorkDate().isBefore(currentBusinessDate)) {
      return false;
    }
    return request.getType() != ShiftRequestType.CHANGE
        || changeApplicable(request, target, shiftsWithActiveAttendance);
  }

  /**
   * 変更申請の適用先シフトが今も申請時のままか（存在し、確定済み・申請者本人・申請時点の時間帯のまま）で、 かつ未取消の実績が付いていないか。
   *
   * <p>実績の条件は提出時・承認時と同じもので、三面が食い違うと「押せると書いてあるのに必ず失敗する行」か 「押せないと書いてあるのに通る行」のどちらかが出る（ADR 0014）。
   */
  private boolean changeApplicable(
      ShiftRequest request, Shift target, Set<String> shiftsWithActiveAttendance) {
    return target != null
        && target.getStatus() == ShiftStatus.CONFIRMED
        && request.getCastId().equals(target.getCastId())
        && slotUnchanged(request, target)
        && !shiftsWithActiveAttendance.contains(target.getId());
  }

  /** 対象シフトの時間帯が申請時点（original_*）から変わっていないこと。 */
  private boolean slotUnchanged(ShiftRequest request, Shift target) {
    return Objects.equals(target.getWorkDate(), request.getOriginalWorkDate())
        && Objects.equals(target.getStartTime(), request.getOriginalStartTime())
        && Objects.equals(target.getEndTime(), request.getOriginalEndTime());
  }

  /**
   * 出勤希望を承認する。NEW は request の (cast_id, store_id, work_date, start_time, end_time) を原様に CONFIRMED
   * Shift として新規作成し、CHANGE は対象シフトの日時のみを申請値へ更新する（cast_id・status・公開可否
   * は保持し、承認と独立した軸を巻き込まない）。いずれも同一トランザクション。時刻調整は承認後の既存シフト編集で行う。
   *
   * @param published NEW で生まれるシフトの公開可否。null は既定の公開可。内密の出勤はここで非公開を指定して出生させる —
   *     公開状態で生まれてから隠すまでの露出窓を作らない（ADR 0015）
   */
  @Transactional
  public ShiftRequest approve(
      Long storeId, String id, long version, Boolean published, long actorId) {
    var targets =
        shiftRequestRepository
            .findLockTargets(id, storeId)
            .orElseThrow(() -> new NotFoundException("出勤希望が見つかりません: " + id));
    storeRepository.lockAgainstDeletion(storeId);
    boolean activeMembership =
        enrollments
            .findByIdAndStoreIdForUpdate(targets.getCastId(), storeId)
            .filter(CastEnrollment::isMembershipActive)
            .isPresent();
    // 適用先は実績の有無を読んでから書き換えるので、実績の記録・訂正と直列にする
    // （契約は {@link ShiftRepository#findByIdAndStoreIdForUpdate}）。下見の後に消えたシフトは空で返る。
    Optional<Shift> lockedShift =
        targets.getShiftId() == null
            ? Optional.empty()
            : shiftRepository.findByIdAndStoreIdForUpdate(targets.getShiftId(), storeId);
    ShiftRequest request = findOwnRequestForUpdate(storeId, id, version);
    var before = ShiftAuditSnapshot.of(request);
    if (!activeMembership) {
      throw new ConflictException("退店済みの在籍の出勤希望は承認できません");
    }
    request.approve(actorId, Timestamps.now());

    // 目標営業日が終了した希望は承認できない。期限切れ NEW の承認は「過去の確定シフト＝即座の導出欠勤」を
    // 無から作り、飛び込み実績との再結線機構も無い。自動失効は建てないので、申請は却下で終わるか PENDING のまま残る。
    if (businessDateService.hasEnded(request.getWorkDate())) {
      throw new ConflictException("営業日が終了した出勤希望は承認できません");
    }

    if (request.getType() == ShiftRequestType.CHANGE) {
      // 既存シフトの公開可否は承認では動かさないため、指定を黙って捨てずに撥ねる（切替は専用の口が受ける）。
      if (published != null) {
        throw new ServiceException("変更申請の承認では公開可否を指定できません");
      }
      // 対象シフトが削除されると FK（SET NULL）で参照が落ちる。申請は履歴として残るが、適用先が無いため承認はできない。
      // 押さえた申請の参照で判定する。削除の確定は申請の版を進めないので、下見の参照は古いことがある。
      Shift target =
          lockedShift
              .filter(shift -> shift.getId().equals(request.getShiftId()))
              .orElseThrow(() -> new ConflictException("対象のシフトは既に削除されています"));
      // 確定済み・申請者本人・申請時点のままのシフトであることは提出時だけでなく適用時にも要求する
      // （提出後に未確定へ編集された・別キャストへ付け替えられた・時間帯を変更されたシフトを上書きしない）。
      if (target.getStatus() != ShiftStatus.CONFIRMED) {
        throw new ConflictException("確定済みでないシフトには変更を適用できません");
      }
      if (!request.getCastId().equals(target.getCastId())) {
        throw new ConflictException("対象のシフトは別のキャストに変更されています");
      }
      if (!slotUnchanged(request, target)) {
        throw new ConflictException("対象のシフトは申請後に変更されています");
      }
      // 提出後に実績が記録された申請をここで止める。三面（提出・承認・承認可否導出）で同じ条件。
      if (attendanceRepository.hasActiveAttendance(storeId, target.getId())) {
        throw new ConflictException("実績が記録されているシフトには変更を適用できません");
      }
      var shiftBefore = ShiftAuditSnapshot.of(target);
      target.apply(
          new ShiftPatch(
              null, request.getWorkDate(), request.getStartTime(), request.getEndTime(), null));
      target.stampUpdatedBy(actorId);
      boolean changed = !shiftBefore.equals(ShiftAuditSnapshot.of(target));
      shiftRepository.save(target);
      flushWithinSlotUniqueness();
      if (changed)
        audit.record(
            actorId,
            target.getStoreId(),
            "SHIFT_UPDATED",
            "SHIFT",
            target.getId(),
            "SHIFT_REQUEST",
            request.getId(),
            shiftBefore.values(),
            ShiftAuditSnapshot.of(target).values());
    } else {
      Shift shift =
          Shift.builder()
              .castId(request.getCastId())
              .workDate(request.getWorkDate())
              .startTime(request.getStartTime())
              .endTime(request.getEndTime())
              .status(ShiftStatus.CONFIRMED)
              .published(published == null || published)
              .createdBy(actorId)
              .build();
      shift.setStoreId(storeId);
      // 生成したシフトを申請行へ結び、希望→確定の一跳を辿れるようにする（系列の背骨）。
      request.linkShift(shiftRepository.save(shift).getId());
      flushWithinSlotUniqueness();
      audit.record(
          actorId,
          shift.getStoreId(),
          "SHIFT_CREATED",
          "SHIFT",
          shift.getId(),
          "SHIFT_REQUEST",
          request.getId(),
          Map.of(),
          ShiftAuditSnapshot.of(shift).values());
    }

    shiftRequestRepository.save(request);
    shiftRequestRepository.flush();
    audit.record(
        request.getProcessedBy(),
        request.getStoreId(),
        "SHIFT_REQUEST_APPROVED",
        "SHIFT_REQUEST",
        request.getId(),
        null,
        null,
        before.values(),
        ShiftAuditSnapshot.of(request).after(before));
    return request;
  }

  /** 承認が生む・動かすシフトが既存の枠に当たったら、取引ごと巻き戻して申請を受付中に残す。欄を持たない操作なので details は付けない。 */
  private void flushWithinSlotUniqueness() {
    IntegrityViolations.translateOnFailure(
        () -> {
          shiftRepository.flush();
          return null;
        },
        SLOT_TAKEN);
  }

  @Transactional
  public ShiftRequest decline(Long storeId, String id, long version, long actorId) {
    ShiftRequest request = findOwnRequestForUpdate(storeId, id, version);
    var before = ShiftAuditSnapshot.of(request);
    request.decline(actorId, Timestamps.now());
    shiftRequestRepository.save(request);
    shiftRequestRepository.flush();
    audit.record(
        request.getProcessedBy(),
        request.getStoreId(),
        "SHIFT_REQUEST_DECLINED",
        "SHIFT_REQUEST",
        request.getId(),
        null,
        null,
        before.values(),
        ShiftAuditSnapshot.of(request).after(before));
    return request;
  }

  private ShiftRequest findOwnRequestForUpdate(Long storeId, String id, long version) {
    ShiftRequest request =
        shiftRequestRepository
            .findByIdAndStoreIdForUpdate(id, storeId)
            .orElseThrow(() -> new NotFoundException("出勤希望が見つかりません: " + id));
    request.requireVersion(version);
    return request;
  }

  private ShiftRequestStatus parseStatus(String status) {
    try {
      return ShiftRequestStatus.valueOf(status);
    } catch (IllegalArgumentException ex) {
      throw new ServiceException("不正なステータスです: " + status);
    }
  }
}
