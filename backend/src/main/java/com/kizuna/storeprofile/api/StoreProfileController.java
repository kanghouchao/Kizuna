package com.kizuna.storeprofile.api;

import com.kizuna.shared.storescope.CurrentStore;
import com.kizuna.shared.web.IfMatchVersion;
import com.kizuna.shared.web.JwtClaims;
import com.kizuna.storeprofile.api.dto.StoreProfileMapper;
import com.kizuna.storeprofile.api.dto.StoreProfileResponse;
import com.kizuna.storeprofile.api.dto.StoreProfileUpdateRequest;
import com.kizuna.storeprofile.application.StoreProfileService;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/config")
@RequiredArgsConstructor
public class StoreProfileController {

  private final StoreProfileService storeProfileService;
  private final StoreProfileMapper storeProfileMapper;

  @GetMapping
  @PreAuthorize("hasAuthority('PERM_STORE_PROFILE_MANAGE')")
  public ResponseEntity<StoreProfileResponse> get(@CurrentStore Long storeId) {
    return ResponseEntity.ok(storeProfileMapper.toResponse(storeProfileService.get(storeId)));
  }

  @PutMapping
  @PreAuthorize("hasAuthority('PERM_STORE_PROFILE_MANAGE')")
  public ResponseEntity<StoreProfileResponse> update(
      @CurrentStore Long storeId,
      @IfMatchVersion long version,
      @Valid @RequestBody StoreProfileUpdateRequest request,
      Principal principal) {
    return ResponseEntity.ok(
        storeProfileMapper.toResponse(
            storeProfileService.update(
                storeId,
                version,
                JwtClaims.userIdOf(principal),
                storeProfileMapper.toPatch(request))));
  }

  @GetMapping("/public")
  @PermitAll
  public ResponseEntity<StoreProfileResponse> getPublic(@CurrentStore Long storeId) {
    return ResponseEntity.ok(storeProfileMapper.toResponse(storeProfileService.get(storeId)));
  }
}
