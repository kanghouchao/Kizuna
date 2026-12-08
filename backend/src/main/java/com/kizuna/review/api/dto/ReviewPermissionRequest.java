package com.kizuna.review.api.dto;

import com.kizuna.review.domain.ReviewCommand;
import com.kizuna.review.domain.ReviewValues.Basis;
import java.time.OffsetDateTime;

public record ReviewPermissionRequest(
    Basis basisType, OffsetDateTime grantedAt, String evidenceNote, String dedupeKey) {
  public ReviewCommand.Grant grant(String id, long version) {
    return new ReviewCommand.Grant(id, version, basisType, grantedAt, evidenceNote, dedupeKey);
  }
}
