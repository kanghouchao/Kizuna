package com.kizuna.recruitment.api;

import com.kizuna.recruitment.api.dto.ApplicantEnrollmentRequest;
import com.kizuna.recruitment.api.dto.ApplicantHistoryResponse;
import com.kizuna.recruitment.api.dto.ApplicantIntakeRequest;
import com.kizuna.recruitment.api.dto.ApplicantInterviewRequest;
import com.kizuna.recruitment.api.dto.ApplicantResponse;
import com.kizuna.recruitment.api.dto.ApplicantSummaryResponse;
import com.kizuna.recruitment.api.dto.ApplicantTransitionRequest;
import com.kizuna.recruitment.api.dto.ApplicantUpdateRequest;
import com.kizuna.recruitment.api.dto.RecruitmentPolicyResponse;
import com.kizuna.recruitment.application.ApplicantService;
import com.kizuna.recruitment.domain.ApplicantStatus;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/applicants")
@RequiredArgsConstructor
public class ApplicantController {
  private final ApplicantService applicants;

  @GetMapping
  @PreAuthorize("hasAuthority('PERM_RECRUITMENT_VIEW')")
  public Page<ApplicantSummaryResponse> list(
      @CurrentStore Long storeId,
      @RequestParam(required = false) String search,
      @RequestParam(required = false) ApplicantStatus status,
      @PageableDefault(size = 20) Pageable pageable) {
    return applicants.list(storeId, search, status, pageable).map(ApplicantSummaryResponse::from);
  }

  @GetMapping("/policy")
  @PreAuthorize("hasAuthority('PERM_RECRUITMENT_VIEW')")
  public RecruitmentPolicyResponse policy() {
    return RecruitmentPolicyResponse.from(applicants.policy());
  }

  @GetMapping("/{id}")
  @PreAuthorize("hasAuthority('PERM_RECRUITMENT_VIEW')")
  public ApplicantResponse get(@CurrentStore Long storeId, @PathVariable String id) {
    return ApplicantResponse.from(applicants.get(storeId, id));
  }

  @PostMapping
  @PreAuthorize("hasAuthority('PERM_RECRUITMENT_VIEW') and hasAuthority('PERM_RECRUITMENT_MANAGE')")
  public ResponseEntity<ApplicantResponse> create(
      @CurrentStore Long storeId,
      @Valid @RequestBody ApplicantIntakeRequest request,
      Principal principal) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            ApplicantResponse.from(
                applicants.create(storeId, request.toIntake(), JwtClaims.userIdOf(principal))));
  }

  @PutMapping("/{id}")
  @PreAuthorize("hasAuthority('PERM_RECRUITMENT_VIEW') and hasAuthority('PERM_RECRUITMENT_MANAGE')")
  public ApplicantResponse update(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody ApplicantUpdateRequest request,
      Principal principal) {
    return ApplicantResponse.from(
        applicants.update(
            storeId, id, version, request.intake().toIntake(), JwtClaims.userIdOf(principal)));
  }

  @PutMapping("/{id}/interview")
  @PreAuthorize("hasAuthority('PERM_RECRUITMENT_VIEW') and hasAuthority('PERM_RECRUITMENT_MANAGE')")
  public ApplicantResponse interview(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody ApplicantInterviewRequest request,
      Principal principal) {
    return ApplicantResponse.from(
        applicants.interview(
            storeId, id, version, request.toInterview(), JwtClaims.userIdOf(principal)));
  }

  @PostMapping("/{id}/transitions")
  @PreAuthorize("hasAuthority('PERM_RECRUITMENT_VIEW') and hasAuthority('PERM_RECRUITMENT_MANAGE')")
  public ApplicantResponse transition(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody ApplicantTransitionRequest request,
      Principal principal) {
    return ApplicantResponse.from(
        applicants.transition(
            storeId, id, version, request.command(), JwtClaims.userIdOf(principal)));
  }

  @PostMapping("/{id}/decision")
  @PreAuthorize("hasAuthority('PERM_RECRUITMENT_VIEW') and hasAuthority('PERM_RECRUITMENT_DECIDE')")
  public ApplicantResponse decide(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody ApplicantTransitionRequest request,
      Principal principal) {
    return ApplicantResponse.from(
        applicants.decide(storeId, id, version, request.command(), JwtClaims.userIdOf(principal)));
  }

  @PostMapping("/{id}/enrollment")
  @PreAuthorize("hasAuthority('PERM_RECRUITMENT_VIEW') and hasAuthority('PERM_CAST_MANAGE')")
  public ResponseEntity<ApplicantResponse> enroll(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody ApplicantEnrollmentRequest request,
      Principal principal) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            ApplicantResponse.from(
                applicants.enroll(
                    storeId, id, version, request.toCast(), JwtClaims.userIdOf(principal))));
  }

  @GetMapping("/{id}/history")
  @PreAuthorize("hasAuthority('PERM_RECRUITMENT_VIEW')")
  public Page<ApplicantHistoryResponse> history(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @PageableDefault(
              size = 20,
              sort = {"createdAt", "id"},
              direction = Sort.Direction.DESC)
          Pageable pageable) {
    return applicants.history(storeId, id, pageable).map(ApplicantHistoryResponse::from);
  }
}
