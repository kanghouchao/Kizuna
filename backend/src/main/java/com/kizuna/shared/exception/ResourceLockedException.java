package com.kizuna.shared.exception;

/**
 * 必要な行やキーを他の取引が押さえていて待ちを打ち切ったか、待たずに取れなかったこと、またはロックの順序を保ったまま次の行を取れないことを表す例外。HTTP 423 と Retry-After
 * で応答される。
 */
public class ResourceLockedException extends RuntimeException {
  public ResourceLockedException(String message) {
    super(message);
  }
}
