package com.kizuna.service.api.dto;

import com.kizuna.service.application.OwnConsentCommand;
import com.kizuna.service.domain.ConsentDecision;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record OwnConsentRequest(
    @NotNull(message = "条件版を指定してください") @Positive(message = "条件版は 1 以上で指定してください") Long termsVersion,
    @NotNull(message = "受諾または拒否を指定してください") ConsentDecision decision) {
  public OwnConsentCommand command() {
    return new OwnConsentCommand(termsVersion, decision);
  }
}
