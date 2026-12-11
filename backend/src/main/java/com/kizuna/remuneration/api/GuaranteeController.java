package com.kizuna.remuneration.api;

import com.kizuna.remuneration.api.dto.GuaranteeListResponse;
import com.kizuna.remuneration.api.dto.GuaranteeMutationResponse;
import com.kizuna.remuneration.api.dto.RemunerationChangeResponse;
import com.kizuna.remuneration.api.dto.RemunerationRequests.CancellationRequest;
import com.kizuna.remuneration.api.dto.RemunerationRequests.GuaranteeCorrectionRequest;
import com.kizuna.remuneration.api.dto.RemunerationRequests.GuaranteeCreateRequest;
import com.kizuna.remuneration.application.RemunerationManagementService;
import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.storescope.CurrentStore;
import com.kizuna.shared.web.IfMatchVersion;
import com.kizuna.shared.web.JwtClaims;
import com.kizuna.shared.web.Replays;
import jakarta.validation.Valid;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class GuaranteeController {
  private final RemunerationManagementService service;

  @GetMapping("/remuneration-guarantees")
  @PreAuthorize("hasAuthority('PERM_ORDER_MANAGE') and hasAuthority('PERM_REMUNERATION_VIEW')")
  public GuaranteeListResponse list(
      @CurrentStore Long storeId,
      @RequestParam(name = "person_id") Long personId,
      @PageableDefault(
              size = 20,
              sort = {})
          Pageable pageable) {
    return GuaranteeListResponse.of(service.guarantees(storeId, personId, pageable));
  }

  /** If-Match は本人の保証条件の時間線の版。時間線の行がまだ無い本人は 0。 */
  @PostMapping("/cast-persons/{personId}/remuneration-guarantees")
  @ResponseStatus(HttpStatus.CREATED)
  @PreAuthorize(
      "hasAuthority('PERM_ORDER_MANAGE') and hasAuthority('PERM_REMUNERATION_VIEW') and hasAuthority('PERM_GUARANTEE_MANAGE')")
  public GuaranteeMutationResponse create(
      @CurrentStore Long storeId,
      @PathVariable Long personId,
      @IfMatchVersion long timelineVersion,
      @Valid @RequestBody GuaranteeCreateRequest request,
      Authentication authentication) {
    var command = request.command(personId, timelineVersion);
    return GuaranteeMutationResponse.of(
        Replays.write(
            DbConstraint.UQ_T_OPERATION_RECEIPTS_KEY,
            () ->
                service.createGuarantee(
                    storeId,
                    command,
                    JwtClaims.userIdOf(authentication),
                    RemunerationCorrectionAuthority.held(authentication)),
            () -> service.replayGuarantee(storeId, command, JwtClaims.userIdOf(authentication))));
  }

  @PostMapping("/remuneration-guarantees/{id}/corrections")
  @ResponseStatus(HttpStatus.CREATED)
  @PreAuthorize(
      "hasAuthority('PERM_ORDER_MANAGE') and hasAuthority('PERM_REMUNERATION_VIEW') and hasAuthority('PERM_GUARANTEE_MANAGE') and hasAuthority('PERM_REMUNERATION_CORRECT')")
  public GuaranteeMutationResponse correct(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody GuaranteeCorrectionRequest request,
      Principal principal) {
    var command = request.command(id, version);
    return GuaranteeMutationResponse.of(
        Replays.write(
            DbConstraint.UQ_T_OPERATION_RECEIPTS_KEY,
            () -> service.correctGuarantee(storeId, command, JwtClaims.userIdOf(principal)),
            () -> service.replayGuarantee(storeId, command, JwtClaims.userIdOf(principal))));
  }

  @PostMapping("/remuneration-guarantees/{id}/cancellation")
  @PreAuthorize(
      "hasAuthority('PERM_ORDER_MANAGE') and hasAuthority('PERM_REMUNERATION_VIEW') and hasAuthority('PERM_GUARANTEE_MANAGE') and hasAuthority('PERM_REMUNERATION_CORRECT')")
  public GuaranteeMutationResponse cancel(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody CancellationRequest request,
      Principal principal) {
    var command = request.guaranteeCommand(id, version);
    return GuaranteeMutationResponse.of(
        Replays.write(
            DbConstraint.UQ_T_OPERATION_RECEIPTS_KEY,
            () -> service.cancelGuarantee(storeId, command, JwtClaims.userIdOf(principal)),
            () -> service.replayGuarantee(storeId, command, JwtClaims.userIdOf(principal))));
  }

  @GetMapping("/remuneration-guarantees/{id}/changes")
  @PreAuthorize("hasAuthority('PERM_ORDER_MANAGE') and hasAuthority('PERM_REMUNERATION_VIEW')")
  public Page<RemunerationChangeResponse> history(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @PageableDefault(
              size = 20,
              sort = {"createdAt", "id"},
              direction = Sort.Direction.DESC)
          Pageable pageable) {
    return service.guaranteeChanges(storeId, id, pageable).map(RemunerationChangeResponse::of);
  }
}
