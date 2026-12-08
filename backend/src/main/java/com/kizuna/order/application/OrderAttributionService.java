package com.kizuna.order.application;

import com.kizuna.order.domain.Order;
import com.kizuna.order.domain.OrderAttribution;
import com.kizuna.order.domain.OrderAttributionRepository;
import com.kizuna.order.domain.OrderAttributionStatus;
import com.kizuna.order.domain.OrderReceiptToken;
import com.kizuna.order.domain.OrderReceiptTokenRepository;
import com.kizuna.order.domain.OrderRepository;
import com.kizuna.order.infrastructure.ReceiptTokenGenerator;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.persistence.Timestamps;
import com.kizuna.user.application.BusinessAudit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 誤帰属の訂正（店舗コンソール）。帰属記録の無効化と、その受注に対する伝票トークンの再発行を受け持つ。
 *
 * <p>台帳へは<b>一切触らない</b>。無効化はポイントへ自動波及せず、台帳側の訂正は別段の人手操作が受け持つ（ADR 0009 / 0012）。 依存に {@code
 * PointLedgerService} を持たないことがその宣言であり、{@link OrderAttributionCorrectionService} を別のサービスに
 * 分けている理由でもある。
 *
 * <p>帰属記録も伝票トークンも グループ帰属で店舗列を持たないため、店舗の境界を決めるのは受注だけである。 どの操作も先に店舗の条件で受注を引き、引けなければそこで終える。
 *
 * <p>完了（{@link OrderService#complete}）が受け持つのは帰属の<b>成立</b>で、こちらは成立済みの記録の訂正にあたる。
 * 台帳への記帳を伴うかどうかで責務が分かれる。
 */
@Service
@RequiredArgsConstructor
public class OrderAttributionService {

  private final OrderRepository orderRepository;
  private final OrderAttributionRepository orderAttributionRepository;
  private final OrderReceiptTokenRepository orderReceiptTokenRepository;
  private final ReceiptTokenGenerator receiptTokenGenerator;
  private final BusinessAudit businessAudit;

  /** 受注 1 件の帰属の現況。無効化・再発行のどちらを提示するかを店舗側の画面が判じるための読み口。 */
  @Transactional(readOnly = true)
  public OrderAttributionState currentAttribution(Long storeId, String orderId) {
    requireScopedOrder(storeId, orderId);
    return toState(latestAttribution(storeId, orderId).orElse(null));
  }

  /**
   * 帰属記録を理由付きで無効化する（誤帰属の訂正）。
   *
   * <p>対象は現に有効な帰属記録 1 件。無効化された受注は「会員へ帰属しない状態」へ戻り、伝票トークンの再発行による 事後帰属の対象に復帰する。
   *
   * <p>誤って付与されたポイントはここでは動かない。無効化で台帳を機械的に巻き戻すと、誤りの上に誤りを重ねる危険が 誤りを残す危険を上回る（ADR 0009）。
   *
   * <p>対象は受注から導かず、要求が名指した記録が直近の記録で、その版が {@code If-Match} と一致することを確かめる。画面を開いたまま別の操作者が訂正を一巡 （無効化 →
   * 再発行 → 正しい本人の申領）させると、受注から導く実装では古い理由が<b>新しく成立した正しい帰属</b>へ当たり、
   * 取り戻したばかりの来店を消したうえに誤った監査記録を残す。ずれていれば書かずに 412 で差し戻す。
   */
  @Transactional
  public OrderAttributionState invalidate(
      Long storeId, String orderId, Long attributionId, long version, String reason, long actorId) {
    // 受注を押さえてから帰属記録を読む。重なった二つ目は待った後に版の進んだ記録を読み、照合で 412 になる。
    // 押さえずに読むと、照合を通った後に帰属記録の楽観ロックで負ける。
    lockScopedOrder(storeId, orderId);
    OrderAttribution attribution =
        latestAttribution(storeId, orderId)
            .filter(row -> row.getId().equals(attributionId))
            .orElseThrow(OrderAttribution::changedByAnotherOperation);
    attribution.requireVersion(version);
    if (attribution.getStatus() != OrderAttributionStatus.ACTIVE) {
      throw new ServiceException("この受注は会員へ帰属していません");
    }

    String beforeVersion = String.valueOf(attribution.getVersion());
    attribution.invalidate(reason, actorId, Timestamps.now());
    // 実 version を記録するため flush する。理由は自由文なので共通監査へは写さない。
    OrderAttribution saved = orderAttributionRepository.saveAndFlush(attribution);
    businessAudit.record(
        actorId,
        storeId,
        "ORDER_ATTRIBUTION_INVALIDATED",
        "ORDER_ATTRIBUTION",
        saved.getId().toString(),
        null,
        null,
        Map.of(
            "exists",
            "true",
            "status",
            OrderAttributionStatus.ACTIVE.name(),
            "version",
            beforeVersion),
        Map.of(
            "exists",
            "true",
            "status",
            saved.getStatus().name(),
            "version",
            String.valueOf(saved.getVersion()),
            "redacted_fields_changed",
            "invalidated_reason"));
    return toState(saved);
  }

  /**
   * 無効化された受注へ伝票トークンを再発行し、生値を返す。正しい本人はこの QR の所持証明で来店を取り戻せる。
   *
   * <p>申領期限は<b>再発行から</b> 90 日で数え直す（ADR 0009 の意図的な例外）。誤帰属の期間が本人の申領窓を食い潰したまま
   * 原期限を残すと、訂正が形骸化するため。期限の起点は {@link OrderReceiptToken#issueFor} が受け取る発行時刻そのものになる。
   *
   * <p>付与予定額は<b>完了時点で確定した額</b>を引き継ぐ。ここで会計金額から計算し直すと、同じ会計が訂正の早い遅い（＝その間の
   * 付与設定の変更）で別のポイントになる。引き継ぎ元は、この受注に伝票トークンの履歴があればその直近の予定額（完了時に非会員として
   * 発行された額）、無ければ完了時に実際に付与された額（会員へ帰属した完了ではトークンが発行されないため、確定額はこちらにしか無い）。
   *
   * <p>先行する未申領のトークンは<b>すべて失効させてから</b>発行する。生きたトークンが 2 本並ぶと、後から申領した側は帰属記録の
   * 部分一意違反で落ち、申領の応答が同形でなくなる（{@code MemberReceiptClaimService} の収束は同一トークンの並行申領しか担わない）。 発行を撥ねるのではなく前の
   * 1 本を殺す形にしているのは、発行の応答を取り逃した店舗（生値は二度と手に入らない）が 訂正をやり直せる必要があるためで、渡した QR を回収する手段も店舗にはこれしか無い。
   *
   * <p>期限切れの行も {@code ISSUED} のまま残るので、失効の対象は「申領できる行」ではなく<b>未申領の行すべて</b>にする — 索引が強制できるのは「ISSUED は高々
   * 1 本」であり、期限を条件に含む不変量は静的な索引では表現できない。
   *
   * <p>有効な帰属記録がある間はトークンが生きていることは無いので、無効化の側にトークンを止める処理は要らない。
   */
  @Transactional
  public String reissueReceiptToken(Long storeId, String orderId, long actorId) {
    // 受注を押さえて並行する再発行と直列化する。トークンが 1 本も無い受注（完了時に会員へ帰属した受注）は
    // 押さえる行が下に無いため、ここだけが直列化点になる。
    Order order = lockScopedOrder(storeId, orderId);
    order.requireReceiptReissuable();
    // トークン行を先に押さえてから帰属記録を読む。順序を入れ替えると、在途の申領が commit する前に読んだ
    // 「帰属していない」という観測のまま発行してしまい、有効な帰属と申領できる伝票が並ぶ。
    List<OrderReceiptToken> tokens = orderReceiptTokenRepository.findByOrderIdForUpdate(orderId);
    List<OrderAttribution> attributions =
        orderAttributionRepository.findByStoreIdAndOrderIdOrderByIdDesc(storeId, orderId);
    if (attributions.isEmpty()) {
      throw new ServiceException("この受注は会員へ帰属したことがありません。伝票の再発行は無効化された帰属の訂正にだけ使えます");
    }
    if (attributions.stream().anyMatch(row -> row.getStatus() == OrderAttributionStatus.ACTIVE)) {
      throw new ServiceException("この受注は会員へ帰属しています。先に帰属を無効化してください");
    }

    // 失効を先に flush する。Hibernate は INSERT を UPDATE より先に流すため、まとめて save すると
    // 新しい行が「まだ倒れていない旧行」と部分一意索引の上で衝突する。
    List<OrderReceiptToken> revocable =
        tokens.stream().filter(OrderReceiptToken::isRevocable).toList();
    revocable.forEach(
        token -> {
          token.revoke();
          orderReceiptTokenRepository.saveAndFlush(token);
        });

    int plannedPoints =
        tokens.isEmpty() ? order.getAutoGrantPoints() : tokens.get(0).getPlannedPoints();
    ReceiptTokenGenerator.GeneratedToken generated = receiptTokenGenerator.generate();
    OrderReceiptToken issued =
        OrderReceiptToken.issueFor(orderId, generated.digest(), plannedPoints, Timestamps.now());
    orderReceiptTokenRepository.save(issued);
    // トークンの生値と digest は写さず、旧トークンの失効は件数で示す。
    businessAudit.record(
        actorId,
        storeId,
        "ORDER_RECEIPT_TOKEN_REISSUED",
        "ORDER",
        orderId,
        "ORDER_RECEIPT_TOKEN",
        String.valueOf(issued.getId()),
        Map.of("active_tokens", Integer.toString(revocable.size())),
        Map.of(
            "active_tokens",
            "1",
            "revoked_tokens",
            Integer.toString(revocable.size()),
            "token_status",
            issued.getStatus().name(),
            "planned_points",
            Integer.toString(plannedPoints)));
    return generated.raw();
  }

  /**
   * 指定店舗の受注。伝票トークンは受注 ID でしか辿れず店舗条件を持たないため、店舗の所有と 404 の判定はここで決まる。
   *
   * <p>引けない受注は他店舗のものか存在しないかを区別せず 404 にする（区別すると受注 ID の存在が漏れる）。
   */
  private Order requireScopedOrder(Long storeId, String orderId) {
    return orderRepository
        .findByIdAndStoreId(orderId, storeId)
        .orElseThrow(() -> new NotFoundException("注文が見つかりません: " + orderId));
  }

  /** {@link #requireScopedOrder} と同じ判定で、受注に紐づく行を書き換える間だけ受注を押さえて引く。 */
  private Order lockScopedOrder(Long storeId, String orderId) {
    return orderRepository
        .findByIdAndStoreIdForUpdate(orderId, storeId)
        .orElseThrow(() -> new NotFoundException("注文が見つかりません: " + orderId));
  }

  /** 直近の帰属記録。無効化で行を消さないため複数行を持ちうるが、有効な行は部分一意索引により高々 1 件で、あればそれが直近になる。 */
  private Optional<OrderAttribution> latestAttribution(Long storeId, String orderId) {
    return orderAttributionRepository
        .findByStoreIdAndOrderIdOrderByIdDesc(storeId, orderId, Limit.of(1))
        .stream()
        .findFirst();
  }

  /**
   * 会員側の情報は会員コードだけを写す。表示名・メールはグループ共通プロフィールで、店舗へは渡らない。
   *
   * <p>残っている訂正の項目はここでは埋めない。台帳を読まなければ決まらず、このサービスが台帳へ依存しないことが 「無効化はポイント台帳へ自動波及しない」（ADR
   * 0009）の構造的な証跡である。呼出側（controller）が訂正のサービスから受け取って添える。
   */
  private static OrderAttributionState toState(OrderAttribution attribution) {
    if (attribution == null) {
      return OrderAttributionState.none();
    }
    return new OrderAttributionState(
        attribution.getId(),
        attribution.getStatus() == OrderAttributionStatus.ACTIVE,
        attribution.getMemberCode(),
        attribution.getSource().name(),
        attribution.getAttributedAt(),
        attribution.getInvalidatedReason(),
        attribution.getInvalidatedAt(),
        attribution.getVersion());
  }
}
