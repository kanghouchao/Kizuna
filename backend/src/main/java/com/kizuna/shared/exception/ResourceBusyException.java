package com.kizuna.shared.exception;

/** 処理枠が埋まっていて受け付けられないことを表す例外。HTTP 503 と Retry-After で応答される。 */
public class ResourceBusyException extends ServiceUnavailableException {
  public ResourceBusyException(String message) {
    super(message);
  }
}
