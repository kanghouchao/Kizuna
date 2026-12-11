package com.kizuna.point.domain;

import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.BaseEntity;
import com.kizuna.shared.validation.NameValues;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.BatchSize;

/**
 * 紹介・ログイン・来店を契機とする追加ポイント付与の規則。五要素（適用組織/店舗・条件・期間・重複可否・取消方法）を明示して定義する独立集約。
 *
 * <p>適用組織/店舗は<b>発火側</b>の絞り込み（どの店舗での事象が条件を満たすか）であって、付与されたポイントの利用範囲ではない — ポイントは常にグループ級である（ADR
 * 0006）。取消方法は種別から導くため列を持たない。
 *
 * <p>不変条件（構築時と再定義時に検証、違反は 400 系ドメイン例外 {@link InvalidBenefitRuleException}）:
 *
 * <ol>
 *   <li>ログイン規則は全店舗のみ。発火事象が店舗文脈を持たないため、店舗集合で絞る意味が無い。
 *   <li>店舗集合は {@code SPECIFIC_STORES} なら非空、{@code ALL_STORES} なら空。
 *   <li>点数は種別が形を決める — 紹介は紹介者・被紹介者の二値、それ以外は一値で、いずれも 1 以上。
 *   <li>適用期間は開始 ≦ 終了。付与ポイント有効期間は 1 以上。
 *   <li>紹介規則は毎回のみ。一回性は条件側（被紹介者の初回受注）にあり、紹介者は紹介した人数ぶん受益する。
 *   <li>ログイン規則は一人一回限りか一日一回。毎回を許すと認証の反復で無限に受益できる。一日一回を取れるのはログイン規則だけ。
 * </ol>
 *
 * <p>規則は廃止で退場し、削除しない（付与仕訳が FK RESTRICT で指し返す）。廃止は一方通行で、廃止済みは再定義も受け付けない。
 */
@Entity
@Table(name = "t_benefit_rules")
@Getter
@NoArgsConstructor
public class BenefitRule extends BaseEntity {

