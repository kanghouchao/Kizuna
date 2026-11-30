package com.kizuna.shared.exception;

/** 要求の URL が指す資源が、{@code If-Match} の版を読んだ後に変わっていることを表す。応答への写像は CommonExceptionHandler が担う。 */
public class PreconditionFailedException extends RuntimeException {
  public PreconditionFailedException(String message) {
    super(message);
  }
}
