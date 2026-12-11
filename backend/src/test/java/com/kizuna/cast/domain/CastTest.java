package com.kizuna.cast.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import java.time.OffsetDateTime;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class CastTest {
  @Test
  void enrollmentCannotRelink() {
    CastEnrollment enrollment = CastEnrollment.builder().build();
    enrollment.linkCast(1L);
    assertThat(enrollment.getCastId()).isEqualTo(1L);
    assertThatThrownBy(() -> enrollment.linkCast(2L))
        .isInstanceOf(CastInvitationStateException.class);
  }

  @Test
  void withdrawnIsTerminal() {
    CastEnrollment enrollment =
        CastEnrollment.builder().status(CastEnrollmentStatus.WITHDRAWN).build();
    assertThatThrownBy(enrollment::resume).isInstanceOf(ServiceException.class);
  }

  @Test
  @DisplayName("退店は時刻を記録し、繰り返すと 409 で拒むこと")
  void withdrawalRecordsItsTimeAndCannotBeRepeated() {
    CastEnrollment enrollment = CastEnrollment.builder().build();
    OffsetDateTime now = OffsetDateTime.parse("2026-09-10T12:00:00+09:00");
    enrollment.withdraw(now);
    assertThat(enrollment.getStatus()).isEqualTo(CastEnrollmentStatus.WITHDRAWN);
    assertThat(enrollment.getEndedAt()).isEqualTo(now);
    assertThatThrownBy(() -> enrollment.withdraw(now.plusHours(1)))
        .isInstanceOf(ConflictException.class);
    assertThat(enrollment.getEndedAt()).isEqualTo(now);
  }

  @Test
  @DisplayName("既にその状態への停止・再開は何も変えずに偽を返し、退店後の停止・再開は拒むこと")
  void suspensionAndResumptionAreNoOpsWhenAlreadyInStateAndRejectedAfterWithdrawal() {
    CastEnrollment enrollment = CastEnrollment.builder().build();
    assertThat(enrollment.resume()).isFalse();
    assertThat(enrollment.getStatus()).isEqualTo(CastEnrollmentStatus.ENROLLED);
    assertThat(enrollment.suspend()).isTrue();
    assertThat(enrollment.getStatus()).isEqualTo(CastEnrollmentStatus.SUSPENDED);
    assertThat(enrollment.suspend()).isFalse();
    assertThat(enrollment.getStatus()).isEqualTo(CastEnrollmentStatus.SUSPENDED);
    assertThat(enrollment.resume()).isTrue();
    assertThat(enrollment.getStatus()).isEqualTo(CastEnrollmentStatus.ENROLLED);
    enrollment.suspend();
    enrollment.withdraw(OffsetDateTime.now());
    assertThatThrownBy(enrollment::suspend).isInstanceOf(ServiceException.class);
    assertThatThrownBy(enrollment::resume).isInstanceOf(ServiceException.class);
  }

  @Test
  @DisplayName("在籍の版が見た版と違えば 412 の例外を投げること")
  void enrollmentVersionMismatchIsPreconditionFailed() {
    CastEnrollment enrollment = CastEnrollment.builder().build();
    ReflectionTestUtils.setField(enrollment, "version", 3L);
    enrollment.requireVersion(3L);
    assertThatThrownBy(() -> enrollment.requireVersion(2L))
        .isInstanceOf(PreconditionFailedException.class);
  }

  @Test
  @DisplayName("項目定義の版が見た版と違えば 412 の例外を投げること")
  void fieldDefinitionVersionMismatchIsPreconditionFailed() {
    CastFieldDefinition definition = CastFieldDefinition.builder().build();
    ReflectionTestUtils.setField(definition, "version", 1L);
    definition.requireVersion(1L);
    assertThatThrownBy(() -> definition.requireVersion(0L))
        .isInstanceOf(PreconditionFailedException.class);
  }

  @Test
  void publicationIsIndependentOfEnrollment() {
    CastProfile profile = CastProfile.builder().name("花").build();
    assertThat(profile.getPublicationStatus()).isEqualTo(CastPublicationStatus.UNPUBLISHED);
    profile.changePublication(CastPublicationStatus.PUBLISHED);
    assertThat(profile.getPublicationStatus()).isEqualTo(CastPublicationStatus.PUBLISHED);
    profile.changePublication(CastPublicationStatus.UNPUBLISHED);
    assertThat(profile.getPublicationStatus()).isEqualTo(CastPublicationStatus.UNPUBLISHED);
  }

  @Test
  void internalValuesAreReplacedAndRemovable() {
    CastEnrollment enrollment = CastEnrollment.builder().build();
    enrollment.replaceCustomFields(Map.of("memo", "旧"));
    enrollment.replaceCustomFields(Map.of("contract", "新"));
    assertThat(enrollment.getCustomFields()).containsExactlyEntriesOf(Map.of("contract", "新"));
    enrollment.removeCustomField("contract");
    assertThat(enrollment.getCustomFields()).isEmpty();
  }
}
