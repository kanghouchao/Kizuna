package com.kizuna.point.application;

import com.kizuna.point.domain.BenefitRule;
import com.kizuna.point.domain.BenefitRuleDefinition;
import com.kizuna.point.domain.BenefitRuleRepository;
import com.kizuna.point.domain.BenefitRuleType;
import com.kizuna.point.domain.InvalidBenefitRuleException;
import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.exception.IntegrityViolations;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.user.application.BusinessAudit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 特典規則の管理。管理画面 限定の操作で、店舗自助の入口は持たない。
 *
 * <p>削除の口を持たないのは、後続の付与仕訳が規則を FK RESTRICT で指し返すためである。退場は廃止で表し、廃止は一方通行にする。
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class BenefitRuleService {

  private final BenefitRuleRepository benefitRuleRepository;
  private final BusinessAudit businessAudit;

  /**
   * 保存時の整合性違反の写像。集合表の行は commit まで flush されないので、{@code save} だけでは店舗の FK 違反が全域ハンドラの既定の分類へ落ちて 500
   * になる。名前の重複は逐次の再送でも並行する競合でも一意索引が判定し、name 欄の重複へ写す。
   */
  private static final Map<DbConstraint, Supplier<RuntimeException>> SAVE_VIOLATIONS =
      Map.of(
          DbConstraint.FK_T_BENEFIT_RULE_STORES_STORE,
          () -> new InvalidBenefitRuleException("指定された店舗が見つかりません。選択し直してください"),
          DbConstraint.UQ_T_BENEFIT_RULES_ACTIVE_NAME,
          () -> new DuplicateValueException("name", "この規則名は有効な特典規則で既に使われています"));

  /** 廃止済みも含めた全規則を新しい順に返す。廃止が退場を表すので、一覧から消えるものは無い。 */
  public Page<BenefitRule> list(Pageable pageable) {
    return benefitRuleRepository.findAllByOrderByCreatedAtDescIdDesc(pageable);
  }

  public BenefitRule get(Long id) {
    return find(id);
  }

  @Transactional
  public BenefitRule create(BenefitRuleType type, BenefitRuleDefinition definition, long actorId) {
    BenefitRule rule = persist(BenefitRule.define(type, definition));
    audit(actorId, "BENEFIT_RULE_CREATED", rule.getId(), Map.of("exists", "false"), snapshot(rule));
    return rule;
  }

  @Transactional
  public BenefitRule update(Long id, long version, BenefitRuleDefinition definition, long actorId) {
    BenefitRule rule = find(id);
    rule.requireVersion(version);
    var before = snapshot(rule);
    String oldName = rule.getName();
    rule.redefine(definition);
    persist(rule);
    var after = snapshot(rule);
    var changed = changedFields(before, after);
    if (!Objects.equals(oldName, rule.getName())) {
      changed.add("name");
    }
    if (!changed.isEmpty()) {
      after.put("changed_fields", String.join(",", changed));
      audit(actorId, "BENEFIT_RULE_UPDATED", id, before, after);
    }
    return rule;
  }

  @Transactional
  public void deactivate(Long id, long version, long actorId) {
    BenefitRule rule = find(id);
    rule.requireVersion(version);
    var before = snapshot(rule);
    rule.deactivate();
    persist(rule);
    audit(actorId, "BENEFIT_RULE_DEACTIVATED", id, before, snapshot(rule));
  }

  /** 特典規則はどの店舗にも属さないグループ共通の設定なので、監査の店舗は常に null。 */
  private void audit(
      long actorId, String action, Long id, Map<String, String> before, Map<String, String> after) {
    businessAudit.record(
        actorId, null, action, "BENEFIT_RULE", String.valueOf(id), null, null, before, after);
  }

  /** 名前は自由文なので snapshot に載せず、更新では変更項目名（name）だけで表す。 */
  private static Map<String, String> snapshot(BenefitRule rule) {
    var values = new LinkedHashMap<String, String>();
    values.put("exists", "true");
    values.put("active", String.valueOf(rule.getEnabled()));
    values.put("version", String.valueOf(rule.getVersion()));
    values.put("type", rule.getType().name());
    values.put("store_scope_type", rule.getStoreScopeType().name());
    values.put("store_ids", BusinessAudit.ids(rule.getStoreIds()));
    values.put("effective_from", Objects.toString(rule.getEffectiveFrom(), ""));
    values.put("effective_until", Objects.toString(rule.getEffectiveUntil(), ""));
    values.put("grant_validity_days", Objects.toString(rule.getGrantValidityDays(), ""));
    values.put("repeat_policy", rule.getRepeatPolicy().name());
    values.put("points", Objects.toString(rule.getPoints(), ""));
    values.put("referrer_points", Objects.toString(rule.getReferrerPoints(), ""));
    values.put("referred_points", Objects.toString(rule.getReferredPoints(), ""));
    return values;
  }

  private static List<String> changedFields(Map<String, String> before, Map<String, String> after) {
    var changed = new ArrayList<String>();
    after.forEach(
        (key, value) -> {
          if (!"version".equals(key) && !value.equals(before.get(key))) changed.add(key);
        });
    return changed;
  }

  /** 応答に更新後の版を返し、次回の編集で自分の更新と競合しないようにする。 */
  private BenefitRule persist(BenefitRule rule) {
    return IntegrityViolations.translateOnFailure(
        () -> benefitRuleRepository.saveAndFlush(rule), SAVE_VIOLATIONS);
  }

  private BenefitRule find(Long id) {
    return benefitRuleRepository
        .findById(id)
        .orElseThrow(() -> new NotFoundException("特典規則が見つかりません"));
  }
}
