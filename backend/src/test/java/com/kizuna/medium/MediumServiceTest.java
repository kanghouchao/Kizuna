package com.kizuna.medium;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.kizuna.medium.application.MediumService;
import com.kizuna.medium.domain.Medium;
import com.kizuna.medium.domain.MediumRepository;
import com.kizuna.medium.domain.MediumStatus;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.user.application.BusinessAudit;
import java.util.List;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

class MediumServiceTest {
  private static final String DUPLICATE = "同じ名前の媒体が既に登録されています";
  MediumRepository media = mock(MediumRepository.class);
  BusinessAudit audit = mock(BusinessAudit.class);
  MediumService service = new MediumService(media, audit);

  @Test
  void deletingAReferencedMediumIsAConflictAndIsNotAudited() {
    var medium = Medium.builder().name("参照あり").build();
    ReflectionTestUtils.setField(medium, "version", 0L);
    when(media.findByIdAndStoreId("m1", 7L)).thenReturn(Optional.of(medium));
    doThrow(
            new DataIntegrityViolationException(
                "fk",
                new ConstraintViolationException("fk", null, "fk_t_advertising_costs_medium")))
        .when(media)
        .flush();

    assertThatThrownBy(() -> service.delete(7L, 9L, "m1", 0L))
        .isInstanceOf(ConflictException.class)
        .hasMessage("記録から参照されている媒体は削除できません。使わない場合は停止してください");
    verifyNoInteractions(audit);
  }

  @Test
  void aNameAlreadyInTheStoreIsADuplicateOfTheNameFieldOnCreateAndRename() {
    when(media.existsByStoreIdAndName(7L, "使用中")).thenReturn(true);
    when(media.findByIdAndStoreId("m1", 7L))
        .thenReturn(Optional.of(medium(MediumStatus.ACTIVE, 0L)));

    for (ThrowingCallable call :
        List.<ThrowingCallable>of(
            () -> service.create(7L, 9L, " 使用中 "), () -> service.rename(7L, 9L, "m1", "使用中", 0L))) {
      assertThatThrownBy(call)
          .isInstanceOfSatisfying(
              DuplicateValueException.class,
              e -> assertThat(e.details()).containsExactly(entry("name", DUPLICATE)))
          .hasMessage(DUPLICATE);
    }
    verify(media, never()).saveAndFlush(any());
    verify(media, never()).flush();
    verifyNoInteractions(audit);
  }

  @Test
  void aNameLosingTheUniqueConstraintIsTheSameDuplicateOnCreateAndRename() {
    var violation =
        new DataIntegrityViolationException(
            "uq", new ConstraintViolationException("uq", null, "uq_t_media_store_name"));
    when(media.saveAndFlush(any())).thenThrow(violation);
    doThrow(violation).when(media).flush();
    when(media.findByIdAndStoreId("m1", 7L))
        .thenReturn(Optional.of(medium(MediumStatus.ACTIVE, 0L)));

    for (ThrowingCallable call :
        List.<ThrowingCallable>of(
            () -> service.create(7L, 9L, "同時"), () -> service.rename(7L, 9L, "m1", "同時", 0L))) {
      assertThatThrownBy(call)
          .isInstanceOfSatisfying(
              DuplicateValueException.class,
              e -> assertThat(e.details()).containsExactly(entry("name", DUPLICATE)));
    }
    verifyNoInteractions(audit);
  }

  @Test
  void staleVersionFailsThePreconditionForEveryChangeWithoutWriting() {
    var medium = medium(MediumStatus.ACTIVE, 3L);
    when(media.findByIdAndStoreId("m1", 7L)).thenReturn(Optional.of(medium));

    assertThatThrownBy(() -> service.rename(7L, 9L, "m1", "新名", 2L))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(() -> service.stop(7L, 9L, "m1", 2L))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(() -> service.resume(7L, 9L, "m1", 2L))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(() -> service.delete(7L, 9L, "m1", 2L))
        .isInstanceOf(PreconditionFailedException.class);
    verify(media, never()).flush();
    verify(media, never()).delete(any());
    verifyNoInteractions(audit);
  }

  @Test
  void staleVersionFailsThePreconditionEvenWhenAlreadyInTheRequestedState() {
    when(media.findByIdAndStoreId("m1", 7L))
        .thenReturn(Optional.of(medium(MediumStatus.STOPPED, 3L)));
    assertThatThrownBy(() -> service.stop(7L, 9L, "m1", 2L))
        .isInstanceOf(PreconditionFailedException.class);

    when(media.findByIdAndStoreId("m2", 7L))
        .thenReturn(Optional.of(medium(MediumStatus.ACTIVE, 3L)));
    assertThatThrownBy(() -> service.resume(7L, 9L, "m2", 2L))
        .isInstanceOf(PreconditionFailedException.class);
  }

  @Test
  void stoppingAStoppedOrResumingAnActiveMediumReturnsItWithoutWritingOrAuditing() {
    var stopped = medium(MediumStatus.STOPPED, 3L);
    var active = medium(MediumStatus.ACTIVE, 4L);
    when(media.findByIdAndStoreId("m1", 7L)).thenReturn(Optional.of(stopped));
    when(media.findByIdAndStoreId("m2", 7L)).thenReturn(Optional.of(active));

    assertThat(service.stop(7L, 9L, "m1", 3L))
        .isSameAs(stopped)
        .returns(MediumStatus.STOPPED, Medium::getStatus);
    assertThat(service.resume(7L, 9L, "m2", 4L))
        .isSameAs(active)
        .returns(MediumStatus.ACTIVE, Medium::getStatus);
    verify(media, never()).flush();
    verifyNoInteractions(audit);
  }

  private static Medium medium(MediumStatus status, long version) {
    var medium = Medium.builder().name("ヘブン").build();
    ReflectionTestUtils.setField(medium, "status", status);
    ReflectionTestUtils.setField(medium, "version", version);
    return medium;
  }
}
