package com.kizuna.recruitment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.kizuna.cast.application.CastCreateCommand;
import com.kizuna.cast.application.CastDetail;
import com.kizuna.cast.application.CastService;
import com.kizuna.cast.domain.CastEnrollment;
import com.kizuna.cast.domain.CastEnrollmentStatus;
import com.kizuna.cast.domain.CastProfile;
import com.kizuna.medium.lookup.MediumLookup;
import com.kizuna.medium.lookup.MediumReference;
import com.kizuna.recruitment.domain.Applicant;
import com.kizuna.recruitment.domain.ApplicantIntake;
import com.kizuna.recruitment.domain.ApplicantInterview;
import com.kizuna.recruitment.domain.ApplicantRepository;
import com.kizuna.recruitment.domain.ApplicantSourceType;
import com.kizuna.recruitment.domain.ApplicantStatus;
import com.kizuna.recruitment.domain.ApplicantStatusHistory;
import com.kizuna.recruitment.domain.ApplicantStatusHistoryRepository;
import com.kizuna.recruitment.domain.ReceptionChannel;
import com.kizuna.settings.application.ApplicantRetentionSettings;
import com.kizuna.settings.application.SystemConfigService;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.persistence.FluentPageCaptor;
import com.kizuna.user.application.BusinessAudit;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class ApplicantServiceTest {
  private static final Long STORE_ID = 7L;
  private static final long ACTOR_ID = 9L;
  @Mock ApplicantRepository applicants;
  @Mock ApplicantStatusHistoryRepository histories;
  @Mock BusinessAudit audit;
  @Mock SystemConfigService systemConfigs;
  @Mock CastService casts;
  @Mock MediumLookup mediumLookup;
  ApplicantService service;
  Applicant applicant;
  ApplicantIntake intake =
      new ApplicantIntake(
          "応募者",
          ReceptionChannel.PHONE,
          ApplicantSourceType.MEDIA,
          "媒体",
          null,
          "担当",
          "000",
          null,
          "住所",
          "経歴",
          "希望");

  @BeforeEach
  void setup() {
    service =
        new ApplicantService(applicants, histories, audit, systemConfigs, casts, mediumLookup);
    lenient()
        .when(mediumLookup.find(STORE_ID, "媒体"))
        .thenReturn(Optional.of(new MediumReference("媒体", "求人誌", true)));
    applicant = Applicant.receive(STORE_ID, intake);
    applicant.setId("a");
    ReflectionTestUtils.setField(applicant, "version", 0L);
  }

  void lock() {
    when(applicants.findByIdAndStoreIdForUpdate("a", STORE_ID)).thenReturn(Optional.of(applicant));
  }

  @Test
  void listPageIsNewestFirstEndingInIdWithClampedSize() {
    var pages = new FluentPageCaptor();
    doAnswer(pages.answer())
        .when(applicants)
        .findBy(ArgumentMatchers.<Specification<Applicant>>any(), any());

    service.list(STORE_ID, null, null, PageRequest.of(3, 500, Sort.by(Applicant::getName)));

    assertThat(pages.captured().getSort())
        .containsExactly(
            Sort.Order.desc(Applicant::getCreatedAt), Sort.Order.desc(Applicant::getId));
    assertThat(pages.captured().getPageNumber()).isEqualTo(3);
    assertThat(pages.captured().getPageSize()).isEqualTo(100);
  }

  @Test
  void anUnselectableMediumRejectsTheIntakeBeforeAnythingIsWritten() {
    when(mediumLookup.requireSelectable(STORE_ID, "媒体", null))
        .thenThrow(new ConflictException("停止中の媒体は選択できません"));
    assertThatThrownBy(() -> service.create(STORE_ID, intake, ACTOR_ID))
        .isInstanceOf(ConflictException.class)
        .hasMessage("停止中の媒体は選択できません");
    verify(applicants, never()).save(any());
  }

  @Test
  void updateKeepsTheMediumTheApplicantAlreadyHasSelectable() {
    lock();
    service.update(STORE_ID, "a", 0L, intake, ACTOR_ID);
    verify(mediumLookup).requireSelectable(STORE_ID, "媒体", "媒体");
  }

  @Test
  void policyReturnsEachTerminalStatusRetention() {
    when(systemConfigs.applicantRetentionSettings())
        .thenReturn(new ApplicantRetentionSettings(6, 12, 36));

    assertThat(service.policy()).isEqualTo(new ApplicantRetentionSettings(6, 12, 36));
  }

  @Test
  void createsPrivateApplicantAndInitialHistory() {
    when(applicants.save(any()))
        .thenAnswer(
            call -> {
              Applicant value = call.getArgument(0);
              value.setId("a");
              ReflectionTestUtils.setField(value, "version", 0L);
              return value;
            });
    var response = service.create(STORE_ID, intake, ACTOR_ID);
    verify(mediumLookup).requireSelectable(STORE_ID, "媒体", null);
    assertThat(response.medium()).isEqualTo(new MediumReference("媒体", "求人誌", true));
    assertThat(response.status()).isEqualTo(ApplicantStatus.RECEIVED);
    assertThat(response.address()).isEqualTo("住所");
    assertThat(response.modifiedBy()).isEqualTo(9L);
    verify(audit)
        .record(
            ACTOR_ID,
            STORE_ID,
            "APPLICANT_RECEIVED",
            "APPLICANT",
            "a",
            null,
            null,
            Map.of(),
            Map.of("status", "RECEIVED", "version", "0"));
    var captor = ArgumentCaptor.forClass(ApplicantStatusHistory.class);
    verify(histories).save(captor.capture());
    assertThat(captor.getValue().getPreviousStatus()).isNull();
    assertThat(captor.getValue().getActorId()).isEqualTo(9L);
    assertThat(captor.getValue().getStoreId()).isEqualTo(STORE_ID);
  }

  @Test
  void editsEvenIdenticalIntakeAndInterviewUnderVersionCheck() {
    lock();
    service.update(STORE_ID, "a", 0L, intake, ACTOR_ID);
    service.interview(
        STORE_ID,
        "a",
        0L,
        new ApplicantInterview(OffsetDateTime.now(), "担当", "私用メモ", Map.of("確認", true)),
        ACTOR_ID);
    assertThat(applicant.getEditSequence()).isEqualTo(2);
    assertThat(applicant.getInterview().notes()).isEqualTo("私用メモ");
    var safe = Map.of("status", "RECEIVED", "version", "0");
    verify(audit)
        .record(
            ACTOR_ID,
            STORE_ID,
            "APPLICANT_INTAKE_UPDATED",
            "APPLICANT",
            "a",
            null,
            null,
            safe,
            safe);
    verify(audit)
        .record(
            ACTOR_ID,
            STORE_ID,
            "APPLICANT_INTERVIEW_UPDATED",
            "APPLICANT",
            "a",
            null,
            null,
            safe,
            safe);
  }

  @Test
  void transitionRecordsReasonActorAndPreviousState() {
    lock();
    service.transition(
        STORE_ID,
        "a",
        0L,
        new ApplicantCommands.StatusChange(ApplicantStatus.SCREENING, "  選考開始  "),
        ACTOR_ID);
    var captor = ArgumentCaptor.forClass(ApplicantStatusHistory.class);
    verify(histories).save(captor.capture());
    var history = captor.getValue();
    assertThat(history.getPreviousStatus()).isEqualTo(ApplicantStatus.RECEIVED);
    assertThat(history.getNewStatus()).isEqualTo(ApplicantStatus.SCREENING);
    assertThat(history.getReason()).isEqualTo("選考開始");
    assertThat(history.getActorId()).isEqualTo(9L);
    assertThat(history.getStoreId()).isEqualTo(STORE_ID);
    verify(audit)
        .record(
            ACTOR_ID,
            STORE_ID,
            "APPLICANT_STATUS_CHANGED",
            "APPLICANT",
            "a",
            null,
            null,
            Map.of("status", "RECEIVED", "version", "0"),
            Map.of("status", "SCREENING", "version", "0"));
  }

  @Test
  void rejectsStaleBeforeAnyMutation() {
    lock();
    assertThatThrownBy(() -> service.update(STORE_ID, "a", 3L, intake, ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    assertThat(applicant.getEditSequence()).isZero();
    verifyNoInteractions(audit);
    verify(applicants, never()).flush();
    verify(histories, never()).save(any());
  }

  @Test
  void decisionRecordsReasonHistoryAndStatusOnlyAudit() {
    lock();
    ReflectionTestUtils.setField(applicant, "status", ApplicantStatus.INTERVIEWED);
    var response =
        service.decide(
            STORE_ID,
            "a",
            0L,
            new ApplicantCommands.StatusChange(ApplicantStatus.HIRED, "  面接で合意  "),
            ACTOR_ID);
    assertThat(response.status()).isEqualTo(ApplicantStatus.HIRED);
    assertThat(applicant.getModifiedBy()).isEqualTo(9L);
    var captor = ArgumentCaptor.forClass(ApplicantStatusHistory.class);
    verify(histories).save(captor.capture());
    var history = captor.getValue();
    assertThat(history.getPreviousStatus()).isEqualTo(ApplicantStatus.INTERVIEWED);
    assertThat(history.getNewStatus()).isEqualTo(ApplicantStatus.HIRED);
    assertThat(history.getReason()).isEqualTo("面接で合意");
    assertThat(history.getActorId()).isEqualTo(9L);
    assertThat(history.getStoreId()).isEqualTo(STORE_ID);
    verify(audit)
        .record(
            ACTOR_ID,
            STORE_ID,
            "APPLICANT_DECIDED",
            "APPLICANT",
            "a",
            null,
            null,
            Map.of("status", "INTERVIEWED", "version", "0"),
            Map.of("status", "HIRED", "version", "0"));
  }

  @Test
  void invalidOrStaleDecisionLeavesNoTrace() {
    lock();
    assertThatThrownBy(
            () ->
                service.decide(
                    STORE_ID,
                    "a",
                    0L,
                    new ApplicantCommands.StatusChange(ApplicantStatus.HIRED, "面接なし"),
                    ACTOR_ID))
        .isInstanceOf(ConflictException.class);
    assertThatThrownBy(
            () ->
                service.decide(
                    STORE_ID,
                    "a",
                    3L,
                    new ApplicantCommands.StatusChange(ApplicantStatus.REJECTED, "旧版"),
                    ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    for (var status : List.of(ApplicantStatus.HIRED, ApplicantStatus.REJECTED))
      assertThatThrownBy(
              () ->
                  service.transition(
                      STORE_ID,
                      "a",
                      0L,
                      new ApplicantCommands.StatusChange(status, "通常遷移"),
                      ACTOR_ID))
          .isInstanceOf(ServiceException.class);
    assertThat(applicant.getStatus()).isEqualTo(ApplicantStatus.RECEIVED);
    assertThat(applicant.getEditSequence()).isZero();
    verify(histories, never()).save(any());
    verify(applicants, never()).flush();
    verifyNoInteractions(audit);
  }

  private static final CastCreateCommand CAST =
      new CastCreateCommand(
          "源氏名",
          CastEnrollmentStatus.SUSPENDED,
          LocalDate.of(2026, 11, 1),
          null,
          "紹介",
          20,
          null,
          null,
          null,
          null,
          3);

  @Test
  void enrollmentCreatesCastFromOperatorInputAndAuditsTheLink() {
    lock();
    ReflectionTestUtils.setField(applicant, "status", ApplicantStatus.HIRED);
    var command = ArgumentCaptor.forClass(CastCreateCommand.class);
    var enrollment = CastEnrollment.builder().build();
    enrollment.setId("e1");
    when(casts.create(eq(STORE_ID), command.capture(), eq(ACTOR_ID)))
        .thenReturn(new CastDetail(enrollment, new CastProfile(), null, true));
    var response = service.enroll(STORE_ID, "a", 0L, CAST, ACTOR_ID);
    assertThat(response.enrollmentId()).isEqualTo("e1");
    assertThat(response.status()).isEqualTo(ApplicantStatus.HIRED);
    assertThat(applicant.getModifiedBy()).isEqualTo(9L);
    assertThat(command.getValue()).isEqualTo(CAST);
    verify(histories, never()).save(any());
    verify(audit)
        .record(
            ACTOR_ID,
            STORE_ID,
            "APPLICANT_ENROLLED",
            "APPLICANT",
            "a",
            null,
            null,
            Map.of("enrollment_id", "", "version", "0"),
            Map.of("enrollment_id", "e1", "version", "0"));
  }

  @Test
  void enrollmentRefusesBeforeCreatingAnything() {
    lock();
    assertThatThrownBy(() -> service.enroll(STORE_ID, "a", 0L, CAST, ACTOR_ID))
        .isInstanceOf(ConflictException.class);
    ReflectionTestUtils.setField(applicant, "status", ApplicantStatus.HIRED);
    assertThatThrownBy(() -> service.enroll(STORE_ID, "a", 3L, CAST, ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    applicant.recordEnrollment("existing");
    assertThatThrownBy(() -> service.enroll(STORE_ID, "a", 0L, CAST, ACTOR_ID))
        .isInstanceOf(ConflictException.class);
    verifyNoInteractions(casts, audit);
    verify(applicants, never()).flush();
  }

  @Test
  @DisplayName("古い版は業務上の拒否より先に 412 で止まり、見つからない応募者は版に関わらず 404 になること")
  void staleVersionStopsBeforeBusinessRejectionAndMissingApplicantIsNotFound() {
    lock();
    ReflectionTestUtils.setField(applicant, "status", ApplicantStatus.WITHDRAWN);
    assertThatThrownBy(
            () ->
                service.transition(
                    STORE_ID,
                    "a",
                    3L,
                    new ApplicantCommands.StatusChange(ApplicantStatus.SCREENING, "再開"),
                    ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(
            () ->
                service.transition(
                    STORE_ID,
                    "a",
                    0L,
                    new ApplicantCommands.StatusChange(ApplicantStatus.SCREENING, "再開"),
                    ACTOR_ID))
        .isInstanceOf(ConflictException.class);
    ReflectionTestUtils.setField(applicant, "status", ApplicantStatus.HIRED);
    applicant.recordEnrollment("existing");
    assertThatThrownBy(() -> service.enroll(STORE_ID, "a", 3L, CAST, ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(() -> service.enroll(STORE_ID, "outside", 3L, CAST, ACTOR_ID))
        .isInstanceOf(NotFoundException.class);
    verifyNoInteractions(casts, audit);
  }

  @Test
  void scopeInvisibleReadsAndMutationsFailClosed() {
    assertThatThrownBy(() -> service.get(STORE_ID, "outside"))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> service.history(STORE_ID, "outside", PageRequest.of(0, 20)))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> service.update(STORE_ID, "outside", 0L, intake, ACTOR_ID))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> service.enroll(STORE_ID, "outside", 0L, CAST, ACTOR_ID))
        .isInstanceOf(NotFoundException.class);
    verifyNoInteractions(casts);
    verify(histories, never()).findByStoreIdAndApplicantId(any(), any(), any());
  }

  @Test
  void applicantIsReadOnlyWithinTheGivenStore() {
    // 別店舗の id での呼出を厳格スタブの引数不一致ではなく未検出として観測するため lenient にする。
    lenient().when(applicants.findByIdAndStoreId("a", STORE_ID)).thenReturn(Optional.of(applicant));
    assertThat(service.get(STORE_ID, "a").id()).isEqualTo("a");
    assertThatThrownBy(() -> service.get(STORE_ID + 1, "a")).isInstanceOf(NotFoundException.class);
  }

  @Test
  void auditFailurePropagatesToTheBusinessTransaction() {
    lock();
    doThrow(new IllegalStateException("監査を保存できません"))
        .when(audit)
        .record(anyLong(), eq(STORE_ID), any(), any(), any(), any(), any(), any(), any());
    assertThatThrownBy(() -> service.update(STORE_ID, "a", 0L, intake, ACTOR_ID))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("監査を保存できません");
  }

  @Test
  void historyReadsTheRequestedPageOfTheApplicant() {
    when(applicants.findByIdAndStoreId("a", STORE_ID)).thenReturn(Optional.of(applicant));
    var row =
        ApplicantStatusHistory.builder()
            .applicantId("a")
            .actorId(9L)
            .newStatus(ApplicantStatus.RECEIVED)
            .reason("受付")
            .build();
    row.setId("h");
    var pageable = PageRequest.of(1, 1);
    when(histories.findByStoreIdAndApplicantId(STORE_ID, "a", pageable))
        .thenReturn(new PageImpl<>(List.of(row), pageable, 2));
    var page = service.history(STORE_ID, "a", pageable);
    assertThat(page.getContent()).hasSize(1);
    assertThat(page.getTotalElements()).isEqualTo(2);
  }
}
