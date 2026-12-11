package com.kizuna.cast.domain;

import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.persistence.StoreScopedEntity;
import io.hypersistence.utils.hibernate.type.json.JsonBinaryType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Type;

@Entity
@Table(name = "t_cast_enrollments")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CastEnrollment extends StoreScopedEntity {
  @Column(name = "cast_id")
  private Long castId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  @Builder.Default
  private CastEnrollmentStatus status = CastEnrollmentStatus.ENROLLED;

  /** 入店日。再入店は新しい在籍行なので、在籍区間ごとに持つ。 */
  @Column(name = "started_on", nullable = false, updatable = false)
  private LocalDate startedOn;

  @Column(name = "ended_at")
  private OffsetDateTime endedAt;

  @Type(JsonBinaryType.class)
  @Column(name = "custom_fields", columnDefinition = "jsonb", nullable = false)
  @Builder.Default
  private Map<String, String> customFields = new HashMap<>();

  public void linkCast(Long castId) {
    if (this.castId != null) throw new CastInvitationStateException("この在籍には既に本人が紐づいています");
    this.castId = Objects.requireNonNull(castId);
  }

  /** 在籍とプロフィールを一つの対象として見せるので、この版が両方の版を代表する。 */
  public void requireVersion(long expected) {
    if (!getVersion().equals(expected))
      throw new PreconditionFailedException("キャストが他の操作で更新されています。最新の状態を取得してやり直してください");
  }

  /** プロフィールだけの変更でも在籍の版を進め、古い画面からの書き込みを 412 で止める。 */
  public void noteProfileChanged() {
    touch();
  }

  /** 停止と再開は状態の指定だけを持つ操作なので、既にその状態なら成功として何も変えない。戻り値は状態が変わったか。 */
  public boolean suspend() {
    if (status == CastEnrollmentStatus.SUSPENDED) return false;
    if (status != CastEnrollmentStatus.ENROLLED) throw new ServiceException("在籍中のキャストのみ停止できます");
    status = CastEnrollmentStatus.SUSPENDED;
    return true;
  }

  public boolean resume() {
    if (status == CastEnrollmentStatus.ENROLLED) return false;
    if (status != CastEnrollmentStatus.SUSPENDED) throw new ServiceException("在籍停止中のキャストのみ再開できます");
    status = CastEnrollmentStatus.ENROLLED;
    return true;
  }

  public boolean isMembershipActive() {
    return status != CastEnrollmentStatus.WITHDRAWN;
  }

  public boolean isDeletable() {
    return castId == null && isMembershipActive();
  }

  /** 退店は取り消せない遷移なので、繰り返しを成功にせず拒む。 */
  public void withdraw(OffsetDateTime now) {
    if (status == CastEnrollmentStatus.WITHDRAWN) throw new ConflictException("既に退店済みです");
    status = CastEnrollmentStatus.WITHDRAWN;
    endedAt = Objects.requireNonNull(now);
  }

  public void replaceCustomFields(Map<String, String> values) {
    this.customFields = new HashMap<>(values);
  }

  public void removeCustomField(String key) {
    customFields.remove(key);
  }
}