  @Column(nullable = false, length = 100)
  private String name;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false, length = 20)
  private BenefitRuleType type;

  /** 発火側の絞り込み種別（どの店舗での事象を拾うか）。 */
  @Enumerated(EnumType.STRING)
  @Column(name = "store_scope_type", nullable = false, length = 20)
  private BenefitRuleStoreScopeType storeScopeType;

  @ElementCollection(fetch = FetchType.EAGER)
  @CollectionTable(name = "t_benefit_rule_stores", joinColumns = @JoinColumn(name = "rule_id"))
  @Column(name = "store_id")
  @BatchSize(size = 25)
  private Set<Long> storeIds = new HashSet<>();

  /** 規則の適用期間（発火の窓）。null は常設。 */
  @Column(name = "effective_from")
  private LocalDate effectiveFrom;

  @Column(name = "effective_until")
  private LocalDate effectiveUntil;

  /** 付与ポイントの有効期間（日数）。null は無期限。 */
  @Column(name = "grant_validity_days")
  private Integer grantValidityDays;

  @Enumerated(EnumType.STRING)
  @Column(name = "repeat_policy", nullable = false, length = 20)
  private BenefitRuleRepeatPolicy repeatPolicy;

  /** 紹介以外の種別の固定付与点数。 */
  @Column(name = "points")
  private Integer points;

  @Column(name = "referrer_points")
  private Integer referrerPoints;

  @Column(name = "referred_points")
  private Integer referredPoints;

  @Column(nullable = false)
  private Boolean enabled = true;

  private BenefitRule(BenefitRuleType type, BenefitRuleDefinition definition) {
    if (type == null) {
      throw new InvalidBenefitRuleException("種別は必須です");
    }
    this.type = type;
    assign(definition);
  }

  /** 規則を定義する。種別はここでだけ決まり、以後動かない。 */
  public static BenefitRule define(BenefitRuleType type, BenefitRuleDefinition definition) {
    return new BenefitRule(type, definition);
  }

  /**
   * 操作者が見た版との照合。全量置換も一方通行の廃止も、見ていない内容を押し戻し・退場させないために要る。陳腐化した提出は再読込後の正当な更新に見えるので JPA の
   * {@code @Version} では捕まらない。
   */
  public void requireVersion(long expected) {
    if (!getVersion().equals(expected)) {
      throw new PreconditionFailedException("他の管理者が更新しました。最新の内容を確認してください");
    }
  }

  /** 種別以外の五要素を全量で置き換える。廃止済みの規則は退場済みなので受け付けない。 */
  public void redefine(BenefitRuleDefinition definition) {
    if (!this.enabled) {
      throw new InvalidBenefitRuleException("廃止済みの規則は編集できません");
    }
    assign(definition);
  }

  /** 廃止して退場させる。取り消せない操作なので、二度目を成功とみなさず保存済みの状態との衝突（409）として撥ねる。 */
  public void deactivate() {
    if (!this.enabled) {
      throw new ConflictException("廃止済みの規則です");
    }
    this.enabled = false;
  }

  /**
   * この規則が、指定店舗で起きた指定日の事象を拾うか。廃止済み・適用期間の外・適用店舗の外はいずれも拾わない。
   *
   * <p>日付は<b>発火事象そのものの日</b>（受注条件なら根拠受注の営業日）で判じる。伝票トークンの事後申領は最大 90 日
   * 遅れるが、遅れているのは申領という行政手続きであって発火した事実ではない — 規則の適用期間が閉じた後も、窓内の受注に
   * ついては付与が起こりうる。これは事後申領モデルの代価で、個別の打ち消しは巻き戻しが担う。
   *
   * <p>店舗の指定が無い事象は、店舗集合の規則では拾わない（fail-closed）。
   */
  public boolean firesFor(Long storeId, LocalDate occurredOn) {
    if (!this.enabled) {
      return false;
    }
    if (effectiveFrom != null && occurredOn.isBefore(effectiveFrom)) {
      return false;
    }
    if (effectiveUntil != null && occurredOn.isAfter(effectiveUntil)) {
      return false;
    }
    return storeScopeType == BenefitRuleStoreScopeType.ALL_STORES
        || (storeId != null && storeIds.contains(storeId));
  }

  /**
   * 付与するポイントの有効期限。付与ポイント有効期間が無指定なら無期限（null）。
   *
   * <p>期限当日はまだ使える（台帳の判定）ので、最終有効日は付与日を<b>含めて</b>数える — 有効期間 1 日なら付与日限り。 {@code grantValidityDays}
   * 日後を期限にすると、管理面が「有効期間（日）」として受けた日数より 1 日長く使えてしまう。
   */
  public LocalDate grantExpiryOn(LocalDate grantedOn) {
    return grantValidityDays == null ? null : grantedOn.plusDays(grantValidityDays - 1L);
  }

  private void assign(BenefitRuleDefinition definition) {
    if (definition == null) {
      throw new InvalidBenefitRuleException("規則の定義は必須です");
    }
    Set<Long> stores = definition.storeIds() == null ? Set.of() : definition.storeIds();
    validateName(definition.name());
    validateScope(this.type, definition.storeScopeType(), stores);
    validatePeriods(
        definition.effectiveFrom(), definition.effectiveUntil(), definition.grantValidityDays());
    validatePoints(
        this.type, definition.points(), definition.referrerPoints(), definition.referredPoints());
    validateRepeatPolicy(this.type, definition.repeatPolicy());

    this.name = NameValues.trimmed(definition.name());
    this.storeScopeType = definition.storeScopeType();
    this.storeIds = new HashSet<>(stores);
    this.effectiveFrom = definition.effectiveFrom();
    this.effectiveUntil = definition.effectiveUntil();
    this.grantValidityDays = definition.grantValidityDays();
    this.repeatPolicy = definition.repeatPolicy();
    this.points = definition.points();
    this.referrerPoints = definition.referrerPoints();
    this.referredPoints = definition.referredPoints();
  }

  private static void validateName(String name) {
    if (name == null || NameValues.trimmed(name).isEmpty()) {
      throw new InvalidBenefitRuleException("規則名は必須です");
    }
  }

  private static void validateScope(
      BenefitRuleType type, BenefitRuleStoreScopeType storeScopeType, Set<Long> stores) {
    if (storeScopeType == null) {
      throw new InvalidBenefitRuleException("適用店舗の種別は必須です");
    }
    if (type == BenefitRuleType.LOGIN && storeScopeType != BenefitRuleStoreScopeType.ALL_STORES) {
      throw new InvalidBenefitRuleException("ログイン規則は全店舗のみを取れます");
    }
    if (storeScopeType == BenefitRuleStoreScopeType.SPECIFIC_STORES && stores.isEmpty()) {
      throw new InvalidBenefitRuleException("店舗集合の規則には少なくとも 1 つの店舗が必要です");
    }
    // Set.of(...) は contains(null) で NPE を投げるので、走査で確かめる。
    if (stores.stream().anyMatch(Objects::isNull)) {
      throw new InvalidBenefitRuleException("適用店舗に空の指定は混ぜられません");
    }
    if (storeScopeType == BenefitRuleStoreScopeType.ALL_STORES && !stores.isEmpty()) {
      throw new InvalidBenefitRuleException("全店舗の規則に個別店舗を指定できません");
    }
  }

  private static void validateRepeatPolicy(
      BenefitRuleType type, BenefitRuleRepeatPolicy repeatPolicy) {
    if (repeatPolicy == null) {
      throw new InvalidBenefitRuleException("重複可否は必須です");
    }
    // 紹介の一回性は条件側（被紹介者の初回有料受注）にあり、紹介者は紹介した人数ぶん受益する。
    // 一人一回限りを許すと、記帳側が重複可否を見た瞬間に二人目以降の紹介が黙って無報酬になる。
    if (type == BenefitRuleType.REFERRAL && repeatPolicy != BenefitRuleRepeatPolicy.EVERY_TIME) {
      throw new InvalidBenefitRuleException("紹介規則は毎回のみを取れます");
    }
    if (type == BenefitRuleType.LOGIN && repeatPolicy == BenefitRuleRepeatPolicy.EVERY_TIME) {
      throw new InvalidBenefitRuleException("ログイン規則は毎回を取れません（一人一回限りか一日一回）");
    }
    // 受注条件の特典で「同じ日」が根拠受注の営業日か記帳日かは未裁定。曖昧なまま許すより閉じておく。
    if (type != BenefitRuleType.LOGIN && repeatPolicy == BenefitRuleRepeatPolicy.ONCE_PER_DAY) {
      throw new InvalidBenefitRuleException("一日一回を取れるのはログイン規則だけです");
    }
  }

  private static void validatePeriods(
      LocalDate effectiveFrom, LocalDate effectiveUntil, Integer grantValidityDays) {
    if (effectiveFrom != null && effectiveUntil != null && effectiveFrom.isAfter(effectiveUntil)) {
      throw new InvalidBenefitRuleException("適用期間の開始は終了以前である必要があります");
    }
    if (grantValidityDays != null && grantValidityDays < 1) {
      throw new InvalidBenefitRuleException("付与ポイントの有効期間は 1 日以上である必要があります");
    }
  }

  private static void validatePoints(
      BenefitRuleType type, Integer points, Integer referrerPoints, Integer referredPoints) {
    if (type == BenefitRuleType.REFERRAL) {
      if (points != null) {
        throw new InvalidBenefitRuleException("紹介規則は紹介者点数・被紹介者点数で付与量を表します");
      }
      requirePositive(referrerPoints, "紹介者点数");
      requirePositive(referredPoints, "被紹介者点数");
      return;
    }
    if (referrerPoints != null || referredPoints != null) {
      throw new InvalidBenefitRuleException("紹介以外の規則に紹介者点数・被紹介者点数を指定できません");
    }
    requirePositive(points, "付与ポイント");
  }

  private static void requirePositive(Integer value, String label) {
    if (value == null) {
      throw new InvalidBenefitRuleException(label + "は必須です");
    }
    if (value < 1) {
      throw new InvalidBenefitRuleException(label + "は 1 以上である必要があります");
    }
  }
}
