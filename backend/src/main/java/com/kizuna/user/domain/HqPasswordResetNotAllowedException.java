package com.kizuna.user.domain;

import com.kizuna.shared.exception.ConflictException;

/**
 * 管理者（ROLE_MANAGE 保持者）へパスワード再設定を試みたことを表すドメイン例外。対象の保持するロールに依る拒否なので HTTP 409 で応答される。 管理者の口座は代理では奪えない
 * — 本人の再設定だけが経路である。
 */
public class HqPasswordResetNotAllowedException extends ConflictException {

  public HqPasswordResetNotAllowedException(String message) {
    super(message);
  }
}
