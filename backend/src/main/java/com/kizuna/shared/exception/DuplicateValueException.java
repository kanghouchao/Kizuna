package com.kizuna.shared.exception;

import java.util.Map;

/**
 * 要求の項目の値が保存済みの値と重複する。逐次の検査でも一意制約の負けでもこれを返し、409 の {@code details} に項目を載せる。
 *
 * <p>field は要求の項目のワイヤ名（snake_case）。
 */
public class DuplicateValueException extends ConflictException {
  public DuplicateValueException(String field, String message) {
    super(message, Map.of(field, message));
  }
}
