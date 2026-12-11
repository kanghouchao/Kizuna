package com.kizuna.service.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kizuna.cast.domain.CastEnrollmentRepository;
import com.kizuna.service.domain.ChargeType;
import com.kizuna.service.domain.ConsentDecision;
import com.kizuna.service.domain.ConsentStatus;
import com.kizuna.service.domain.ServiceConsent;
import com.kizuna.service.domain.ServiceConsentEventRepository;
import com.kizuna.service.domain.ServiceConsentRepository;
import com.kizuna.service.domain.ServiceItem;
import com.kizuna.service.domain.ServiceItemRepository;
import com.kizuna.service.domain.ServiceKind;
import com.kizuna.service.domain.ServiceRevision;
import com.kizuna.service.domain.ServiceRevisionRepository;
import com.kizuna.service.domain.ServiceTerms;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.user.application.BusinessAudit;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 本人の意思決定は、意思の版（412）を種別（400）と条件版（409）より先に照合する。 */
class OwnServiceConditionServiceTest {
  private static final Long STORE_ID = 7L;
  private static final long CAST_ID = 12L;

  private final ServiceItemRepository items = mock(ServiceItemRepository.class);
  private final ServiceRevisionRepository revisions = mock(ServiceRevisionRepository.class);
  private final ServiceConsentRepository consents = mock(ServiceConsentRepository.class);
  private final ServiceConsentEventRepository events = mock(ServiceConsentEventRepository.class);
  private final CastEnrollmentRepository enrollments = mock(CastEnrollmentRepository.class);
  private final OwnServiceConditionService own =
      new OwnServiceConditionService(
          items,
          revisions,
          consents,
          events,
          enrollments,
          mock(StoreRepository.class),
          mock(SpecialServiceRejectionHandler.class),
          mock(BusinessAudit.class));

  @BeforeEach
  void setup() {
    when(enrollments.findIdsByUserIdAndStoreId(CAST_ID, STORE_ID))
        .thenReturn(List.of("enrollment"));
    when(consents.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
    when(events.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
  }

  @Test
  void aFirstDecisionMatchesVersionZero() {
    special();
    when(consents.findByStoreIdAndEnrollmentIdAndServiceId(STORE_ID, "enrollment", "s1"))
        .thenReturn(Optional.empty());

    var result =
        own.decide(
            STORE_ID, CAST_ID, "s1", 0L, new OwnConsentCommand(1L, ConsentDecision.ACCEPTED));

    assertThat(result.consentStatus()).isEqualTo(ConsentStatus.ACCEPTED);
    assertThat(result.consentVersion()).isEqualTo(1L);
  }

  @Test
  void aStaleConsentVersionIsJudgedBeforeTheTermsVersion() {
    special();
    accepted();

    assertThatThrownBy(
            () ->
                own.decide(
                    STORE_ID,
                    CAST_ID,
                    "s1",
                    0L,
                    new OwnConsentCommand(9L, ConsentDecision.REJECTED)))
        .isInstanceOf(PreconditionFailedException.class);
    verify(consents, never()).saveAndFlush(any());
  }

  @Test
  void aStaleConsentVersionIsJudgedBeforeTheServiceKind() {
    var course =
        ServiceItem.create(
            STORE_ID, new ServiceTerms(ServiceKind.COURSE, "基本", 60, null, 12000, 7000));
    course.setId("s1");
    when(items.findByIdAndStoreIdForUpdate("s1", STORE_ID)).thenReturn(Optional.of(course));
    when(consents.findByStoreIdAndEnrollmentIdAndServiceId(STORE_ID, "enrollment", "s1"))
        .thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                own.decide(
                    STORE_ID,
                    CAST_ID,
                    "s1",
                    1L,
                    new OwnConsentCommand(1L, ConsentDecision.ACCEPTED)))
        .isInstanceOf(PreconditionFailedException.class);
  }

  @Test
  void aCurrentConsentVersionWithStaleTermsIsAConflict() {
    special();
    accepted();

    assertThatThrownBy(
            () ->
                own.decide(
                    STORE_ID,
                    CAST_ID,
                    "s1",
                    1L,
                    new OwnConsentCommand(9L, ConsentDecision.REJECTED)))
        .isInstanceOf(ConflictException.class)
        .hasMessage("条件が変更されています。最新の内容を再取得して確認してください");
    verify(consents, never()).saveAndFlush(any());
  }

  private void special() {
    var item =
        ServiceItem.create(
            STORE_ID,
            new ServiceTerms(ServiceKind.SPECIAL_SERVICE, "特殊", null, ChargeType.PAID, 2000, 1000));
    item.setId("s1");
    var revision = ServiceRevision.record(item, null, 9L);
    revision.setId("revision1");
    when(items.findByIdAndStoreIdForUpdate("s1", STORE_ID)).thenReturn(Optional.of(item));
    when(revisions.findByStoreIdAndServiceIdAndRevisionNumber(STORE_ID, "s1", 1L))
        .thenReturn(Optional.of(revision));
  }

  private void accepted() {
    var consent = ServiceConsent.create(STORE_ID, "enrollment", "s1");
    consent.decide(ConsentDecision.ACCEPTED, 1, "revision1");
    when(consents.findByStoreIdAndEnrollmentIdAndServiceId(STORE_ID, "enrollment", "s1"))
        .thenReturn(Optional.of(consent));
  }
}
