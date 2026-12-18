package com.kizuna.cast.domain;

import com.kizuna.shared.exception.ConflictException;

/** 招待の不正な状態遷移・紐づけを表すドメイン例外。保存済みの招待・在籍の状態に依る拒否なので HTTP 409 で応答される。 */
public class CastInvitationStateException extends ConflictException {

  public CastInvitationStateException(String message) {
    super(message);
  }
}
