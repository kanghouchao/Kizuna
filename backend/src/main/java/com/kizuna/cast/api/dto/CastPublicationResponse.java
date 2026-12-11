package com.kizuna.cast.api.dto;

import com.kizuna.cast.application.CastPublication;
import com.kizuna.cast.domain.CastPublicationStatus;

/** version は在籍の版。公開状態はプロフィールにあるが、画面は在籍の版で一つの対象として書き込む。 */
public record CastPublicationResponse(CastPublicationStatus publicationStatus, long version) {

  public static CastPublicationResponse of(CastPublication publication) {
    return new CastPublicationResponse(publication.publicationStatus(), publication.version());
  }
}
