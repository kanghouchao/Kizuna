package com.kizuna.medium.application;

import com.kizuna.medium.domain.Medium;
import com.kizuna.medium.domain.MediumRepository;
import com.kizuna.medium.domain.MediumStatus;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.exception.IntegrityViolations;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.user.application.BusinessAudit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MediumService {
  private static final String TARGET = "MEDIUM";
  private final MediumRepository media;
  private final BusinessAudit audit;

  @Transactional(readOnly = true)
  public List<Medium> list(Long storeId, MediumStatus status) {
    return status == null
        ? media.findAllByStoreIdOrderByNameAscIdAsc(storeId)
        : media.findAllByStoreIdAndStatusOrderByNameAscIdAsc(storeId, status);
  }

  @Transactional(readOnly = true)
  public List<Medium> options(Long storeId) {
    return media.findAllByStoreIdAndStatusOrderByNameAscIdAsc(storeId, MediumStatus.ACTIVE);
  }

  @Transactional
  public String create(Long storeId, long actorId, String name) {
    String normalized = Medium.normalizeName(name);
    requireUnique(storeId, normalized);
    var medium = Medium.builder().name(normalized).build();
    medium.setStoreId(storeId);
    flushUnique(() -> media.saveAndFlush(medium));
    audit.record(
        actorId,
        storeId,
        "MEDIUM_CREATED",
        TARGET,
        medium.getId(),
        null,
        null,
        Map.of(),
        snapshot(medium));
    return medium.getId();
  }

  @Transactional
  public Medium rename(Long storeId, long actorId, String id, String name, long version) {
    var medium = find(storeId, id, version);
    String normalized = Medium.normalizeName(name);
    if (normalized.equals(medium.getName())) return medium;
    requireUnique(storeId, normalized);
    var before = snapshot(medium);
    medium.rename(normalized);
    flushUnique(media::flush);
    var after = new HashMap<>(snapshot(medium));
    after.put("redacted_fields_changed", "name");
    audit.record(actorId, storeId, "MEDIUM_RENAMED", TARGET, id, null, null, before, after);
    return medium;
  }

  @Transactional
  public Medium stop(Long storeId, long actorId, String id, long version) {
    var medium = find(storeId, id, version);
    var before = snapshot(medium);
    if (!medium.stop()) return medium;
    media.flush();
    audit.record(
        actorId, storeId, "MEDIUM_STOPPED", TARGET, id, null, null, before, snapshot(medium));
    return medium;
  }

  @Transactional
  public Medium resume(Long storeId, long actorId, String id, long version) {
    var medium = find(storeId, id, version);
    var before = snapshot(medium);
    if (!medium.resume()) return medium;
    media.flush();
    audit.record(
        actorId, storeId, "MEDIUM_RESUMED", TARGET, id, null, null, before, snapshot(medium));
    return medium;
  }

  @Transactional
  public void delete(Long storeId, long actorId, String id, long version) {
    var medium = find(storeId, id, version);
    var before = snapshot(medium);
    media.delete(medium);
    IntegrityViolations.translateOnFailure(
        () -> {
          media.flush();
          return null;
        },
        Map.of(
            DbConstraint.FK_T_ADVERTISING_COSTS_MEDIUM, MediumService::referenced,
            DbConstraint.FK_T_ORDERS_MEDIUM, MediumService::referenced,
            DbConstraint.FK_T_APPLICANTS_MEDIUM, MediumService::referenced));
    audit.record(
        actorId,
        storeId,
        "MEDIUM_DELETED",
        TARGET,
        id,
        null,
        null,
        before,
        Map.of("exists", "false"));
  }

  private Medium find(Long storeId, String id, long version) {
    var medium =
        media
            .findByIdAndStoreId(id, storeId)
            .orElseThrow(() -> new NotFoundException("媒体が見つかりません"));
    medium.requireVersion(version);
    return medium;
  }

  private void requireUnique(Long storeId, String name) {
    if (media.existsByStoreIdAndName(storeId, name)) throw duplicate();
  }

  // 検査と書き込みの間に並行して同名が確定した場合も、同じ 409 に揃える。
  private void flushUnique(Runnable write) {
    IntegrityViolations.translateOnFailure(
        () -> {
          write.run();
          return null;
        },
        Map.of(DbConstraint.UQ_T_MEDIA_STORE_NAME, MediumService::duplicate));
  }

  private static ConflictException referenced() {
    return new ConflictException("記録から参照されている媒体は削除できません。使わない場合は停止してください");
  }

  private static DuplicateValueException duplicate() {
    return new DuplicateValueException("name", "同じ名前の媒体が既に登録されています");
  }

  // 監査には利用者が入力した名前の原文を複製せず、改名は変更項目名だけで残す。
  private static Map<String, String> snapshot(Medium medium) {
    return Map.of(
        "exists",
        "true",
        "status",
        medium.getStatus().name(),
        "version",
        String.valueOf(medium.getVersion()));
  }
}
