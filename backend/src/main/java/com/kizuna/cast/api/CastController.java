package com.kizuna.cast.api;

import com.kizuna.cast.api.dto.CastCreateRequest;
import com.kizuna.cast.api.dto.CastEnrollmentSnapshotResponse;
import com.kizuna.cast.api.dto.CastEnrollmentStatusHistoryResponse;
import com.kizuna.cast.api.dto.CastEnrollmentStatusResponse;
import com.kizuna.cast.api.dto.CastInvitationResponse;
import com.kizuna.cast.api.dto.CastMapper;
import com.kizuna.cast.api.dto.CastPublicResponse;
import com.kizuna.cast.api.dto.CastPublicationRequest;
import com.kizuna.cast.api.dto.CastPublicationResponse;
import com.kizuna.cast.api.dto.CastResponse;
import com.kizuna.cast.api.dto.CastSummaryResponse;
import com.kizuna.cast.api.dto.CastUpdateRequest;
import com.kizuna.cast.application.CastEnrollmentService;
import com.kizuna.cast.application.CastInvitationService;
import com.kizuna.cast.application.CastService;
import com.kizuna.shared.storescope.CurrentStore;
import com.kizuna.shared.web.IfMatchVersion;
import com.kizuna.shared.web.JwtClaims;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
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
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/casts")
@RequiredArgsConstructor
public class CastController {

  private final CastService castService;
  private final CastMapper castMapper;
  private final CastEnrollmentService enrollmentService;
  private final CastInvitationService castInvitationService;

  @GetMapping
  @PreAuthorize("hasAuthority('PERM_CAST_MANAGE')")
  public ResponseEntity<Page<CastSummaryResponse>> list(
      @CurrentStore Long storeId,
      @RequestParam(required = false) String search,
      @PageableDefault(size = 20, sort = "createdAt") Pageable pageable) {
    return ResponseEntity.ok(
        castService.list(storeId, search, pageable).map(castMapper::toSummaryResponse));
  }

  @GetMapping("/{id}")
  @PreAuthorize("hasAuthority('PERM_CAST_MANAGE')")
  public ResponseEntity<CastResponse> get(@CurrentStore Long storeId, @PathVariable String id) {
    return ResponseEntity.ok(castMapper.toResponse(castService.get(storeId, id)));
  }

  @PostMapping
  @PreAuthorize("hasAuthority('PERM_CAST_MANAGE')")
  public ResponseEntity<CastResponse> create(
      @CurrentStore Long storeId,
      @Valid @RequestBody CastCreateRequest request,
      Principal principal) {
    var created =
        castService.create(storeId, castMapper.toCommand(request), JwtClaims.userIdOf(principal));
    return ResponseEntity.status(HttpStatus.CREATED).body(castMapper.toResponse(created));
  }

  @PutMapping("/{id}")
  @PreAuthorize("hasAuthority('PERM_CAST_MANAGE')")
  public ResponseEntity<CastResponse> update(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody CastUpdateRequest request,
      Principal principal) {
    return ResponseEntity.ok(
        castMapper.toResponse(
            castService.update(
                storeId,
                id,
                version,
                castMapper.toCommand(request),
                JwtClaims.userIdOf(principal))));
  }

  @DeleteMapping("/{id}")
  @PreAuthorize("hasAuthority('PERM_CAST_MANAGE')")
  public ResponseEntity<Void> delete(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      Principal principal) {
    castService.delete(storeId, id, version, JwtClaims.userIdOf(principal));
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/{id}/invitation")
  @PreAuthorize("hasAuthority('PERM_CAST_INVITE')")
  public ResponseEntity<CastInvitationResponse> issueInvitation(
      @CurrentStore Long storeId, @PathVariable String id, Principal principal) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            CastInvitationResponse.of(
                castInvitationService.issue(storeId, id, JwtClaims.userIdOf(principal))));
  }

  @PatchMapping("/{id}/publication")
  @PreAuthorize("hasAuthority('PERM_CAST_MANAGE')")
  public ResponseEntity<CastPublicationResponse> changePublication(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody CastPublicationRequest request,
      Principal principal) {
    return ResponseEntity.ok(
        CastPublicationResponse.of(
            castService.changePublication(
                storeId, id, version, request.publicationStatus(), JwtClaims.userIdOf(principal))));
  }

  @PostMapping("/{id}/suspension")
  @PreAuthorize("hasAuthority('PERM_CAST_MANAGE')")
  public CastEnrollmentStatusResponse suspend(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      Principal principal) {
    return CastEnrollmentStatusResponse.of(
        enrollmentService.suspend(storeId, id, version, JwtClaims.userIdOf(principal)));
  }

  @PostMapping("/{id}/resumption")
  @PreAuthorize("hasAuthority('PERM_CAST_MANAGE')")
  public CastEnrollmentStatusResponse resume(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      Principal principal) {
    return CastEnrollmentStatusResponse.of(
        enrollmentService.resume(storeId, id, version, JwtClaims.userIdOf(principal)));
  }

  @PostMapping("/{id}/withdrawal")
  @PreAuthorize("hasAuthority('PERM_CAST_MANAGE')")
  public CastEnrollmentStatusResponse withdraw(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      Principal principal) {
    return CastEnrollmentStatusResponse.of(
        enrollmentService.withdraw(storeId, id, version, JwtClaims.userIdOf(principal)));
  }

  @GetMapping("/{id}/status-histories")
  @PreAuthorize("hasAuthority('PERM_CAST_MANAGE')")
  public Page<CastEnrollmentStatusHistoryResponse> history(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @PageableDefault(
              size = 20,
              sort = {"recordedAt", "id"},
              direction = Sort.Direction.DESC)
          Pageable pageable) {
    return enrollmentService
        .history(storeId, id, pageable)
        .map(CastEnrollmentStatusHistoryResponse::of);
  }

  @GetMapping("/{id}/snapshots")
  @PreAuthorize("hasAuthority('PERM_CAST_MANAGE')")
  public Page<CastEnrollmentSnapshotResponse> snapshots(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @PageableDefault(
              size = 20,
              sort = {"recordedAt", "id"},
              direction = Sort.Direction.DESC)
          Pageable pageable) {
    return enrollmentService
        .snapshots(storeId, id, pageable)
        .map(CastEnrollmentSnapshotResponse::of);
  }

  @GetMapping("/public")
  @PermitAll
  public ResponseEntity<List<CastPublicResponse>> listPublic(@CurrentStore Long storeId) {
    var published = castService.listPublished(storeId);
    return ResponseEntity.ok(
        published.profiles().stream()
            .map(profile -> castMapper.toPublicResponse(profile, published.publicDefinitions()))
            .toList());
  }
}
