package com.kizuna.cast.application;

import com.kizuna.cast.domain.CastEnrollment;
import com.kizuna.cast.domain.CastEnrollmentRepository;
import com.kizuna.cast.domain.CastFieldDefinition;
import com.kizuna.cast.domain.CastFieldDefinitionPatch;
import com.kizuna.cast.domain.CastFieldDefinitionRepository;
import com.kizuna.cast.domain.CastProfile;
import com.kizuna.cast.domain.CastProfileRepository;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.user.application.BusinessAudit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 定義の編集と値の書き込みは同じ店舗行をロックし、削除・再作成による値の再露出を防ぐ。 */
@Service
@RequiredArgsConstructor
public class CastFieldDefinitionService {

  /** 店舗あたりの定義件数上限。 */
  static final int MAX_DEFINITIONS = 20;

  private final CastFieldDefinitionRepository repository;
  private final CastEnrollmentService enrollmentService;
  private final StoreRepository storeRepository;
  private final CastEnrollmentRepository enrollmentRepository;
  private final CastProfileRepository profileRepository;
  private final BusinessAudit audit;

  @Transactional(readOnly = true)
  public List<CastFieldDefinition> list(Long storeId) {
    return repository.findAllByStoreIdOrderByDisplayOrderAsc(storeId);
  }

  @Transactional
  public CastFieldDefinition create(
      Long storeId, CastFieldDefinitionCreateCommand command, long actorId) {
    storeRepository.lockCastFields(storeId);
    if (repository.existsByStoreIdAndKey(storeId, command.key())) {
      throw new DuplicateValueException("key", "このキーは既に登録されています: " + command.key());
    }
    if (repository.countByStoreId(storeId) >= MAX_DEFINITIONS) {
      throw new ConflictException("カスタムフィールド定義は最大" + MAX_DEFINITIONS + "件までです");
    }
    Integer max = repository.findMaxDisplayOrder(storeId);
    int nextOrder = max == null ? 0 : max + 1;
    CastFieldDefinition definition =
        CastFieldDefinition.builder()
            .key(command.key())
            .label(command.label())
            .displayOrder(nextOrder)
            .isPublic(Boolean.TRUE.equals(command.isPublic()))
            .build();
    definition.setStoreId(storeId);
    repository.saveAndFlush(definition);
    audit.record(
        actorId,
        definition.getStoreId(),
        "CAST_FIELD_DEFINITION_CREATED",
        "CAST_FIELD_DEFINITION",
        definition.getId(),
        null,
        null,
        Map.of(),
        snapshot(definition));
    return definition;
  }

  private static Map<String, String> snapshot(CastFieldDefinition definition) {
    return Map.of(
        "exists",
        "true",
        "is_public",
        String.valueOf(definition.getIsPublic()),
        "display_order",
        String.valueOf(definition.getDisplayOrder()),
        "version",
        Objects.toString(definition.getVersion(), ""));
  }

  @Transactional
  public CastFieldDefinition update(
      Long storeId, String id, long version, CastFieldDefinitionPatch patch, long actorId) {
    CastFieldDefinition definition = requireLocked(storeId, id, version);
    var before = snapshot(definition);
    String previousLabel = definition.getLabel();
    definition.apply(patch);
    boolean labelChanged = !Objects.equals(previousLabel, definition.getLabel());
    if (labelChanged || !before.equals(snapshot(definition))) {
      repository.save(definition);
      repository.flush();
      var after = new HashMap<>(snapshot(definition));
      if (labelChanged) after.put("redacted_fields_changed", "label");
      audit.record(
          actorId,
          definition.getStoreId(),
          "CAST_FIELD_DEFINITION_UPDATED",
          "CAST_FIELD_DEFINITION",
          id,
          null,
          null,
          before,
          after);
    }
    return definition;
  }

  @Transactional
  public void delete(Long storeId, String id, long version, long actorId) {
    CastFieldDefinition definition = requireLocked(storeId, id, version);
    var before = snapshot(definition);
    String key = definition.getKey();
    var lockedEnrollments = enrollmentRepository.findAllByStoreIdForUpdate(storeId);
    var affectedEnrollments =
        lockedEnrollments.stream()
            .filter(enrollment -> enrollment.getCustomFields().containsKey(key))
            .toList();
    var enrollmentBefore = new HashMap<String, Map<String, String>>();
    affectedEnrollments.forEach(
        enrollment -> enrollmentBefore.put(enrollment.getId(), snapshot(enrollment)));
    var savedSnapshots = enrollmentService.removeInternalField(affectedEnrollments, key, actorId);
    var affectedProfiles =
        profileRepository.findAllByStoreIdForUpdate(storeId).stream()
            .filter(profile -> profile.getCustomFields().containsKey(key))
            .toList();
    var profileBefore = new HashMap<String, Map<String, String>>();
    affectedProfiles.forEach(
        profile -> {
          profileBefore.put(profile.getId(), snapshot(profile));
          profile.removeCustomField(key);
        });
    var profileOwners =
        affectedProfiles.stream().map(CastProfile::getEnrollmentId).collect(Collectors.toSet());
    lockedEnrollments.stream()
        .filter(enrollment -> profileOwners.contains(enrollment.getId()))
        .forEach(CastEnrollment::noteProfileChanged);
    repository.delete(definition);
    repository.flush();
    audit.record(
        actorId,
        definition.getStoreId(),
        "CAST_FIELD_DEFINITION_DELETED",
        "CAST_FIELD_DEFINITION",
        id,
        null,
        null,
        before,
        Map.of("exists", "false"));
    var snapshotIds = new HashMap<String, String>();
    savedSnapshots.forEach(saved -> snapshotIds.put(saved.getEnrollmentId(), saved.getId()));
    for (CastEnrollment enrollment : affectedEnrollments) {
      var after = new HashMap<>(snapshot(enrollment));
      after.put("snapshot_id", snapshotIds.get(enrollment.getId()));
      after.put("redacted_fields_changed", "internal_custom_fields");
      audit.record(
          actorId,
          enrollment.getStoreId(),
          "CAST_INTERNAL_FIELD_REMOVED",
          "CAST_ENROLLMENT",
          enrollment.getId(),
          "CAST_FIELD_DEFINITION",
          id,
          enrollmentBefore.get(enrollment.getId()),
          after);
    }
    for (CastProfile profile : affectedProfiles) {
      var after = new HashMap<>(snapshot(profile));
      after.put("redacted_fields_changed", "public_custom_fields");
      audit.record(
          actorId,
          profile.getStoreId(),
          "CAST_PROFILE_FIELD_REMOVED",
          "CAST_PROFILE",
          profile.getId(),
          "CAST_FIELD_DEFINITION",
          id,
          profileBefore.get(profile.getId()),
          after);
    }
  }

  private CastFieldDefinition requireLocked(Long storeId, String id, long version) {
    storeRepository.lockCastFields(storeId);
    CastFieldDefinition definition =
        repository
            .findByIdAndStoreId(id, storeId)
            .orElseThrow(() -> new NotFoundException("カスタムフィールド定義が見つかりません"));
    definition.requireVersion(version);
    return definition;
  }

  private static Map<String, String> snapshot(CastEnrollment enrollment) {
    return Map.of("exists", "true", "version", Objects.toString(enrollment.getVersion(), ""));
  }

  private static Map<String, String> snapshot(CastProfile profile) {
    return Map.of(
        "exists",
        "true",
        "enrollment_id",
        profile.getEnrollmentId(),
        "version",
        Objects.toString(profile.getVersion(), ""));
  }
}
