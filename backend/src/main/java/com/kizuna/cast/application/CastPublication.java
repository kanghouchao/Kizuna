package com.kizuna.cast.application;

import com.kizuna.cast.domain.CastPublicationStatus;

/** 公開状態の切り替えの結果。version は在籍の版で、画面が次の書き込みに送る。 */
public record CastPublication(CastPublicationStatus publicationStatus, long version) {}
