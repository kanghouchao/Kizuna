package com.kizuna.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kizuna.shared.exception.PreconditionFailedException;
import org.junit.jupiter.api.Test;

class ServiceConsentTest {
  private static final Long STORE_ID = 3L;

  @Test
  void creationAndDecisionEventCarryTheStore() {
    var consent = ServiceConsent.create(STORE_ID, "enrollment", "service");
    assertThat(consent.getStoreId()).isEqualTo(STORE_ID);
    consent.decide(ConsentDecision.ACCEPTED, 1, "revision1");
    assertThat(ServiceConsentEvent.record(consent, 9L).getStoreId()).isEqualTo(STORE_ID);
  }

  @Test
  void consentKeepsOldTermsAndDistinguishesRejectionFromRevision() {
    var consent = ServiceConsent.create(STORE_ID, "enrollment", "service");
    assertThat(consent.status(1)).isEqualTo(ConsentStatus.NOT_ACCEPTED);
    assertThat(consent.decide(ConsentDecision.ACCEPTED, 1, "revision1")).isTrue();
    assertThat(consent.status(1)).isEqualTo(ConsentStatus.ACCEPTED);
    assertThat(consent.status(2)).isEqualTo(ConsentStatus.RECONFIRMATION_REQUIRED);
    assertThat(consent.getTermsVersion()).isEqualTo(1);
    assertThat(consent.decide(ConsentDecision.REJECTED, 2, "revision2")).isTrue();
    assertThat(consent.status(3)).isEqualTo(ConsentStatus.REJECTED);
    assertThat(consent.decide(ConsentDecision.REJECTED, 2, "revision2")).isFalse();
    assertThat(consent.getRevisionNumber()).isEqualTo(2);
    assertThat(consent.decide(ConsentDecision.ACCEPTED, 3, "revision3")).isTrue();
    assertThat(consent.status(3)).isEqualTo(ConsentStatus.ACCEPTED);
  }

  @Test
  void anUnsavedConsentMatchesVersionZeroAndAStaleVersionIsPreconditionFailed() {
    var consent = ServiceConsent.create(STORE_ID, "enrollment", "service");
    assertThatCode(() -> consent.requireVersion(0)).doesNotThrowAnyException();
    consent.decide(ConsentDecision.ACCEPTED, 1, "revision1");
    assertThatThrownBy(() -> consent.requireVersion(0))
        .isInstanceOf(PreconditionFailedException.class)
        .hasMessage("意思が変更されています。最新の内容を再取得して確認してください");
    assertThatCode(() -> consent.requireVersion(1)).doesNotThrowAnyException();
  }
}
