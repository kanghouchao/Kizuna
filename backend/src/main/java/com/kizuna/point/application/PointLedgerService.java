package com.kizuna.point.application;

import com.kizuna.member.application.MemberLookupService;
import com.kizuna.point.domain.InsufficientPointBalanceException;
import com.kizuna.point.domain.OrderGrantTotalView;
import com.kizuna.point.domain.PlannedAllocation;
import com.kizuna.point.domain.PointAllocation;
import com.kizuna.point.domain.PointAllocationRepository;
import com.kizuna.point.domain.PointConsumption;
import com.kizuna.point.domain.PointEntry;
import com.kizuna.point.domain.PointEntryRepository;
import com.kizuna.point.domain.PointLedger;
import com.kizuna.point.domain.PointLot;
import com.kizuna.point.domain.PointRollback;
import com.kizuna.point.domain.PointRollbackRepository;
import com.kizuna.settings.application.PointSettings;
import com.kizuna.settings.application.SystemConfigService;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.user.application.BusinessAudit;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * ポイント台帳への書き込みと残高照会の受け口。
 *
 * <p>伝播は既定の REQUIRED。受注完了のように「オーダーの確定とポイントの付与が同時に成立するか、どちらも成立しないか」を
 * 求める呼出が呼び元のトランザクションへ合流できるようにするため、 イベントによる非同期化はしていない。
 */
@Service
@RequiredArgsConstructor
@Transactional
public class PointLedgerService {

  /** 退会済み会員のポイント利用を断る固定文言。見込みと帰属の物化が同じ文言で断る。 */
  public static final String WITHDRAWN_USAGE_REJECTION = "退会済みの会員のポイントは利用できません";

  /** 巻き戻しが退会済み会員へ戻した残高を同じ取引で再び消去するときの固定文言（ADR 0030）。 */
  public static final String WITHDRAWN_RECLEAR_REASON = "退会済み会員のため消去";

  private final BusinessAudit businessAudit;
  private final MemberLookupService memberLookupService;
  private final PointEntryRepository pointEntryRepository;
  private final PointAllocationRepository pointAllocationRepository;
  private final PointRollbackRepository pointRollbackRepository;
  private final SystemConfigService systemConfigService;
  private final Clock clock;

  /**
   * 会計金額に対して付与されるポイント数。台帳へは書き込まない。
   *
   * <p>付与基準は入力された会計金額そのもので、ポイント利用による控除は差し引かない。
   *
   * <p>設定が未投入（単位金額または単位あたり付与が 0 以下）なら 0 を返す — 設定の不備で受注完了そのものが失敗しないようにする。
   *
   * <p>算出した付与が int で表せないほど大きい場合は例外で拒否する — 0 や上限へ黙って丸めると、台帳か画面に出した見込みのどちらかが嘘になる。
   */
  @Transactional(readOnly = true)
  public int previewGrant(int totalFee) {
    PointSettings settings = systemConfigService.pointSettings();
    if (settings.grantUnitAmount() <= 0 || settings.grantPointsPerUnit() <= 0) {
      return 0;
    }
    // 単位あたりの付与が大きい設定では int の乗算が回り込み、負の付与や桁違いの付与が台帳へ入る。
    // 入力の会計金額は非負なので、long で計算すれば回り込まずに上限の超過だけを見分けられる。
    long granted =
        (long) Math.floorDiv(totalFee, settings.grantUnitAmount()) * settings.grantPointsPerUnit();
    if (granted > Integer.MAX_VALUE) {
      throw new ConflictException("付与ポイントが扱える上限を超えています。付与設定か会計金額を確認してください");
    }
    return (int) granted;
  }

  /** ポイント利用の単位。設定が 0 以下なら 1（＝単位の制約なし）とみなす。 */
  @Transactional(readOnly = true)
  public int usageUnit() {
    int unit = systemConfigService.pointSettings().usageUnit();
    return unit <= 0 ? 1 : unit;
  }

