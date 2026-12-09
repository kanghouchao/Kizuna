package com.kizuna.member.domain;

import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 会員集約。グループ層の会員身分であり、店舗 CRM 台帳（Customer）とは別概念。
 *
 * <p>User（user_type=MEMBER）と 1 対 1 で対応する（跨集約 ID 参照）。会員コードは来店時に提示する一意の識別子で、
 * 店舗側の顧客台帳との紐づけはこのコードの読み取りによる明示操作のみで成立する（電話番号等による自動マッチングは行わない既定）。
 *
 * <p>ランクはグループ級の等級で、跨店舗の累計実績から昇格する。店舗級に置くと「ポイントは共有・ランクは店ごとに別」という 語義の撕裂が生じるため、帰属先はここでしかありえない。
 *
 * <p>不変条件（構築時に検証、違反は 400 系ドメイン例外）: 会員コード非空・ユーザー ID 必須（{@link InvalidMemberException}）。
 * ランクは構築時に最低位で決まり、builder では受け取らない — 列を写像している以上、作成経路に委ねると省略が DB 既定ではなく null になる。
 */
@Entity
@Table(name = "t_members")
@Getter
@NoArgsConstructor
public class Member extends BaseEntity {

  @Column(name = "member_code", nullable = false, unique = true, length = 20)
  private String memberCode;

  @Column(name = "user_id", nullable = false, unique = true)
  private Long userId;

  @Enumerated(EnumType.STRING)
  @Column(name = "rank", nullable = false, length = 20)
  private MemberRank rank;

  /** 会員退会の終端状態（GLOSSARY「会員退会」）。再入会は無く、同じ電子メールでの再登録は別の会員になる。 */
  @Column(name = "withdrawn_at")
  private OffsetDateTime withdrawnAt;

  @Column(name = "withdrawal_reason", length = 500)
  private String withdrawalReason;

  @Column(name = "withdrawn_by")
  private Long withdrawnBy;

  @Builder
  public Member(String memberCode, Long userId) {
    if (memberCode == null || memberCode.isBlank()) {
      throw new InvalidMemberException("会員コードは必須です");
    }
    if (userId == null) {
      throw new InvalidMemberException("プラットフォームユーザー ID は必須です");
    }
    this.memberCode = memberCode;
    this.userId = userId;
    this.rank = MemberRank.BRONZE;
  }

  /** 操作者が読んだ会員行の版との照合。退会は取り消せないので、読んだ後に変わった会員を確かめずに終端させない。 */
  public void requireVersion(long expected) {
    if (!getVersion().equals(expected)) {
      throw new PreconditionFailedException("会員が他の操作で更新されています。最新の状態を取得してやり直してください");
    }
  }

  /**
   * 退会する。理由は必須で、二度目は 409（{@link MemberAlreadyWithdrawnException}）。退会済みの会員は残高が常に零で、
   * 付与・来店特典・ランク更新の帰属物化を受けない（ADR 0030）。
   */
  public void withdraw(String reason, Long withdrawnBy, OffsetDateTime at) {
    if (withdrawnAt != null) {
      throw new MemberAlreadyWithdrawnException();
    }
    if (reason == null || reason.isBlank()) {
      throw new InvalidMemberException("退会理由は必須です");
    }
    String normalized = reason.strip();
    if (normalized.length() > 500) {
      throw new InvalidMemberException("退会理由は500文字以内で入力してください");
    }
    if (withdrawnBy == null || at == null) {
      throw new InvalidMemberException("退会の操作者と日時は必須です");
    }
    this.withdrawnAt = at;
    this.withdrawalReason = normalized;
    this.withdrawnBy = withdrawnBy;
  }

  public boolean isWithdrawn() {
    return withdrawnAt != null;
  }

  /** 上位のランクへ昇格する。降格も同格への書き換えも受け付けない — ランクの単調性は集約自身が守る不変条件である。 */
  public void promoteTo(MemberRank next) {
    if (next == null || !next.isAbove(rank)) {
      throw new InvalidMemberException("会員ランクは現在より上位へしか変更できません");
    }
    this.rank = next;
  }
}
