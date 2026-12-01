package com.kizuna.shared.exception;

/** 必要な行やキーを他の取引が押さえており、待ちを打ち切ったことを表す例外。HTTP 423 と Retry-After で応答される。 */
public class ResourceLockedException extends RuntimeException {
  public ResourceLockedException(String message) {
    super(message);
  }
}
