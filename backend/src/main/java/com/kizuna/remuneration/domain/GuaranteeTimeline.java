package com.kizuna.remuneration.domain;

import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.StoreScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "t_guarantee_timelines")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GuaranteeTimeline extends StoreScopedEntity {

  @Column(nullable = false, updatable = false)
  private Long personId;

  @Column(nullable = false)
  private long revision;

  @Builder
  public GuaranteeTimeline(Long personId) {
    this.personId = personId;
  }

  /** 登録は本人の時間線を前提に組むので、読んだ時間線の版を照合する。 */
  public void requireRevision(long expected) {
    if (expected != revision)
      throw new PreconditionFailedException("保証条件が他の操作で更新されています。最新の状態を取得してやり直してください");
  }

  /** 時間線を変える書き込みは版によらず進め、読んだ版で登録しようとする要求に変化を知らせる。 */
  public void advance() {
    revision++;
  }
}
