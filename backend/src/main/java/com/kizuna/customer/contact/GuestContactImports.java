package com.kizuna.customer.contact;

import com.kizuna.customer.domain.ContactAction;
import com.kizuna.customer.domain.ContactPermissionStatus;
import com.kizuna.customer.domain.ContactPurpose;
import com.kizuna.customer.domain.ContactType;
import com.kizuna.customer.domain.CustomerContact;
import com.kizuna.customer.domain.CustomerContactHistory;
import com.kizuna.customer.domain.CustomerContactHistoryRepository;
import com.kizuna.customer.domain.CustomerContactRepository;
import com.kizuna.customer.domain.CustomerRepository;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.ServiceException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GuestContactImports {
  private final CustomerRepository customers;
  private final CustomerContactRepository contacts;
  private final CustomerContactHistoryRepository histories;

  @PreAuthorize("hasAuthority('PERM_CUSTOMER_MANAGE')")
  @Transactional(propagation = Propagation.MANDATORY)
  public GuestContactImport preview(
      Long storeId,
      String customerId,
      String contactId,
      ContactType type,
      String value,
      boolean marketing) {
    if (customerId != null) lock(storeId, customerId);
    if (contactId != null) {
      if (customerId == null) throw new ServiceException("新規顧客には既存の連絡先を指定できません");
      target(storeId, customerId, contactId, type, value);
    }
    return new GuestContactImport(
        type, value, result(storeId, customerId, type, value, marketing), contactId);
  }

  @PreAuthorize("hasAuthority('PERM_CUSTOMER_MANAGE')")
  @Transactional(propagation = Propagation.MANDATORY)
  public GuestContactImport record(
      Long storeId,
      String customerId,
      GuestContactImport input,
      String applicationId,
      String evidence,
      Long actorId) {
    lock(storeId, customerId);
    var contact =
        input.contactId() == null
            ? contacts.saveAndFlush(
                CustomerContact.create(storeId, customerId, input.type(), input.value()))
            : target(storeId, customerId, input.contactId(), input.type(), input.value());
    String operationId = UUID.randomUUID().toString();
    if (input.contactId() == null)
      histories.save(
          CustomerContactHistory.record(contact, ContactAction.CREATE, actorId, null, operationId));
    if (input.marketingResult() == GuestContactImport.MarketingResult.ALLOWED) {
      var before = contact.state();
      contact.changePermission(ContactPurpose.MARKETING, ContactPermissionStatus.ALLOWED);
      histories.save(
          CustomerContactHistory.guestConsent(
              contact, actorId, before, applicationId, evidence, operationId));
    }
    return new GuestContactImport(
        input.type(), input.value(), input.marketingResult(), contact.getId());
  }

  private GuestContactImport.MarketingResult result(
      Long storeId, String customerId, ContactType type, String value, boolean marketing) {
    if (!marketing) return GuestContactImport.MarketingResult.NOT_REQUESTED;
    if (customerId != null
        && contacts
            .findByStoreIdAndCustomerIdAndTypeAndValueAndDeletedFalse(
                storeId, customerId, type, value)
            .stream()
            .anyMatch(c -> c.getMarketingStatus() == ContactPermissionStatus.DENIED))
      return GuestContactImport.MarketingResult.DENIED_PRESERVED;
    return GuestContactImport.MarketingResult.ALLOWED;
  }

  private CustomerContact target(
      Long storeId, String customerId, String id, ContactType type, String value) {
    var contact =
        contacts
            .findByIdAndStoreIdAndCustomerIdAndDeletedFalse(id, storeId, customerId)
            .orElseThrow(() -> new NotFoundException("連絡先が見つかりません"));
    // 種類は作成後に変わらないので食い違いは要求の誤り、値の食い違いは選んだ後の編集に依る拒否である。
    if (contact.getType() != type) throw new ServiceException("申請と同じ種類・値の連絡先を選択してください");
    if (!contact.getValue().equals(value)) throw new ConflictException("申請と同じ種類・値の連絡先を選択してください");
    return contact;
  }

  /** 判定は押さえた実体からではなく別問い合わせで行う（{@code CustomerRepository#isMerged} の契約）。 */
  private void lock(Long storeId, String id) {
    customers
        .findByIdAndStoreIdForUpdate(id, storeId)
        .orElseThrow(() -> new NotFoundException("顧客が見つかりません"));
    if (customers.isMerged(storeId, id)) throw new NotFoundException("顧客が見つかりません");
  }
}
