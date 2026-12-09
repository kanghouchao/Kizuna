package com.kizuna.customer.api.dto;

import jakarta.validation.constraints.NotBlank;

public record CustomerMemberLinkReleaseRequest(
    @NotBlank(message = "操作理由は必須です") String operationReason) {}
