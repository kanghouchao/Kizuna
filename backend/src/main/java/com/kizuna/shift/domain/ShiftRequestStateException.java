package com.kizuna.shift.domain;

import com.kizuna.shared.exception.ConflictException;

/** 出勤希望の不正な状態遷移を表すドメイン例外。保存済みの状態に依る拒否なので HTTP 409 で応答される。 */
public class ShiftRequestStateException extends ConflictException {

  public ShiftRequestStateException(String message) {
    super(message);
  }
}
