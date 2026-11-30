package com.kizuna.shared.exception;

/** {@code If-Match} が要る要求に付いていないことを表す。応答への写像は CommonExceptionHandler が担う。 */
public class PreconditionRequiredException extends RuntimeException {
  public PreconditionRequiredException(String message) {
    super(message);
  }
}
