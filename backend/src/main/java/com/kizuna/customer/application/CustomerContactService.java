package com.kizuna.customer.application;

import com.kizuna.customer.application.CustomerCommands.ContactValue;
import com.kizuna.customer.application.CustomerCommands.PermissionChange;
import com.kizuna.customer.application.CustomerViews.ContactView;
import com.kizuna.customer.domain.ContactAction;
import com.kizuna.customer.domain.ContactPermissionStatus;
import com.kizuna.customer.domain.ContactPermissions;
import com.kizuna.customer.domain.ContactPurpose;
import com.kizuna.customer.domain.ContactRestrictionView;
import com.kizuna.customer.domain.ContactState;
import com.kizuna.customer.domain.ContactSummary;
import com.kizuna.customer.domain.ContactType;
import com.kizuna.customer.domain.CustomerContact;
import com.kizuna.customer.domain.CustomerContactHistory;
import com.kizuna.customer.domain.CustomerContactHistoryRepository;
import com.kizuna.customer.domain.CustomerContactRepository;
import com.kizuna.customer.domain.CustomerRepository;
import com.kizuna.customer.domain.MergePreferences;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.user.application.BusinessAudit;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CustomerContactService {
  private final CustomerRepository customers;
  private final CustomerContactRepository contacts;
  private final CustomerContactHistoryRepository histories;
  private final BusinessAudit businessAudit;

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Page<ContactView> list(Long storeId, String customerId, Pageable pageable) {
    String resolved = resolve(storeId, customerId);
    var page = contacts.findByStoreIdAndCustomerIdAndDeletedFalse(storeId, resolved, pageable);
    var values = page.getContent().stream().map(CustomerContact::getValue).distinct().toList();
    // 同値の状態組だけを読むため、重複行数によらず一値あたり最大 3 種類 × 9 状態組に収まる。
    Map<ContactKey, ContactPermissions> restrictions =
        values.isEmpty()
            ? Map.of()
            : contacts.findRestrictions(storeId, resolved, values).stream()
                .collect(
                    Collectors.toMap(
                        c -> new ContactKey(c.getType(), c.getValue()),
                        ContactRestrictionView::permissions,
                        ContactPermissions::restrict));
    return page.map(
        c -> new ContactView(c, restrictions.get(new ContactKey(c.getType(), c.getValue()))));
  }

  @Transactional
  public ContactView create(Long storeId, String customerId, ContactValue input, long actorId) {
    lock(storeId, customerId);
    CustomerContact contact =
        contacts.saveAndFlush(
            CustomerContact.create(storeId, customerId, input.type(), input.value()));
    var history =
        record(contact, ContactAction.CREATE, null, actorId, UUID.randomUUID().toString());
    audit(contact, null, history);
    return view(storeId, contact);
  }

  @Transactional
  public ContactView update(
      Long storeId, String customerId, String id, long version, ContactValue input, long actorId) {
    lock(storeId, customerId);
    var contact = active(storeId, customerId, id, version);
    var before = contact.state();
    var auditBefore = ContactAuditSnapshot.of(contact);
    if (contact.isPreferred()) {
      contacts
          .findPreferred(storeId, customerId, input.type())
          .filter(other -> !other.getId().equals(id))
          .ifPresent(
              other -> {
                throw new ConflictException("変更先の種類に優先連絡先があります。先に優先指定を解除してください");
              });
    }
    contact.change(input.type(), input.value());
    String operationId = UUID.randomUUID().toString();
    if (before.type() != contact.getType() || !before.value().equals(contact.getValue()))
      inheritBeforeRemoval(storeId, contact, before, operationId, actorId);
    var history = record(contact, ContactAction.UPDATE, before, actorId, operationId);
    audit(contact, auditBefore, history);
    contacts.flush();
    return view(storeId, contact);
  }

  @Transactional
  public ContactView changePermission(
      Long storeId,
      String customerId,
      String id,
      long version,
      ContactPurpose purpose,
      PermissionChange input,
      long actorId) {
    lock(storeId, customerId);
    var contact = active(storeId, customerId, id, version);
    var before = contact.state();
    var auditBefore = ContactAuditSnapshot.of(contact);
    contact.changePermission(purpose, input.status());
    var history =
        histories.save(
            CustomerContactHistory.permission(
                contact,
                actorId,
                before,
                purpose,
                input.source(),
                input.reason(),
                UUID.randomUUID().toString()));
    audit(contact, auditBefore, history);
    contacts.flush();
    return view(storeId, contact);
  }

  @Transactional
  public void delete(Long storeId, String customerId, String id, long version, long actorId) {
    lock(storeId, customerId);
    var contact = active(storeId, customerId, id, version);
    var before = contact.state();
    var auditBefore = ContactAuditSnapshot.of(contact);
    String operationId = UUID.randomUUID().toString();
    inheritBeforeRemoval(storeId, contact, before, operationId, actorId);
    contact.delete();
    var history = record(contact, ContactAction.DELETE, before, actorId, operationId);
    audit(contact, auditBefore, history);
  }

  /**
   * 連絡先を同じ種類の優先にする。既に優先なら何もしない。
   *
   * <p>前の優先は同じ取引で外す。名指されない行の書き換えは、連絡先行への書き込みすべてが先に取る顧客行のロックで直列化される。
   */
  @Transactional
  public void prefer(Long storeId, String customerId, String id, long version, long actorId) {
    lock(storeId, customerId);
    var chosen = active(storeId, customerId, id, version);
    if (chosen.isPreferred()) return;
    String operationId = UUID.randomUUID().toString();
    var previous = contacts.findPreferred(storeId, customerId, chosen.getType()).orElse(null);
    if (previous != null) {
      changePreference(previous, false, actorId, operationId);
      // 部分一意索引を満たしたまま指定先を切り替えるため、解除を先に確定させる。
      contacts.flush();
    }
    changePreference(chosen, true, actorId, operationId);
  }

  /** 連絡先の優先を外す。既に優先でなければ何もしない。 */
  @Transactional
  public void unprefer(Long storeId, String customerId, String id, long version, long actorId) {
    lock(storeId, customerId);
    var chosen = active(storeId, customerId, id, version);
    if (!chosen.isPreferred()) return;
    changePreference(chosen, false, actorId, UUID.randomUUID().toString());
  }

  private void changePreference(
      CustomerContact contact, boolean preferred, long actorId, String operationId) {
    var before = contact.state();
    var auditBefore = ContactAuditSnapshot.of(contact);
    contact.prefer(preferred);
    var history = record(contact, ContactAction.PREFERENCE, before, actorId, operationId);
    audit(contact, auditBefore, history);
  }

  @Transactional(readOnly = true)
  public Page<CustomerContactHistory> history(Long storeId, String customerId, Pageable pageable) {
    return histories.history(storeId, resolve(storeId, customerId), pageable);
  }

  @Transactional(readOnly = true)
  public Map<String, List<ContactSummary>> preferred(Long storeId, Collection<String> customerIds) {
    if (customerIds.isEmpty()) return Map.of();
    return contacts
        .findByStoreIdAndCustomerIdInAndPreferredTrueAndDeletedFalseOrderByIdAsc(
            storeId, customerIds)
        .stream()
        .collect(
            Collectors.groupingBy(
                CustomerContact::getCustomerId,
                Collectors.mapping(ContactSummary::from, Collectors.toList())));
  }

  @Transactional
  public void transfer(
      Long storeId,
      String survivingId,
      String mergedId,
      Long actorId,
      MergePreferences preferences) {
    var rows =
        Stream.concat(
                contacts.findByStoreIdAndCustomerIdOrderByIdAsc(storeId, survivingId).stream(),
                contacts.findByStoreIdAndCustomerIdOrderByIdAsc(storeId, mergedId).stream())
            .toList();
    var before =
        rows.stream().collect(Collectors.toMap(CustomerContact::getId, CustomerContact::state));
    String operationId = UUID.randomUUID().toString();
    // 付替えと優先指定の順に依存せず部分一意制約を満たすため、旧指定の解除を先に反映する。
    rows.forEach(c -> c.prefer(false));
    contacts.flush();
    for (var c : rows) {
      boolean moving = c.getCustomerId().equals(mergedId);
      if (moving) c.transfer(survivingId);
      c.prefer(!c.isDeleted() && Objects.equals(preferences.selected(c.getType()), c.getId()));
      record(
          c,
          moving ? ContactAction.TRANSFER : ContactAction.PREFERENCE,
          before.get(c.getId()),
          actorId,
          operationId);
    }
    contacts.flush();
  }

  private CustomerContactHistory record(
      CustomerContact contact,
      ContactAction action,
      ContactState before,
      Long actorId,
      String operationId) {
    if (!contact.state().equals(before))
      return histories.save(
          CustomerContactHistory.record(contact, action, actorId, before, operationId));
    return null;
  }

  private void audit(
      CustomerContact contact, ContactAuditSnapshot before, CustomerContactHistory history) {
    if (history == null) return;
    contacts.flush();
    histories.flush();
    var after = ContactAuditSnapshot.of(contact).after(before, history);
    businessAudit.record(
        history.getActorId(),
        contact.getStoreId(),
        switch (history.getAction()) {
          case CREATE -> "CUSTOMER_CONTACT_CREATED";
          case UPDATE -> "CUSTOMER_CONTACT_UPDATED";
          case DELETE -> "CUSTOMER_CONTACT_DELETED";
          case RESTRICTION_INHERITANCE -> "CUSTOMER_CONTACT_RESTRICTION_INHERITED";
          case PREFERENCE -> "CUSTOMER_CONTACT_PREFERENCE_CHANGED";
          case PERMISSION_CHANGE -> "CUSTOMER_CONTACT_PERMISSION_RECORDED";
          default -> throw new IllegalArgumentException("対象外の連絡先監査操作です");
        },
        "CUSTOMER_CONTACT",
        contact.getId(),
        "CUSTOMER_CONTACT_HISTORY",
        history.getId(),
        before == null ? Map.of() : before.values(),
        after);
  }

  private record ContactKey(ContactType type, String value) {}

  private ContactView view(Long storeId, CustomerContact contact) {
    var group =
        contacts.findByStoreIdAndCustomerIdAndTypeAndValueAndDeletedFalse(
            storeId, contact.getCustomerId(), contact.getType(), contact.getValue());
    return new ContactView(contact, restriction(group));
  }

  private ContactPermissions restriction(List<CustomerContact> group) {
    return group.stream()
        .map(CustomerContact::permissions)
        .reduce(
            new ContactPermissions(
                ContactPermissionStatus.ALLOWED, ContactPermissionStatus.ALLOWED),
            ContactPermissions::restrict);
  }

  private void inheritBeforeRemoval(
      Long storeId,
      CustomerContact source,
      ContactState beforeRemoval,
      String operationId,
      Long actorId) {
    var group =
        contacts.findByStoreIdAndCustomerIdAndTypeAndValueAndDeletedFalse(
            storeId, source.getCustomerId(), beforeRemoval.type(), beforeRemoval.value());
    // 値変更後の照会には除去元が含まれないため、操作直前の状態を共同制約へ戻す。
    var restriction =
        restriction(group)
            .restrict(
                new ContactPermissions(
                    beforeRemoval.businessStatus(), beforeRemoval.marketingStatus()));
    for (var target : group) {
      if (target.getId().equals(source.getId())) continue;
      var before = target.state();
      var auditBefore = ContactAuditSnapshot.of(target);
      target.inheritRestriction(restriction);
      var history =
          histories.save(
              CustomerContactHistory.inheritance(
                  target, actorId, before, operationId, source.getId()));
      if (!target.state().equals(before)) audit(target, auditBefore, history);
    }
  }

  private CustomerContact active(Long storeId, String customerId, String id, long version) {
    var contact =
        contacts
            .findByIdAndStoreIdAndCustomerIdAndDeletedFalse(id, storeId, customerId)
            .orElseThrow(() -> new NotFoundException("連絡先が見つかりません"));
    contact.requireVersion(version);
    return contact;
  }

  private String resolve(Long storeId, String customerId) {
    return customers
        .findResolvingMerge(storeId, customerId)
        .orElseThrow(() -> new NotFoundException("顧客が見つかりません"))
        .getId();
  }

  private void lock(Long storeId, String customerId) {
    customers
        .findByIdAndStoreIdForUpdate(customerId, storeId)
        .orElseThrow(() -> new NotFoundException("顧客が見つかりません"));
    if (customers.isMerged(storeId, customerId))
      throw new ConflictException("統合済みの顧客です。統合先の顧客を編集してください");
  }
}