  /**
   * 受注会計の見込み（残高・利用単位・付与予定）と利用の可否。台帳へは書かず、行ロックも取らない。
   *
   * <p>可否は {@link #useForOrder} と同じ引き当て計画で判じ、否なら理由を値で返す — 試算済みの要求を 409 で差し戻すかは 確認値を持つ呼出側が決める。利用 0
   * は引き当てを作らない（計画は 1 以上しか受けない）。
   */
  @Transactional(readOnly = true)
  public PointQuote quote(long memberId, int grantBasis, int usePoints) {
    int unit = usageUnit();
    PointLedger ledger = ledgerOf(pointEntryRepository.findCredits(memberId));
    // 退会済み会員は付与も利用も受けない（ADR 0030）。帰属の物化と同じ結果を見込みで返し、完了の照合を一致させる。
    if (memberLookupService.isWithdrawn(memberId)) {
      return new PointQuote(
          ledger.balance(), unit, 0, usePoints != 0 ? WITHDRAWN_USAGE_REJECTION : null);
    }
    String rejection = null;
    if (usePoints != 0) {
      try {
        ledger.planRedemption(usePoints, unit);
      } catch (ServiceException | InsufficientPointBalanceException ex) {
        rejection = ex.getMessage();
      }
    }
    return new PointQuote(ledger.balance(), unit, previewGrant(grantBasis), rejection);
  }

  /** {@code rejection} は利用できないときだけ持つ、利用者へ示す理由。 */
  public record PointQuote(long balance, int usageUnit, int grantPoints, String rejection) {}

  /** 会員の現在残高。1 件の仕訳は int でも、台帳全体の合計は int を超えうる。 */
  @Transactional(readOnly = true)
  public long balance(long memberId) {
    return ledgerOf(pointEntryRepository.findCredits(memberId)).balance();
  }

  /** 期限ごとの利用可能残高。期限なしは {@code expiresOn} が null で末尾。 */
  public record ExpiryBalance(LocalDate expiresOn, long points) {}

  /** 会員の利用可能残高の期限別内訳。合計は {@link #balance} に一致する。 */
  @Transactional(readOnly = true)
  public List<ExpiryBalance> balanceByExpiry(long memberId) {
    return ledgerOf(pointEntryRepository.findCredits(memberId)).balanceByExpiry().stream()
        .map(b -> new ExpiryBalance(b.expiresOn(), b.points()))
        .toList();
  }

  /**
   * 会員の受注付与の累計純額（取消仕訳の控除後）。会員ランクの昇格指標であり、取消で減りうる。
   *
   * <p>返すのは合計だけで、仕訳そのものは公開しない — 昇格の判定に要るのは指標の値だけで、行を渡すと追加型台帳の 不変条件が外から触れるようになる。
   */
  @Transactional(readOnly = true)
  public long netGrantedPointsFor(long memberId) {
    return pointEntryRepository.sumNetOrderGrants(memberId);
  }

  /**
   * 指定店舗に帰属する仕訳が存在するか。
   *
   * <p>返すのは有無だけで、仕訳そのものは公開しない — 店舗の削除可否を判定する側は「その店舗で起きた記録があるか」しか
   * 必要とせず、行を渡すと追加型台帳の不変条件が外から触れるようになるため。
   */
  @Transactional(readOnly = true)
  public boolean hasEntriesForStore(long storeId) {
    return pointEntryRepository.existsByOriginatingStoreId(storeId);
  }

  /**
   * 指定した会員に対する、受注ごとの付与ポイント。付与の無い受注は結果に現れない（呼出側が 0 とみなす）。
   *
   * <p>返すのは合計だけで、仕訳そのものは公開しない — 来店 1 件に添える「その来店で得たポイント」は台帳の付与行からしか
   * 導けないが、行を渡すと追加型台帳の不変条件が外から触れるようになる。
   *
   * <p>会員 ID を要求するのは、1 件の受注に別々の会員の付与が並びうるため。誤帰属を無効化しても付与行は台帳に残る（訂正は別段の手動調整）ので、 受注 ID
   * だけで足すと、その受注を申領した正しい本人の来店に前の会員の付与が現れる。
   *
   * <p>合計が long なのは残高と同じ理由 — 1 件の仕訳は int でも、積み上げた合計は int を超えうる。読み取りで丸めて例外にするより、 台帳が表せる値をそのまま返す。
   *
   * <p>一覧の 1 ページ分をまとめて引く。行ごとに引くと、来店が増えるほど問い合わせが線形に増える。
   */
  @Transactional(readOnly = true)
  public Map<String, Long> grantedPointsByOrder(long memberId, Collection<String> orderIds) {
    if (orderIds.isEmpty()) {
      return Map.of();
    }
    return pointEntryRepository.sumGrantsByOrderIds(memberId, orderIds).stream()
        .collect(Collectors.toMap(OrderGrantTotalView::getOrderId, OrderGrantTotalView::getTotal));
  }

