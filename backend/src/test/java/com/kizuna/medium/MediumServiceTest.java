package com.kizuna.medium;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.user.application.BusinessAudit;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

class MediumServiceTest {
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
