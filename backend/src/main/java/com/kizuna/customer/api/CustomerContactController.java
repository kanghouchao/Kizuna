package com.kizuna.customer.api;

import com.kizuna.customer.api.dto.ContactHistoryResponse;
import com.kizuna.customer.api.dto.ContactPermissionRequest;
import com.kizuna.customer.api.dto.ContactRequest;
import com.kizuna.customer.api.dto.ContactResponse;
import com.kizuna.customer.application.CustomerContactService;
import com.kizuna.customer.domain.ContactPurpose;
import com.kizuna.shared.storescope.CurrentStore;
import com.kizuna.shared.web.IfMatchVersion;
import com.kizuna.shared.web.JwtClaims;
import jakarta.validation.Valid;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/customers/{customerId}")
@RequiredArgsConstructor
public class CustomerContactController {
  private final CustomerContactService service;

  @GetMapping("/contacts")
  @PreAuthorize("hasAuthority('PERM_CUSTOMER_MANAGE')")
  public Page<ContactResponse> list(
      @CurrentStore Long storeId,
      @PathVariable String customerId,
      @PageableDefault(size = 20, sort = "id") Pageable pageable) {
    return service.list(storeId, customerId, pageable).map(ContactResponse::of);
  }

  @PostMapping("/contacts")
  @PreAuthorize("hasAuthority('PERM_CUSTOMER_MANAGE')")
  public ResponseEntity<ContactResponse> create(
      @CurrentStore Long storeId,
      @PathVariable String customerId,
      @Valid @RequestBody ContactRequest request,
      Principal principal) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            ContactResponse.of(
                service.create(
                    storeId, customerId, request.command(), JwtClaims.userIdOf(principal))));
  }

  @PutMapping("/contacts/{contactId}")
  @PreAuthorize("hasAuthority('PERM_CUSTOMER_MANAGE')")
  public ContactResponse update(
      @CurrentStore Long storeId,
      @PathVariable String customerId,
      @PathVariable String contactId,
      @IfMatchVersion long version,
      @Valid @RequestBody ContactRequest request,
      Principal principal) {
    return ContactResponse.of(
        service.update(
            storeId,
            customerId,
            contactId,
            version,
            request.command(),
            JwtClaims.userIdOf(principal)));
  }

  @PutMapping("/contacts/{contactId}/permissions/{purpose}")
  @PreAuthorize("hasAuthority('PERM_CUSTOMER_MANAGE')")
  public ContactResponse permission(
      @CurrentStore Long storeId,
      @PathVariable String customerId,
      @PathVariable String contactId,
      @PathVariable ContactPurpose purpose,
      @IfMatchVersion long version,
      @Valid @RequestBody ContactPermissionRequest request,
      Principal principal) {
    return ContactResponse.of(
        service.changePermission(
            storeId,
            customerId,
            contactId,
            version,
            purpose,
            request.command(),
            JwtClaims.userIdOf(principal)));
  }

  @DeleteMapping("/contacts/{contactId}")
  @PreAuthorize("hasAuthority('PERM_CUSTOMER_MANAGE')")
  public ResponseEntity<Void> delete(
      @CurrentStore Long storeId,
      @PathVariable String customerId,
      @PathVariable String contactId,
      @IfMatchVersion long version,
      Principal principal) {
    service.delete(storeId, customerId, contactId, version, JwtClaims.userIdOf(principal));
    return ResponseEntity.noContent().build();
  }

  /** 同じ種類の優先をこの連絡先へ移す。要求は状態だけを運ぶので、既に優先でも 204 を返す。 */
  @PutMapping("/contacts/{contactId}/preference")
  @PreAuthorize("hasAuthority('PERM_CUSTOMER_MANAGE')")
  public ResponseEntity<Void> prefer(
      @CurrentStore Long storeId,
      @PathVariable String customerId,
      @PathVariable String contactId,
      @IfMatchVersion long version,
      Principal principal) {
    service.prefer(storeId, customerId, contactId, version, JwtClaims.userIdOf(principal));
    return ResponseEntity.noContent().build();
  }

  /** 優先を外す。既に外れていても 204 を返す。 */
  @DeleteMapping("/contacts/{contactId}/preference")
  @PreAuthorize("hasAuthority('PERM_CUSTOMER_MANAGE')")
  public ResponseEntity<Void> unprefer(
      @CurrentStore Long storeId,
      @PathVariable String customerId,
      @PathVariable String contactId,
      @IfMatchVersion long version,
      Principal principal) {
    service.unprefer(storeId, customerId, contactId, version, JwtClaims.userIdOf(principal));
    return ResponseEntity.noContent().build();
  }

  @GetMapping("/contact-history")
  @PreAuthorize("hasAuthority('PERM_CUSTOMER_MANAGE')")
  public Page<ContactHistoryResponse> history(
      @CurrentStore Long storeId,
      @PathVariable String customerId,
      @PageableDefault(
              size = 20,
              sort = {"occurredAt", "id"},
              direction = Sort.Direction.DESC)
          Pageable pageable) {
    return service.history(storeId, customerId, pageable).map(ContactHistoryResponse::of);
  }
}
