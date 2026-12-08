package com.kizuna.order.application;

import com.kizuna.shared.exception.ConflictException;
import java.util.Map;

/** 試算の後に条件が変わった確定。画面は再試算へ戻る。欄を名指せるのは利用ポイントだけで、他は {@code details} を持たない。 */
public class OrderConfirmationConflict extends ConflictException {

  public OrderConfirmationConflict() {
    super("受注または採用条件が変更されています。再試算して変更内容を確認してください");
  }

  private OrderConfirmationConflict(String message, Map<String, String> details) {
    super(message, details);
  }

  /** 欄に出るのは details の文言だけなので、台帳が返した理由（残高不足・単位違反）をそのまま欄へ載せる。 */
  public static OrderConfirmationConflict usePoints(String reason) {
    return new OrderConfirmationConflict(reason, Map.of("use_points", reason));
  }
}