  /** 受注完了に伴う付与。会計金額から付与額を決めて記帳する。付与が 0 なら台帳へ何も書かない。 */
  public GrantedPoints grantForOrder(
      long memberId, String orderId, Long storeId, int totalFee, Long actorUserId) {
    int granted = previewGrant(totalFee);
    return new GrantedPoints(
        granted, grantPlannedForOrder(memberId, orderId, storeId, granted, actorUserId));
  }

  /**
   * 記帳した付与。
   *
   * @param points 実際に付与したポイント数
   * @param entryId 記帳した仕訳。付与が 0 なら台帳へ行を書かないので null
   */
  public record GrantedPoints(int points, Long entryId) {}

  /**
   * 確定済みの付与額をそのまま記帳する（伝票トークンの申領）。付与が 0 なら台帳へ何も書かない。
   *
   * <p>額を呼出側から受け取るのは、その額が<b>完了時点</b>の付与規則で確定しているため。ここで会計金額から
   * 計算し直すと、申領の早い遅い（＝その間の付与設定の変更）で同じ会計が別のポイントになる。
   *
   * @return 記帳した仕訳の ID。付与が 0 なら台帳へ行を書かないので null
   */
  public Long grantPlannedForOrder(
      long memberId, String orderId, Long storeId, int plannedPoints, Long actorUserId) {
    if (plannedPoints == 0) {
      return null;
    }
    return pointEntryRepository
        .save(PointEntry.grantForOrder(memberId, orderId, storeId, plannedPoints, actorUserId))
        .getId();
  }

  /** 受注会計でのポイント利用。期限の早いロットから引き当てる。 */
  public void useForOrder(
      long memberId, String orderId, Long storeId, int points, Long actorUserId) {
    List<PlannedAllocation> plan = lockedLedgerOf(memberId).planRedemption(points, usageUnit());
    pointEntryRepository.save(
        PointEntry.useForOrder(
            memberId, orderId, storeId, points, allocationsOf(plan), actorUserId));
  }

  /**
   * 運用者による手動調整。加算は新しいロットになり、減算は既存ロットを期限の早い順に引き当てる。
   *
   * <p>冪等キーが既に記帳済みなら再送とみなし、内容が一致すれば何も書かずに戻る（残高は呼出側が読み直す）。 内容が異なれば 409 —
   * 初回の成立を知らない利用者の「修正のつもりの再送」を静黙な二重記帳にしない（ADR 0007）。
   *
   * <p>再送の判定は入力検証より先に行う。初回の記帳後に業務日が進むと、同じ内容の再送が期限検証で 撥ねられてしまう（正当な再送が 400 になる）ため。
   */
  public void adjust(
      long memberId,
      Long storeId,
      int delta,
      String reason,
      LocalDate expiresOn,
      Long actorUserId,
      String idempotencyKey) {
    PointEntry committed = pointEntryRepository.findByIdempotencyKey(idempotencyKey).orElse(null);
    if (committed != null) {
      requireSameContent(committed, memberId, storeId, delta, reason, expiresOn);
      return;
    }
    if (delta == 0) {
      throw new ServiceException("増減は 0 以外で指定してください");
    }
    if (delta > 0) {
      // 退会済み会員の残高は常に零（ADR 0030）。関連の解除で顧客経路からは到達しないが、守衛は台帳側にも置く。
      // 会員行を押さえてから判定する — 押さえないと並行する退会の消去の後にこの加算が確定する。
      memberLookupService.lockForBalanceConfirmation(memberId);
      if (memberLookupService.isWithdrawn(memberId)) {
        throw new ConflictException("退会済みの会員にはポイントを付与できません");
      }
      // 期限当日はまだ使えるため撥ねるのは本日より前だけ。過去の期限を通すと、記帳は成功したのに
      // その加算が一度も残高に現れない仕訳が積まれる。
      if (expiresOn != null && expiresOn.isBefore(businessToday())) {
        throw new ServiceException("有効期限に過去の日付は指定できません");
      }
      saveAdjustment(
          PointEntry.manualAdjust(
              memberId, storeId, delta, reason, expiresOn, List.of(), actorUserId, idempotencyKey));
      return;
    }
    if (expiresOn != null) {
      throw new ServiceException("減算の調整に有効期限は指定できません");
    }
    List<PlannedAllocation> plan = lockedLedgerOf(memberId).planConsumption(-delta);
    saveAdjustment(
        PointEntry.manualAdjust(
            memberId,
            storeId,
            delta,
            reason,
            null,
            allocationsOf(plan),
            actorUserId,
            idempotencyKey));
  }

