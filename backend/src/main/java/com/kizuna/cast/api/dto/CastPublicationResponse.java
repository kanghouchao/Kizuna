package com.kizuna.cast.api.dto;

import com.kizuna.cast.application.CastPublication;
import com.kizuna.cast.domain.CastPublicationStatus;

public record CastPublicationResponse(CastPublicationStatus publicationStatus, long version) {

  public static CastPublicationResponse of(CastPublication publication) {
    return new CastPublicationResponse(publication.publicationStatus(), publication.version());
  }
}
