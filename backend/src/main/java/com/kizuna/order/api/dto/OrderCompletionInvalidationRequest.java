package com.kizuna.order.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record OrderCompletionInvalidationRequest(@NotBlank @Size(max = 500) String reason) {
  public OrderCompletionInvalidationRequest {
    reason = reason == null ? null : reason.trim();
  }
}
