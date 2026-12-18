package com.kizuna.point.domain;

import com.kizuna.shared.exception.ConflictException;

/**
 * 消費しようとした量に対してポイント残高が足りないことを表すドメイン例外。残高は保存済みの台帳に依るので HTTP 409 で応答される。
 *
 * <p>文言に残高を載せるのは、呼出側が「いくらまでなら通るか」を再照会せずに利用者へ提示できるようにするため。
 */
public class InsufficientPointBalanceException extends ConflictException {

  public InsufficientPointBalanceException(long balance) {
    super("ポイント残高が不足しています（残高: " + balance + "）");
  }
}