  private void saveAdjustment(PointEntry entry) {
    pointEntryRepository.save(entry);
    businessAudit.record(
        entry.getActorUserId(),
        entry.getOriginatingStoreId(),
        "POINT_MANUALLY_ADJUSTED",
        "MEMBER",
        entry.getMemberId().toString(),
        "POINT_ENTRY",
        String.valueOf(entry.getId()),
        Map.of(),
        Map.of("amount", Integer.toString(entry.getAmount()), "reason", entry.getReason()));
  }

  /** 同一キーの再送は、初回と内容が一致するときだけ再送と認める。実行者は比較しない — 操作の同一性はキーが表す。 */
  private static void requireSameContent(
      PointEntry committed,
      long memberId,
      Long storeId,
      int delta,
      String reason,
      LocalDate expiresOn) {
    boolean same =
        committed.getMemberId() == memberId
            && Objects.equals(committed.getOriginatingStoreId(), storeId)
            && committed.getAmount() == delta
            && Objects.equals(committed.getReason(), reason)
            && Objects.equals(committed.getExpiresOn(), expiresOn);
    if (!same) {
      throw new ConflictException("初回の調整は既に成立しています。残高を確認のうえ、必要なら新しい調整として実行してください");
    }
  }

  /**
   * 誤帰属の訂正（ADR 0012）。宛先の会員は呼出側が帰属記録から解いて渡し、この層は台帳の規律だけを見る。
   *
   * <p>再送の判定も引き当ての規則も手動調整と同じである。違うのは、どの帰属記録を訂正したかを指し返すことと、加算を 受け付けないこと —
   * この口の授権は「その付与が誤りだった」ことにだけ由来し、与える方向は含まない。
   *
   * <p>減算は期限の早いロットから引く。誤って付与されたロットを狙い撃ちにはしないので、そのロットへ既に引き当て済みの
   * 消費行には触れず、「引き当ての合計は減算量に一致する」が最初から最後まで破れない。
   *
   * @return 今回記帳した仕訳の ID。再送で何も書かなかったときは空
   */
  public Optional<Long> correctForAttribution(
      long memberId,
      Long storeId,
      int delta,
      String reason,
      Long actorUserId,
      String idempotencyKey,
      long correctedAttributionId) {
    PointEntry committed = pointEntryRepository.findByIdempotencyKey(idempotencyKey).orElse(null);
    if (committed != null) {
      requireSameCorrection(committed, memberId, storeId, delta, reason, correctedAttributionId);
      return Optional.empty();
    }
    if (delta >= 0) {
      throw new ServiceException("訂正は減算で指定してください");
    }
    List<PlannedAllocation> plan = lockedLedgerOf(memberId).planConsumption(-delta);
    return Optional.of(
        pointEntryRepository
            .save(
                PointEntry.correctAttribution(
                    memberId,
                    storeId,
                    delta,
                    reason,
                    allocationsOf(plan),
                    actorUserId,
                    idempotencyKey,
                    correctedAttributionId))
            .getId());
  }

