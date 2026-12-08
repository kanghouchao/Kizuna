package com.kizuna.article.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ArticleRequest(
    @NotBlank(message = "表題は必須です") @Size(max = 100, message = "表題は 100 文字以内で入力してください") String title,
    @NotBlank(message = "本文は必須です") @Size(max = 10000, message = "本文は 10000 文字以内で入力してください")
        String body,
    @Size(max = 500, message = "表紙画像の URL は 500 文字以内で指定してください") String coverImageUrl) {}
