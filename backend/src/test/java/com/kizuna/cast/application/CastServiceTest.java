package com.kizuna.cast.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.kizuna.cast.domain.ApplicantReferenceCheck;
import com.kizuna.cast.domain.AttendanceReferenceCheck;
import com.kizuna.cast.domain.CastEnrollment;
import com.kizuna.cast.domain.CastEnrollmentRepository;
import com.kizuna.cast.domain.CastEnrollmentSnapshotRepository;
import com.kizuna.cast.domain.CastEnrollmentStatus;
import com.kizuna.cast.domain.CastEnrollmentStatusHistory;
import com.kizuna.cast.domain.CastEnrollmentStatusHistoryRepository;
import com.kizuna.cast.domain.CastFieldDefinition;
import com.kizuna.cast.domain.CastFieldDefinitionRepository;
import com.kizuna.cast.domain.CastManagementView;
import com.kizuna.cast.domain.CastProfile;
import com.kizuna.cast.domain.CastProfilePatch;
import com.kizuna.cast.domain.CastProfileRepository;
import com.kizuna.cast.domain.CastPublicationStatus;
import com.kizuna.cast.domain.OrderReferenceCheck;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.user.application.BusinessAudit;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class CastServiceTest {
  private static final Long STORE_ID = 1L;
  private static final long VERSION = 4L;

  @Mock CastEnrollmentRepository enrollments;
  @Mock CastProfileRepository profiles;
  @Mock CastInvitationService invitations;
  @Mock CastFieldDefinitionRepository definitions;
  @Mock AttendanceReferenceCheck attendance;
  @Mock OrderReferenceCheck orders;
  @Mock ApplicantReferenceCheck applicantReferences;
  @Mock StoreRepository stores;
  @Mock CastEnrollmentStatusHistoryRepository histories;
  @Mock CastEnrollmentSnapshotRepository snapshots;
  @Mock BusinessAudit audit;
  CastService service;

  @BeforeEach
  void setup() {
    service =
        new CastService(
            enrollments,
            new CastEnrollmentService(enrollments, histories, snapshots, stores, audit),
            profiles,
            stores,
            invitations,
            definitions,
            attendance,
            orders,
            applicantReferences,
            audit);
  }

  private void existing() {
    CastEnrollment enrollment = enrollment(CastEnrollment.builder().build());
    when(enrollments.findByIdAndStoreIdForUpdate("e1", STORE_ID))
        .thenReturn(Optional.of(enrollment));
    when(profiles.findByEnrollmentIdAndStoreId("e1", STORE_ID))
        .thenReturn(Optional.of(CastProfile.builder().name("花").enrollmentId("e1").build()));
  }

  private static CastEnrollment enrollment(CastEnrollment enrollment) {
    enrollment.setId("e1");
    enrollment.setStoreId(STORE_ID);
    ReflectionTestUtils.setField(enrollment, "version", VERSION);
    return enrollment;
  }

  private static CastUpdateCommand customFields(Map<String, String> values) {
    return new CastUpdateCommand(
        new CastProfilePatch(null, null, null, null, null, null, null, null, null), values);
  }

  private static Map<String, String> combined(CastDetail detail) {
    Map<String, String> values = new HashMap<>(detail.enrollment().getCustomFields());
    values.putAll(detail.profile().getCustomFields());
    return values;
  }

  @Test
  void createIsUnpublished() {
    when(enrollments.save(any()))
        .thenAnswer(
            inv -> {
              CastEnrollment e = inv.getArgument(0);
              e.setId("e1");
              return e;
            });
    when(profiles.save(any())).thenAnswer(inv -> inv.getArgument(0));
    var command =
        new CastCreateCommand(
            "花", null, LocalDate.of(2026, 1, 1), null, null, null, null, null, null, null, null);
    var created = service.create(STORE_ID, command, 1L);
    assertThat(created.enrollment().getId()).isEqualTo("e1");
    assertThat(created.deletable()).isTrue();
    var savedEnrollment = ArgumentCaptor.forClass(CastEnrollment.class);
    verify(enrollments).save(savedEnrollment.capture());
    assertThat(savedEnrollment.getValue().getStartedOn()).isEqualTo(LocalDate.of(2026, 1, 1));
    assertThat(savedEnrollment.getValue().getStatus()).isEqualTo(CastEnrollmentStatus.ENROLLED);
    var savedProfile = ArgumentCaptor.forClass(CastProfile.class);
    verify(profiles).save(savedProfile.capture());
    assertThat(savedProfile.getValue().getName()).isEqualTo("花");
    assertThat(savedProfile.getValue().getEnrollmentId()).isEqualTo("e1");
    assertThat(savedProfile.getValue().getPublicationStatus())
        .isEqualTo(CastPublicationStatus.UNPUBLISHED);
    assertThat(savedProfile.getValue().getDisplayOrder()).isZero();
    var savedHistory = ArgumentCaptor.forClass(CastEnrollmentStatusHistory.class);
    verify(histories).save(savedHistory.capture());
    assertThat(
            List.of(
                savedEnrollment.getValue().getStoreId(),
                savedProfile.getValue().getStoreId(),
                savedHistory.getValue().getStoreId()))
        .containsOnly(STORE_ID);
  }

  @Test
  void updateSplitsValuesAndReturnsCombinedManagementView() {
    existing();
    when(definitions.findAllByStoreIdOrderByDisplayOrderAsc(STORE_ID))
        .thenReturn(
            List.of(
                CastFieldDefinition.builder().key("memo").isPublic(false).build(),
                CastFieldDefinition.builder().key("hobby").isPublic(true).build()));
    var values = Map.of("memo", "内部", "hobby", "読書");
    assertThat(combined(service.update(STORE_ID, "e1", VERSION, customFields(values), 1L)))
        .containsExactlyInAnyOrderEntriesOf(values);
    assertThat(
            enrollments.findByIdAndStoreIdForUpdate("e1", STORE_ID).orElseThrow().getCustomFields())
        .containsOnlyKeys("memo");
    assertThat(
            profiles.findByEnrollmentIdAndStoreId("e1", STORE_ID).orElseThrow().getCustomFields())
        .containsOnlyKeys("hobby");
    assertThat(combined(service.update(STORE_ID, "e1", VERSION, customFields(Map.of()), 1L)))
        .isEmpty();
  }

  @Test
  void unknownFieldIsRejected() {
    existing();
    var command = customFields(Map.of("unknown", "値"));
    assertThatThrownBy(() -> service.update(STORE_ID, "e1", VERSION, command, 1L))
        .isInstanceOf(ServiceException.class);
  }

  @Test
  void longValueIsRejected() {
    existing();
    when(definitions.findAllByStoreIdOrderByDisplayOrderAsc(STORE_ID))
        .thenReturn(List.of(CastFieldDefinition.builder().key("memo").isPublic(false).build()));
    var command = customFields(Map.of("memo", "x".repeat(501)));
    assertThatThrownBy(() -> service.update(STORE_ID, "e1", VERSION, command, 1L))
        .isInstanceOf(ServiceException.class);
  }

  @Test
  void publicationChanges() {
    existing();
    assertThat(
            service
                .changePublication(STORE_ID, "e1", VERSION, CastPublicationStatus.PUBLISHED, 1L)
                .publicationStatus())
        .isEqualTo(CastPublicationStatus.PUBLISHED);
  }

  @Test
  @DisplayName("見た版と在籍の版が違えば、更新・公開切替・削除は中身を見る前に 412 で止まること")
  void staleVersionIsRejectedBeforeAnyBusinessCheck() {
    when(enrollments.findByIdAndStoreIdForUpdate("e1", STORE_ID))
        .thenReturn(Optional.of(enrollment(CastEnrollment.builder().castId(9L).build())));
    var unknown = customFields(Map.of("unknown", "値"));
    assertThatThrownBy(() -> service.update(STORE_ID, "e1", VERSION - 1, unknown, 1L))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(
            () ->
                service.changePublication(
                    STORE_ID, "e1", VERSION - 1, CastPublicationStatus.PUBLISHED, 1L))
        .isInstanceOf(PreconditionFailedException.class);
    // 本人紐づけ済みは削除の 409 だが、版の照合が先に立つ
    assertThatThrownBy(() -> service.delete(STORE_ID, "e1", VERSION - 1, 1L))
        .isInstanceOf(PreconditionFailedException.class);
    verify(profiles, never()).findByEnrollmentIdAndStoreId(any(), any());
    verifyNoInteractions(definitions, attendance, audit);
  }

  @Test
  @DisplayName("在籍が無ければ版を見る前に 404 になること")
  void missingEnrollmentIsNotFoundBeforeVersion() {
    assertThatThrownBy(() -> service.update(STORE_ID, "e1", VERSION, customFields(null), 1L))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(
            () ->
                service.changePublication(
                    STORE_ID, "e1", VERSION, CastPublicationStatus.PUBLISHED, 1L))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> service.delete(STORE_ID, "e1", VERSION, 1L))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void missingIs404() {
    assertThatThrownBy(() -> service.get(STORE_ID, "missing"))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void listPageEndsInEnrollmentIdAfterAliasedCallerSort() {
    var captor = ArgumentCaptor.forClass(Pageable.class);
    when(profiles.search(eq(STORE_ID), any(), captor.capture())).thenReturn(Page.empty());

    service.list(
        STORE_ID,
        null,
        PageRequest.of(
            0,
            20,
            Sort.by(
                Sort.Order.asc(CastProfile::getName), Sort.Order.asc(CastEnrollment::getStatus))));

    assertThat(captor.getValue().getSort())
        .containsExactly(
            Sort.Order.asc("p.name"), Sort.Order.asc("e.status"), Sort.Order.asc("e.id"));
  }

  @Test
  void listResolvesReferencesOnceForTheWholePage() {
    var views =
        List.of("free", "order", "attendance").stream()
            .map(
                id -> {
                  var enrollment = CastEnrollment.builder().build();
                  enrollment.setId(id);
                  return new CastManagementView(enrollment, CastProfile.builder().name(id).build());
                })
            .toList();
    when(profiles.search(eq(STORE_ID), any(), any())).thenReturn(new PageImpl<>(views));
    when(orders.findReferencedCastIds(any())).thenReturn(Set.of("order"));
    when(attendance.findReferencedCastIds(any())).thenReturn(Set.of("attendance"));
    var response = service.list(STORE_ID, null, PageRequest.of(0, 20));
    assertThat(response.getContent())
        .extracting(CastDetail::deletable)
        .containsExactly(true, false, false);
    verify(orders).findReferencedCastIds(Set.of("free", "order", "attendance"));
    verify(attendance).findReferencedCastIds(Set.of("free", "order", "attendance"));
  }

  @Test
  void updateReturnsReferenceAwareDeletability() {
    existing();
    when(orders.findReferencedCastIds(Set.of("e1"))).thenReturn(Set.of("e1"));
    assertThat(service.update(STORE_ID, "e1", VERSION, customFields(null), 1L).deletable())
        .isFalse();
  }

  @Test
  void attendancePreventsDeletion() {
    when(enrollments.findByIdAndStoreIdForUpdate("e1", STORE_ID))
        .thenReturn(Optional.of(enrollment(CastEnrollment.builder().build())));
    when(attendance.findReferencedCastIds(List.of("e1"))).thenReturn(Set.of("e1"));
    assertThatThrownBy(() -> service.delete(STORE_ID, "e1", VERSION, 1L))
        .isInstanceOf(ConflictException.class);
  }
}
