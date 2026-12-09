package com.kizuna.customer.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kizuna.audit.domain.AuditEvent;
import com.kizuna.audit.domain.AuditEventRepository;
import com.kizuna.audit.recording.AuditWriter;
import com.kizuna.customer.application.CustomerCommands.ContactValue;
import com.kizuna.customer.application.CustomerCommands.PermissionChange;
import com.kizuna.customer.domain.ContactPermissionStatus;
import com.kizuna.customer.domain.ContactPurpose;
import com.kizuna.customer.domain.ContactType;
import com.kizuna.customer.domain.Customer;
import com.kizuna.customer.domain.CustomerContact;
import com.kizuna.customer.domain.CustomerContactHistory;
import com.kizuna.customer.domain.CustomerContactHistoryRepository;
import com.kizuna.customer.domain.CustomerContactRepository;
import com.kizuna.customer.domain.CustomerRepository;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.domain.User;
import com.kizuna.user.domain.UserRepository;
import com.kizuna.user.domain.UserType;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class CustomerContactAuditTest {
  private static final Long STORE_ID = 7L;
  private static final long ACTOR_ID = 9L;
  private final CustomerRepository customers = mock(CustomerRepository.class);
  private final CustomerContactRepository contacts = mock(CustomerContactRepository.class);
  private final CustomerContactHistoryRepository histories =
      mock(CustomerContactHistoryRepository.class);
  private final UserRepository users = mock(UserRepository.class);
  private final AuditEventRepository events = mock(AuditEventRepository.class);
  private final List<CustomerContact> rows = new ArrayList<>();
  private final List<CustomerContactHistory> history = new ArrayList<>();
  private final List<AuditEvent> audit = new ArrayList<>();
  private CustomerContactService service;

  @BeforeEach
  void prepare() {
    var actor =
        User.builder()
            .email("operator@example.test")
            .password(UUID.randomUUID().toString())
            .displayName("連絡先担当")
            .enabled(true)
            .userType(UserType.STAFF)
            .roleIds(Set.of(1L))
            .build();
    actor.setId(ACTOR_ID);
    when(users.findById(ACTOR_ID)).thenReturn(Optional.of(actor));
    var customer = Customer.builder().name("顧客").build();
    customer.setId("customer");
    when(customers.findByIdAndStoreIdForUpdate(anyString(), eq(STORE_ID)))
        .thenReturn(Optional.of(customer));
    when(contacts.saveAndFlush(any(CustomerContact.class)))
        .thenAnswer(
            call -> {
              CustomerContact contact = call.getArgument(0);
              contact.setId("contact-" + rows.size());
              ReflectionTestUtils.setField(contact, "version", 0L);
              rows.add(contact);
              return contact;
            });
    when(contacts.findByIdAndStoreIdAndCustomerIdAndDeletedFalse(
            anyString(), eq(STORE_ID), anyString()))
        .thenAnswer(
            call ->
                rows.stream()
                    .filter(
                        c ->
                            c.getId().equals(call.getArgument(0))
                                && c.getCustomerId().equals(call.getArgument(2))
                                && !c.isDeleted())
                    .findFirst());
    when(contacts.findByStoreIdAndCustomerIdAndTypeAndValueAndDeletedFalse(
            eq(STORE_ID), anyString(), any(), anyString()))
        .thenAnswer(
            call ->
                rows.stream()
                    .filter(
                        c ->
                            c.getCustomerId().equals(call.getArgument(1))
                                && c.getType() == call.getArgument(2)
                                && c.getValue().equals(call.getArgument(3))
                                && !c.isDeleted())
                    .toList());
    when(contacts.findPreferred(eq(STORE_ID), anyString(), any()))
        .thenAnswer(
            call ->
                rows.stream()
                    .filter(
                        c ->
                            c.getCustomerId().equals(call.getArgument(1))
                                && c.getType() == call.getArgument(2)
                                && c.isPreferred()
                                && !c.isDeleted())
                    .findFirst());
    when(histories.save(any(CustomerContactHistory.class)))
        .thenAnswer(
            call -> {
              CustomerContactHistory row = call.getArgument(0);
              row.setId("history-" + history.size());
              history.add(row);
              return row;
            });
    when(events.saveAndFlush(any(AuditEvent.class)))
        .thenAnswer(
            call -> {
              AuditEvent event = call.getArgument(0);
              audit.add(event);
              return event;
            });
    var sink = new BusinessAudit(users, new AuditWriter(events, Clock.systemUTC()));
    service = new CustomerContactService(customers, contacts, histories, sink);
  }

  @Test
  void createdContactIsTraceableWithoutCopyingItsPrivateValue() {
    var created =
        service.create(
            STORE_ID,
            "customer",
            new ContactValue(ContactType.EMAIL, "private@EXAMPLE.TEST"),
            ACTOR_ID);
    assertThat(audit).hasSize(1);
    var event = audit.getFirst();
    assertThat(event.getAction()).isEqualTo("CUSTOMER_CONTACT_CREATED");
    assertThat(event.getTargetType()).isEqualTo("CUSTOMER_CONTACT");
    assertThat(event.getTargetId()).isEqualTo(created.contact().getId());
    assertThat(event.getSourceType()).isEqualTo("CUSTOMER_CONTACT_HISTORY");
    assertThat(event.getSourceId()).isEqualTo(history.getFirst().getId());
    assertThat(event.getActorId()).isEqualTo(ACTOR_ID);
    assertThat(event.getOriginatingStoreId()).isEqualTo(STORE_ID);
    assertThat(history.getFirst().getStoreId()).isEqualTo(STORE_ID);
    assertThat(event.getBeforeValues()).isEmpty();
    assertThat(event.getAfterValues())
        .containsEntry("type", "EMAIL")
        .containsEntry("business_status", "UNKNOWN");
    assertThat(event.getAfterValues().toString()).doesNotContain("private", "EXAMPLE");
  }

  @Test
  void switchingPreferenceRecordsBothSidesOnceAndIgnoresRepeatingTheChoice() {
    var first =
        service.create(
            STORE_ID, "customer", new ContactValue(ContactType.LINE, "private-first"), ACTOR_ID);
    var second =
        service.create(
            STORE_ID, "customer", new ContactValue(ContactType.LINE, "private-second"), ACTOR_ID);
    service.prefer(STORE_ID, "customer", first.contact().getId(), 0L, ACTOR_ID);
    audit.clear();
    service.prefer(STORE_ID, "customer", second.contact().getId(), 0L, ACTOR_ID);
    assertThat(audit).hasSize(2);
    assertThat(audit)
        .allSatisfy(
            event ->
                assertThat(event.getAction()).isEqualTo("CUSTOMER_CONTACT_PREFERENCE_CHANGED"));
    assertThat(audit.getFirst().getTargetId()).isEqualTo(first.contact().getId());
    assertThat(audit.getFirst().getBeforeValues()).containsEntry("preferred", "true");
    assertThat(audit.getFirst().getAfterValues()).containsEntry("preferred", "false");
    assertThat(audit.getLast().getTargetId()).isEqualTo(second.contact().getId());
    assertThat(audit.getLast().getBeforeValues()).containsEntry("preferred", "false");
    assertThat(audit.getLast().getAfterValues()).containsEntry("preferred", "true");
    assertThat(audit.getFirst().getAfterValues().get("operation_id"))
        .isEqualTo(audit.getLast().getAfterValues().get("operation_id"));
    service.prefer(STORE_ID, "customer", second.contact().getId(), 0L, ACTOR_ID);
    assertThat(audit).hasSize(2);
    service.unprefer(STORE_ID, "customer", second.contact().getId(), 0L, ACTOR_ID);
    service.unprefer(STORE_ID, "customer", second.contact().getId(), 0L, ACTOR_ID);
    assertThat(audit).hasSize(3);
    assertThat(audit.getLast().getTargetId()).isEqualTo(second.contact().getId());
    assertThat(audit.getLast().getAfterValues()).containsEntry("preferred", "false");
  }

  @Test
  void permissionEvidenceIsRecordedEvenWhenTheStatusIsUnchangedWithoutCopyingEvidence() {
    var contact =
        service.create(
            STORE_ID, "customer", new ContactValue(ContactType.LINE, "private-contact"), ACTOR_ID);
    audit.clear();
    var input =
        new PermissionChange(ContactPermissionStatus.ALLOWED, "private-source", "private-reason");
    service.changePermission(
        STORE_ID,
        "customer",
        contact.contact().getId(),
        0L,
        ContactPurpose.BUSINESS,
        input,
        ACTOR_ID);
    service.changePermission(
        STORE_ID,
        "customer",
        contact.contact().getId(),
        0L,
        ContactPurpose.BUSINESS,
        input,
        ACTOR_ID);
    assertThat(audit).hasSize(2);
    assertThat(audit)
        .allSatisfy(
            event -> {
              assertThat(event.getAction()).isEqualTo("CUSTOMER_CONTACT_PERMISSION_RECORDED");
              assertThat(event.getAfterValues()).containsEntry("purpose", "BUSINESS");
              assertThat(event.getAfterValues().toString()).doesNotContain("private");
            });
    assertThat(audit.getFirst().getBeforeValues()).containsEntry("business_status", "UNKNOWN");
    assertThat(audit.getFirst().getAfterValues()).containsEntry("business_status", "ALLOWED");
    assertThat(audit.getLast().getBeforeValues()).containsEntry("business_status", "ALLOWED");
    assertThat(audit.getLast().getSourceId()).isNotEqualTo(audit.getFirst().getSourceId());
  }

  @Test
  void deletingADenialAuditsTheRemainingContactsInheritedRestriction() {
    var source =
        service.create(
            STORE_ID,
            "customer",
            new ContactValue(ContactType.LINE, "private-duplicate"),
            ACTOR_ID);
    var target =
        service.create(
            STORE_ID,
            "customer",
            new ContactValue(ContactType.LINE, "private-duplicate"),
            ACTOR_ID);
    service.changePermission(
        STORE_ID,
        "customer",
        source.contact().getId(),
        0L,
        ContactPurpose.BUSINESS,
        new PermissionChange(ContactPermissionStatus.DENIED, "private-source", "private-reason"),
        ACTOR_ID);
    audit.clear();
    service.delete(STORE_ID, "customer", source.contact().getId(), 0L, ACTOR_ID);
    assertThat(audit).hasSize(2);
    var inherited =
        audit.stream()
            .filter(e -> e.getTargetId().equals(target.contact().getId()))
            .findFirst()
            .orElseThrow();
    var deleted =
        audit.stream()
            .filter(e -> e.getTargetId().equals(source.contact().getId()))
            .findFirst()
            .orElseThrow();
    assertThat(inherited.getAction()).isEqualTo("CUSTOMER_CONTACT_RESTRICTION_INHERITED");
    assertThat(inherited.getBeforeValues()).containsEntry("business_status", "UNKNOWN");
    assertThat(inherited.getAfterValues())
        .containsEntry("business_status", "DENIED")
        .containsEntry("source_contact_id", source.contact().getId());
    assertThat(deleted.getAction()).isEqualTo("CUSTOMER_CONTACT_DELETED");
    assertThat(deleted.getBeforeValues()).containsEntry("deleted", "false");
    assertThat(deleted.getAfterValues()).containsEntry("deleted", "true");
    assertThat(inherited.getAfterValues().get("operation_id"))
        .isEqualTo(deleted.getAfterValues().get("operation_id"));
    assertThat(audit)
        .allSatisfy(e -> assertThat(e.getAfterValues().toString()).doesNotContain("private"));
  }

  @Test
  void changingAValueRecordsOnlyItsFieldNameAndLeavesNormalizedNoOpUnaudited() {
    var created =
        service.create(
            STORE_ID,
            "customer",
            new ContactValue(ContactType.EMAIL, "private@EXAMPLE.TEST"),
            ACTOR_ID);
    audit.clear();
    service.update(
        STORE_ID,
        "customer",
        created.contact().getId(),
        0L,
        new ContactValue(ContactType.EMAIL, "private@example.test"),
        ACTOR_ID);
    assertThat(audit).isEmpty();
    service.update(
        STORE_ID,
        "customer",
        created.contact().getId(),
        0L,
        new ContactValue(ContactType.LINE, "private-line"),
        ACTOR_ID);
    assertThat(audit).hasSize(1);
    assertThat(audit.getFirst().getAction()).isEqualTo("CUSTOMER_CONTACT_UPDATED");
    assertThat(audit.getFirst().getBeforeValues()).containsEntry("type", "EMAIL");
    assertThat(audit.getFirst().getAfterValues())
        .containsEntry("type", "LINE")
        .containsEntry("redacted_fields_changed", "value");
    assertThat(audit.getFirst().getAfterValues().toString()).doesNotContain("private");
  }

  @Test
  void editingTheSourceInheritsRestrictionsButDeletingUnchangedDuplicatesAddsNoInheritanceAudit() {
    var source =
        service.create(
            STORE_ID, "customer", new ContactValue(ContactType.LINE, "private-shared"), ACTOR_ID);
    var target =
        service.create(
            STORE_ID, "customer", new ContactValue(ContactType.LINE, "private-shared"), ACTOR_ID);
    service.changePermission(
        STORE_ID,
        "customer",
        source.contact().getId(),
        0L,
        ContactPurpose.MARKETING,
        new PermissionChange(ContactPermissionStatus.DENIED, "private-source", "private-reason"),
        ACTOR_ID);
    audit.clear();
    service.update(
        STORE_ID,
        "customer",
        source.contact().getId(),
        0L,
        new ContactValue(ContactType.LINE, "private-new"),
        ACTOR_ID);
    assertThat(audit)
        .extracting(AuditEvent::getAction)
        .containsExactly("CUSTOMER_CONTACT_RESTRICTION_INHERITED", "CUSTOMER_CONTACT_UPDATED");
    assertThat(audit.getFirst().getTargetId()).isEqualTo(target.contact().getId());
    assertThat(audit.getFirst().getAfterValues()).containsEntry("marketing_status", "DENIED");
    var duplicate =
        service.create(
            STORE_ID, "customer", new ContactValue(ContactType.LINE, "private-shared"), ACTOR_ID);
    service.changePermission(
        STORE_ID,
        "customer",
        duplicate.contact().getId(),
        0L,
        ContactPurpose.MARKETING,
        new PermissionChange(ContactPermissionStatus.DENIED, "private-source", "private-reason"),
        ACTOR_ID);
    audit.clear();
    service.delete(STORE_ID, "customer", target.contact().getId(), 0L, ACTOR_ID);
    assertThat(audit).extracting(AuditEvent::getAction).containsExactly("CUSTOMER_CONTACT_DELETED");
  }

  @Test
  void deniedInputsAndMissingContactsNeverCreateSuccessfulAudit() {
    var created =
        service.create(
            STORE_ID, "customer", new ContactValue(ContactType.LINE, "private"), ACTOR_ID);
    service.changePermission(
        STORE_ID,
        "customer",
        created.contact().getId(),
        0L,
        ContactPurpose.BUSINESS,
        new PermissionChange(ContactPermissionStatus.DENIED, "private-source", "private-reason"),
        ACTOR_ID);
    audit.clear();
    assertThatThrownBy(
            () ->
                service.changePermission(
                    STORE_ID,
                    "customer",
                    created.contact().getId(),
                    0L,
                    ContactPurpose.BUSINESS,
                    new PermissionChange(
                        ContactPermissionStatus.UNKNOWN, "private-source", "private-reason"),
                    ACTOR_ID))
        .isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> service.delete(STORE_ID, "customer", "missing", 0L, ACTOR_ID))
        .isInstanceOf(RuntimeException.class);
    assertThatThrownBy(
            () -> service.prefer(STORE_ID, "customer", created.contact().getId(), 1L, ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    when(customers.isMerged(STORE_ID, "customer")).thenReturn(true);
    assertThatThrownBy(
            () -> service.delete(STORE_ID, "customer", created.contact().getId(), 0L, ACTOR_ID))
        .isInstanceOf(RuntimeException.class);
    assertThat(audit).isEmpty();
  }
}
