package com.kizuna.order.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record OrderStartRequest(@NotBlank @Size(max = 500) String reason) {}
