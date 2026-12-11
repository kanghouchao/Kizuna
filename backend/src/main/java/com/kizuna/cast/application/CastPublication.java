package com.kizuna.cast.application;

import com.kizuna.cast.domain.CastPublicationStatus;

/** 公開状態の切り替えの結果。 */
public record CastPublication(CastPublicationStatus publicationStatus, long version) {}