  /** 訂正の再送判定。宛先の帰属記録まで一致して初めて再送と認める — 同じキーで別の帰属を訂正する要求は取り違えであって再送ではない。 */
  private static void requireSameCorrection(
      PointEntry committed,
      long memberId,
      Long storeId,
      int delta,
      String reason,
      long correctedAttributionId) {
    boolean same =
        committed.getMemberId() == memberId
            && Objects.equals(committed.getOriginatingStoreId(), storeId)
            && committed.getAmount() == delta
            && Objects.equals(committed.getReason(), reason)
            && Objects.equals(committed.getCorrectedAttributionId(), correctedAttributionId);
    if (!same) {
      throw new ConflictException("初回の訂正は既に成立しています。台帳を確認のうえ、必要なら新しい訂正として実行してください");
    }
  }

  /**
   * 指定した帰属記録群に対して既に引かれた量。訂正は減算なので、正の値に直して返す。
   *
   * <p>記録 1 件ではなく群で受ける理由は {@link PointEntryRepository#sumCorrectionsExcludingKey} に記す — 引き比べる相手である
   * {@link #grantedPointsByOrder} が受注と会員で数えるため、訂正も同じ作用域で数えなければ上限の判定が壊れる。
   *
   * <p>渡された冪等キーを持つ行は数えない。数えると、応答を取り逃した正当な再送が自分自身の初回記帳によって 累計上限の超過と判じられる。
   */
  @Transactional(readOnly = true)
  public long correctedPointsFor(Collection<Long> attributionIds, String excludeIdempotencyKey) {
    if (attributionIds.isEmpty()) {
      return 0;
    }
    return -pointEntryRepository.sumCorrectionsExcludingKey(attributionIds, excludeIdempotencyKey);
  }

  /**
   * この冪等キーの記帳が既に成立しているか。
   *
   * <p>台帳の内側では再送の判定を入力検証より先に置いている（ADR 0007）。台帳の<b>外側</b>で現況を材料に判じる
   * 検証を持つ呼出側は、その検証を再送へ当てないためにこの述語を要する — 初回の commit
   * のあとに現況が動くと、正当な再送が「今は通せない要求」として撥ねられ、台帳が冪等キーで収束させる機会そのものが失われる。
   *
   * <p>返すのは有無だけで仕訳は公開しない。内容の一致は記帳の入口が判じる責務であり、外へ出すと二重に判定が生まれる。
   */
  @Transactional(readOnly = true)
  public boolean isIdempotencyKeyCommitted(String idempotencyKey) {
    return pointEntryRepository.findByIdempotencyKey(idempotencyKey).isPresent();
  }

  /** 指定した帰属記録群に対して既に引かれた量。判定ではなく表示に使うので、どの行も除かずに数える。 */
  @Transactional(readOnly = true)
  public long correctedPointsFor(Collection<Long> attributionIds) {
    if (attributionIds.isEmpty()) {
      return 0;
    }
    return -pointEntryRepository.sumCorrections(attributionIds);
  }

  /**
   * 加算仕訳 1 件の取消。未消費分だけを打ち消す仕訳を積み、元の行は書き換えない。
   *
   * <p>取消も引き当てを書く消費なので、未消費分を数える前に消費経路と同じ行ロックを取る。取らないと、並行する利用が
   * 同じ残りを引き当てた後に取消が古い未消費分を打ち消し、ロットの引き当て合計が加算量を超える。
   */
  public void cancel(long entryId, String reason, Long actorUserId) {
    PointEntry original =
        pointEntryRepository
            .findById(entryId)
            .orElseThrow(() -> new NotFoundException("ポイント仕訳が見つかりません"));
    lockedLedgerOf(original.getMemberId());
    int available = original.getAmount() - consumedBy(List.of(entryId)).getOrDefault(entryId, 0);
    pointEntryRepository.save(PointEntry.cancel(original, available, reason, actorUserId));
  }

  /** その受注が既に巻き戻されているか。事後申領の入口が拒否を決める述語。 */
  @Transactional(readOnly = true)
  public boolean isRolledBack(String orderId) {
    return pointRollbackRepository.existsByOrderId(orderId);
  }

