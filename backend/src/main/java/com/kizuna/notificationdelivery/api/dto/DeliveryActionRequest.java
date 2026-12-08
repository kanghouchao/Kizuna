package com.kizuna.notificationdelivery.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record DeliveryActionRequest(@NotBlank @Size(max = 500) String reason) {}
