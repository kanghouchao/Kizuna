package com.kizuna.customer.domain;

import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.persistence.StoreScopedEntity;
import com.kizuna.shared.validation.ContactValues;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "t_customer_contacts")
@Getter
@NoArgsConstructor
public class CustomerContact extends StoreScopedEntity {
  @Column(nullable = false)
  private String customerId;

  @Column(nullable = false, updatable = false)
  private String originCustomerId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private ContactType type;

  @Column(nullable = false, length = 320)
  private String value;

  @Column(nullable = false)
  private boolean preferred;

  @Column(nullable = false)
  private boolean deleted;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 10)
  private ContactPermissionStatus businessStatus = ContactPermissionStatus.UNKNOWN;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 10)
  private ContactPermissionStatus marketingStatus = ContactPermissionStatus.UNKNOWN;

  public void requireVersion(long expected) {
    if (!getVersion().equals(expected)) {
      throw new PreconditionFailedException("連絡先が他の操作で更新されています。最新の状態を取得してやり直してください");
    }
  }

  public ContactPermissions permissions() {
    return new ContactPermissions(businessStatus, marketingStatus);
  }

  public void inheritRestriction(ContactPermissions restriction) {
    var inherited = permissions().restrict(restriction);
    businessStatus = inherited.business();
    marketingStatus = inherited.marketing();
  }

  public void changePermission(ContactPurpose purpose, ContactPermissionStatus status) {
    var current = purpose == ContactPurpose.BUSINESS ? businessStatus : marketingStatus;
    if (current == ContactPermissionStatus.DENIED && status == ContactPermissionStatus.UNKNOWN)
      throw new ConflictException("拒否の解除には新しい根拠付きの許可変更が必要です");
    if (purpose == ContactPurpose.BUSINESS) businessStatus = status;
    else marketingStatus = status;
  }

  public static CustomerContact create(
      Long storeId, String customerId, ContactType type, String value) {
    var contact = new CustomerContact();
    contact.setStoreId(storeId);
    contact.customerId = customerId;
    contact.originCustomerId = customerId;
    contact.change(type, value);
    return contact;
  }

  public void change(ContactType type, String value) {
    if (type == null || value == null || value.isBlank() || value.length() > 320)
      throw new ServiceException("連絡先の種類と320文字以内の値を入力してください");
    String normalized =
        switch (type) {
          case PHONE -> ContactValues.phone(value, "value");
          case EMAIL -> ContactValues.email(value, "value");
          case LINE -> value.strip();
        };
    if (this.type != type || !normalized.equals(this.value)) {
      businessStatus = ContactPermissionStatus.UNKNOWN;
      marketingStatus = ContactPermissionStatus.UNKNOWN;
    }
    this.value = normalized;
    this.type = type;
  }

  public void prefer(boolean preferred) {
    this.preferred = preferred;
  }

  public void delete() {
    deleted = true;
    preferred = false;
  }

  public void transfer(String customerId) {
    this.customerId = customerId;
  }

  public ContactState state() {
    return new ContactState(
        customerId, type, value, preferred, deleted, businessStatus, marketingStatus);
  }
}
