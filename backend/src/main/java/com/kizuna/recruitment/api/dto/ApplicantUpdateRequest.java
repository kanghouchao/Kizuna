package com.kizuna.recruitment.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

public record ApplicantUpdateRequest(
    @NotNull(message = "必須項目を指定してください") @Valid ApplicantIntakeRequest intake) {}