  /**
   * 巻き戻しで動く量の下見。既に巻き戻された受注では、打ち消す対象も逆転する対象も残っていないので両方 0 になる。
   *
   * <p>返すのは合計だけで仕訳の行は渡さない（追加型台帳の不変条件を外から触らせない）。
   */
  @Transactional(readOnly = true)
  public PointRollbackPreview previewRollbackForOrder(String orderId) {
    List<PointEntry> uses = pendingUsesOf(orderId);
    Map<Long, Integer> returning = returnedAmountsByLot(uses);
    List<PointEntry> targets = cancellationTargets(orderId, returning.keySet());
    return new PointRollbackPreview(
        pointRollbackRepository.existsByOrderId(orderId),
        cancellablePointsOf(targets, returning),
        uses.stream().mapToLong(use -> -use.getAmount()).sum());
  }

  /**
   * 受注 1 件を根拠とするポイントの授受を打ち消す（巻き戻し）。
   *
   * <p>操作記録は<b>打ち消す対象の有無に関わらず</b>書く。伝票トークンの付与予定額は完了時点で固定され再発行でも 計算し直されないため、記録が無ければ 90
   * 日窓内の申領が原額の付与を積み直せてしまう。台帳の仕訳は打ち消す対象があるときだけ積む。
   *
   * <p>順序は<b>利用の逆転 → 付与の取消</b>。本受注の利用が本受注の付与を消費していた場合、逆順だと付与の未消費分が 小さいまま数えられ、取り戻せる量が減る。
   */
  public PointRollbackResult rollbackForOrder(
      String orderId, String reason, Long actorUserId, int beforeTotalFee) {
    if (pointRollbackRepository.existsByOrderId(orderId)) {
      throw new ConflictException("この受注のポイントは既に巻き戻されています");
    }

    List<PointEntry> uses = pendingUsesOf(orderId);
    Map<Long, Integer> returning = returnedAmountsByLot(uses);
    lockCreditsOfMembersIn(uses, pointEntryRepository.findCreditsByOrderId(orderId));
    // 対象を決めるのはロックを取った後。先に決めると、同じロットを共有する別受注の巻き戻しが
    // その間に確定したとき、巻き戻し済みになったロットを取り逃して返した分が復活する。
    // 戻り先のロットは利用と同じ会員のものなので、押さえる会員はこの再取得で増えない。
    List<PointEntry> targets = cancellationTargets(orderId, returning.keySet());

    long restored = 0;
    for (PointEntry use : uses) {
      pointEntryRepository.save(PointEntry.reverseUse(use, reason, actorUserId));
      restored += -use.getAmount();
    }
    // 逆転で戻った量を未消費分へ含めるため、取消の数え直しは逆転を書き終えた後に行う
    // （書き終えているので、戻る予定を足し戻す必要はもう無い）。
    pointEntryRepository.flush();
    long cancelled = 0;
    Map<Long, Integer> consumed = consumedBy(targets.stream().map(PointEntry::getId).toList());
    for (PointEntry credit : targets) {
      int available = availableOf(credit, consumed, Map.of());
      if (available <= 0) {
        continue;
      }
      pointEntryRepository.save(PointEntry.cancel(credit, available, reason, actorUserId));
      cancelled += available;
    }
    PointRollback rollback =
        PointRollback.of(orderId, reason, actorUserId, cancelled, restored, beforeTotalFee);
    pointRollbackRepository.saveAndFlush(rollback);
    // 利用の逆転は退会済み会員の残高を零から動かしうる。戻った分は同じ取引で再び消去する（ADR 0030）。
    pointEntryRepository.flush();
    uses.stream()
        .map(PointEntry::getMemberId)
        .distinct()
        .filter(memberLookupService::isWithdrawn)
        .forEach(memberId -> clearForWithdrawal(memberId, actorUserId, WITHDRAWN_RECLEAR_REASON));
    return new PointRollbackResult(cancelled, restored);
  }

