package com.kizuna.survey.domain;

import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.StoreScopedEntity;
import com.kizuna.survey.domain.SurveyValues.RevisionStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "t_survey_revisions")
@Getter
@Builder(access = AccessLevel.PRIVATE)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SurveyRevision extends StoreScopedEntity {

  @Column(nullable = false, updatable = false, length = 64)
  private String surveyId;

  @Column(nullable = false, updatable = false)
  private Integer revisionNumber;

  @Column(updatable = false, length = 64)
  private String basedOnRevisionId;

  @Column(nullable = false, length = 120)
  private String title;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false, columnDefinition = "jsonb")
  private List<SurveyDefinition.Question> questions;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private RevisionStatus status;

  @Column(nullable = false, updatable = false)
  private Long recordedBy;

  @Column(nullable = false, updatable = false, length = 255)
  private String recorderName;

  private OffsetDateTime openedAt;
  private OffsetDateTime closedAt;

  public static SurveyRevision draft(
      SurveySeries survey,
      int number,
      String basedOn,
      SurveyDefinition definition,
      Long actor,
      String name) {
    var revision =
        builder()
            .surveyId(survey.getId())
            .revisionNumber(number)
            .basedOnRevisionId(basedOn)
            .title(definition.title())
            .questions(definition.questions())
            .status(RevisionStatus.DRAFT)
            .recordedBy(actor)
            .recorderName(name)
            .build();
    revision.setStoreId(survey.getStoreId());
    return revision;
  }

  /** 要求の URL が指すこの設問版の版（If-Match）を照合する。 */
  public void requireVersion(Long expected) {
    if (!getVersion().equals(expected))
      throw new PreconditionFailedException("設問版が他の操作で更新されています。最新の状態を取得してやり直してください");
  }

  /** 回答の受付は設問版の下への追加なので、本文で送られた設問版の版は前提の版として照合する。 */
  public void requireReceivingVersion(Long expected) {
    if (!getVersion().equals(expected))
      throw new ConflictException(
          "回答を受け付ける設問版が更新されています。設問版を確認し直してください", Map.of("revision_version", "設問版を確認し直してください"));
  }

  public void replace(SurveyDefinition definition) {
    require(RevisionStatus.DRAFT);
    title = definition.title();
    questions = definition.questions();
    touch();
  }

  public void open(OffsetDateTime now) {
    require(RevisionStatus.DRAFT);
    status = RevisionStatus.OPEN;
    openedAt = now;
  }

  public void close(OffsetDateTime now) {
    if (status == RevisionStatus.CLOSED) throw new ConflictException("この設問版は既に終了しています");
    status = RevisionStatus.CLOSED;
    closedAt = now;
  }

  public void require(RevisionStatus expected) {
    if (status != expected) throw new ConflictException("設問版の状態が変わっています。最新の内容を確認してください");
  }
}
