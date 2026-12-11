package com.kizuna.cast.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.kizuna.cast.domain.CastEnrollment;
import com.kizuna.cast.domain.CastEnrollmentRepository;
import com.kizuna.cast.domain.CastEnrollmentSnapshot;
import com.kizuna.cast.domain.CastEnrollmentSnapshotRepository;
import com.kizuna.cast.domain.CastEnrollmentStatus;
import com.kizuna.cast.domain.CastEnrollmentStatusHistoryRepository;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.user.application.BusinessAudit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class CastEnrollmentServiceTest {
  @Mock CastEnrollmentRepository enrollments;
  @Mock CastEnrollmentSnapshotRepository snapshots;
  @Mock CastEnrollmentStatusHistoryRepository histories;
  @Mock StoreRepository stores;
  @Mock BusinessAudit audit;
  @InjectMocks CastEnrollmentService service;

  @Test
  void fieldRemovalRecordsActorAndPreservesEveryFullPreviousMap() {
    var first =
        CastEnrollment.builder()
            .customFields(new HashMap<>(Map.of("memo", "一", "other", "保持")))
            .build();
    var second = CastEnrollment.builder().customFields(new HashMap<>(Map.of("memo", "二"))).build();
    var untouched = CastEnrollment.builder().customFields(Map.of("other", "対象外")).build();
    service.removeInternalField(List.of(first, second, untouched), "memo", 42L);

    var captured = ArgumentCaptor.forClass(CastEnrollmentSnapshot.class);
    verify(snapshots, times(2)).save(captured.capture());
    assertThat(captured.getAllValues())
        .allSatisfy(snapshot -> assertThat(snapshot.getActorId()).isEqualTo(42L));
    assertThat(captured.getAllValues())
        .extracting(CastEnrollmentSnapshot::getCustomFields)
        .containsExactly(Map.of("memo", "一", "other", "保持"), Map.of("memo", "二"));
    assertThat(first.getCustomFields()).containsExactlyEntriesOf(Map.of("other", "保持"));
    assertThat(second.getCustomFields()).isEmpty();
    assertThat(untouched.getCustomFields()).containsExactlyEntriesOf(Map.of("other", "対象外"));
  }

  @Test
  void fieldRemovalWithoutValuesDoesNotSaveSnapshots() {
    service.removeInternalField(List.of(CastEnrollment.builder().build()), "missing", 42L);
    verifyNoInteractions(snapshots);
  }

  private CastEnrollment stored(CastEnrollmentStatus status) {
    var enrollment = CastEnrollment.builder().status(status).build();
    enrollment.setId("e1");
    enrollment.setStoreId(1L);
    ReflectionTestUtils.setField(enrollment, "version", 3L);
    when(enrollments.findByIdAndStoreIdForUpdate("e1", 1L)).thenReturn(Optional.of(enrollment));
    return enrollment;
  }

  @Test
  @DisplayName("在籍が無ければ 404、版が古ければ状態を見る前に 412 になること")
  void missingIsNotFoundAndStaleVersionWinsOverStateRejection() {
    assertThatThrownBy(() -> service.suspend(1L, "e1", 3L, 42L))
        .isInstanceOf(NotFoundException.class);
    stored(CastEnrollmentStatus.WITHDRAWN);
    assertThatThrownBy(() -> service.suspend(1L, "e1", 2L, 42L))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(() -> service.resume(1L, "e1", 2L, 42L))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(() -> service.withdraw(1L, "e1", 2L, 42L))
        .isInstanceOf(PreconditionFailedException.class);
    verifyNoInteractions(histories, audit);
  }

  @Test
  @DisplayName("既にその状態への停止・再開は現在の状態を返し、履歴も監査も残さないこと")
  void repeatedSuspensionAndResumptionChangeNothing() {
    var suspended = stored(CastEnrollmentStatus.SUSPENDED);
    assertThat(service.suspend(1L, "e1", 3L, 42L)).isSameAs(suspended);
    assertThat(suspended.getStatus()).isEqualTo(CastEnrollmentStatus.SUSPENDED);
    var enrolled = stored(CastEnrollmentStatus.ENROLLED);
    assertThat(service.resume(1L, "e1", 3L, 42L)).isSameAs(enrolled);
    assertThat(enrolled.getStatus()).isEqualTo(CastEnrollmentStatus.ENROLLED);
    verifyNoInteractions(histories, audit);
  }

  @Test
  @DisplayName("退店済みへの退店は 409、停止・再開は従来どおり 400 で拒むこと")
  void withdrawnEnrollmentRejectsRepeatedWithdrawalAsConflict() {
    stored(CastEnrollmentStatus.WITHDRAWN);
    assertThatThrownBy(() -> service.withdraw(1L, "e1", 3L, 42L))
        .isInstanceOf(ConflictException.class);
    assertThatThrownBy(() -> service.suspend(1L, "e1", 3L, 42L))
        .isInstanceOf(ServiceException.class);
    assertThatThrownBy(() -> service.resume(1L, "e1", 3L, 42L))
        .isInstanceOf(ServiceException.class);
    verifyNoInteractions(histories, audit);
  }
}