  /**
   * 退会消去。会員の全ロットの未消費残を、期限の有無に依らず WITHDRAWAL_CLEAR 仕訳へ元ロット充当付きで記帳する。残量が無ければ何も書かない。
   *
   * <p>仕訳は会員ごと一つが既定だが、1 件の量は int なので、ロットを跨いだ合計が int を超えるときだけ上限で区切って複数件にする。
   *
   * <p>消費と同じ行ロックの下で数える。呼出側は会員行を先に押さえていること — 仕訳の外部キー検査が置く KEY SHARE の後から 会員行の FOR UPDATE を求めると死錠する。
   *
   * @return 消去したポイントと、最初に記帳した仕訳の ID。ロットを跨いだ合計は int を超えうる
   */
  public WithdrawalClearance clearForWithdrawal(long memberId, Long actorUserId, String reason) {
    long total = 0;
    Long firstEntryId = null;
    List<PlannedAllocation> chunk = new ArrayList<>();
    int chunkTotal = 0;
    for (PlannedAllocation allocation : lockedLedgerOf(memberId).planClearance()) {
      if (chunkTotal > Integer.MAX_VALUE - allocation.amount()) {
        Long saved = saveClearance(memberId, chunkTotal, chunk, actorUserId, reason);
        if (firstEntryId == null) firstEntryId = saved;
        chunk = new ArrayList<>();
        chunkTotal = 0;
      }
      chunk.add(allocation);
      chunkTotal += allocation.amount();
      total += allocation.amount();
    }
    if (chunkTotal > 0) {
      Long saved = saveClearance(memberId, chunkTotal, chunk, actorUserId, reason);
      if (firstEntryId == null) firstEntryId = saved;
    }
    return new WithdrawalClearance(total, Optional.ofNullable(firstEntryId));
  }

  private Long saveClearance(
      long memberId, int amount, List<PlannedAllocation> chunk, Long actorUserId, String reason) {
    return pointEntryRepository
        .save(
            PointEntry.withdrawalClear(memberId, amount, allocationsOf(chunk), actorUserId, reason))
        .getId();
  }

  /** 退会消去の結果。仕訳を作らなかったとき（残量なし）は {@code firstEntryId} が空。 */
  public record WithdrawalClearance(long points, Optional<Long> firstEntryId) {}

  @Transactional(readOnly = true)
  public Optional<PointRollbackHistory> rollbackHistory(String orderId) {
    return pointRollbackRepository
        .findByOrderId(orderId)
        .map(
            row ->
                new PointRollbackHistory(
                    row.getId().toString(),
                    row.getReason(),
                    row.getActorUserId(),
                    row.getCreatedAt(),
                    row.getCancelledPoints(),
                    row.getRestoredPoints(),
                    row.getBeforeTotalFee(),
                    row.getAfterTotalFee()));
  }

  public record PointRollbackHistory(
      String id,
      String reason,
      Long actorUserId,
      OffsetDateTime createdAt,
      long cancelledPoints,
      long restoredPoints,
      int beforeTotalFee,
      int afterTotalFee) {}

  /** 巻き戻しで動いた量。1 受注に複数の付与が積まれた合計は int を超えうるため long で持つ。 */
  public record PointRollbackResult(long cancelledPoints, long restoredPoints) {}

  /** 巻き戻しで動く見込みの量と、既に巻き戻し済みかどうか。 */
  public record PointRollbackPreview(
      boolean alreadyRolledBack, long cancellablePoints, long reversibleUsedPoints) {}

  /** その受注の利用のうち、まだ逆転されていないもの。 */
  private List<PointEntry> pendingUsesOf(String orderId) {
    List<PointEntry> uses = pointEntryRepository.findUsesByOrderId(orderId);
    if (uses.isEmpty()) {
      return List.of();
    }
    Set<Long> reversed =
        Set.copyOf(
            pointEntryRepository.findReversedUseIds(uses.stream().map(PointEntry::getId).toList()));
    return uses.stream().filter(use -> !reversed.contains(use.getId())).toList();
  }

  /**
   * 巻き戻しで取消の対象になる加算ロット。本受注の付与と、利用の逆転で量が戻る先のうち、その受注が既に
   * 巻き戻されているものである。後者を含めないと、無効にしたはずの付与が返り分だけ使える残高として復活する。
   */
  private List<PointEntry> cancellationTargets(String orderId, Collection<Long> returnedLotIds) {
    List<PointEntry> credits = pointEntryRepository.findCreditsByOrderId(orderId);
    if (returnedLotIds.isEmpty()) {
      return credits;
    }
    Set<Long> known = credits.stream().map(PointEntry::getId).collect(Collectors.toSet());
    List<PointEntry> targets = new ArrayList<>(credits);
    pointEntryRepository.findRolledBackCreditsAmong(returnedLotIds).stream()
        .filter(lot -> !known.contains(lot.getId()))
        .forEach(targets::add);
    return targets;
  }

