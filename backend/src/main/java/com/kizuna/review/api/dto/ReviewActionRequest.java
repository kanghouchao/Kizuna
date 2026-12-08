package com.kizuna.review.api.dto;

import com.kizuna.review.domain.ReviewCommand;

public record ReviewActionRequest(String reason, String dedupeKey) {
  public ReviewCommand.Withdraw withdrawal(String id, long version) {
    return new ReviewCommand.Withdraw(id, version, reason, dedupeKey);
  }
}