  /** 逆転でロットごとへ戻る量。まだ書いていない逆転の分を未消費分の見積りへ足し戻すために使う。 */
  private static Map<Long, Integer> returnedAmountsByLot(List<PointEntry> uses) {
    Map<Long, Integer> byLot = new LinkedHashMap<>();
    for (PointEntry use : uses) {
      for (PointAllocation allocation : use.getAllocations()) {
        byLot.merge(allocation.getSourceEntryId(), allocation.getAmount(), Integer::sum);
      }
    }
    return byLot;
  }

  /** 1 件の加算ロットに残っている未消費分。1 件の量は int に収まる（自身の加算量が上限）。 */
  private static int availableOf(
      PointEntry credit, Map<Long, Integer> consumed, Map<Long, Integer> returning) {
    int used = consumed.getOrDefault(credit.getId(), 0) - returning.getOrDefault(credit.getId(), 0);
    return Math.max(0, credit.getAmount() - used);
  }

  /** 与えた加算ロットに残っている未消費分の合計。ロットを跨いだ合計は int を超えうる。 */
  private long cancellablePointsOf(List<PointEntry> credits, Map<Long, Integer> returning) {
    Map<Long, Integer> consumed = consumedBy(credits.stream().map(PointEntry::getId).toList());
    return credits.stream().mapToLong(credit -> availableOf(credit, consumed, returning)).sum();
  }

  /**
   * 巻き戻しが触れる会員の加算ロットを、数える前にすべて押さえる。
   *
   * <p>押さえないと、並行する利用が同じ残りを引き当てた後に取消が古い未消費分を打ち消し、ロットの引き当て合計が 加算量を超える。会員 ID
   * の昇順で取るのは、複数会員に跨る受注で待ちの向きを揃えるため。
   */
  private void lockCreditsOfMembersIn(List<PointEntry> uses, List<PointEntry> credits) {
    Stream.concat(uses.stream(), credits.stream())
        .map(PointEntry::getMemberId)
        .distinct()
        .sorted()
        .forEach(this::lockedLedgerOf);
  }

  /**
   * 消費のために加算ロットを行ロック付きで読み直した台帳。ロットより先に会員行を押さえる — 仕訳の外部キー検査は会員行へ KEY SHARE を置くため、会員行 →
   * ロットの順を守らない書き手は、会員行を先に押さえる退会・帰属の物化と死錠する。
   */
  private PointLedger lockedLedgerOf(long memberId) {
    memberLookupService.lockForBalanceConfirmation(memberId);
    return ledgerOf(pointEntryRepository.findCreditsForUpdate(memberId));
  }

  private PointLedger ledgerOf(List<PointEntry> credits) {
    return new PointLedger(lotsOf(credits), businessToday());
  }

  /** 期限の判定は業務のタイムゾーンの「本日」で行う — JVM のタイムゾーンで判じると、業務日と 1 日ずれる。 */
  private LocalDate businessToday() {
    return LocalDate.now(clock);
  }

  private List<PointLot> lotsOf(List<PointEntry> credits) {
    if (credits.isEmpty()) {
      return List.of();
    }
    Map<Long, Integer> consumed = consumedBy(credits.stream().map(PointEntry::getId).toList());
    return credits.stream()
        .map(
            credit ->
                new PointLot(
                    credit.getId(),
                    credit.getAmount(),
                    credit.getExpiresOn(),
                    consumed.getOrDefault(credit.getId(), 0)))
        .toList();
  }

  private Map<Long, Integer> consumedBy(List<Long> creditIds) {
    if (creditIds.isEmpty()) {
      return Map.of();
    }
    return pointAllocationRepository.findConsumedBySourceEntryIds(creditIds).stream()
        .collect(
            Collectors.toMap(
                PointConsumption::getSourceEntryId, row -> row.getConsumed().intValue()));
  }

  private static List<PointAllocation> allocationsOf(List<PlannedAllocation> plan) {
    return plan.stream()
        .map(planned -> PointAllocation.of(planned.sourceEntryId(), planned.amount()))
        .toList();
  }
}
