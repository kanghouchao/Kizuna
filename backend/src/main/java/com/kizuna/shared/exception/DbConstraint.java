package com.kizuna.shared.exception;

/**
 * 業務例外へ写像する対象となる DB 制約の目録。字面は DDL（changelog）の制約名そのもので、{@link IntegrityViolations} が Hibernate
 * の報告する制約名と等値比較する。
 *
 * <p>収録するのは実際に写像している制約だけで、DDL 上の全制約は載せない — 写像先を持たない制約は実装欠陥として大きく失敗させる側であり、 ここに現れると「扱える違反」に見えてしまう。
 *
 * <p>ここに載せる外部キーは DDL 側で {@code NO ACTION} を宣言する（{@code RESTRICT} ではなく）。PostgreSQL は RESTRICT 違反を
 * SQLSTATE 23001 で報告し、その文言から Hibernate は制約名を取り出せない（{@code constraint=null}） — 名前で写す本目録が決して命中せず、
 * 削除の拒否が 500 に化ける。
 *
 * <p>2 つは同義ではない — RESTRICT は決して遅延できず、NO ACTION は DEFERRABLE を宣言すれば遅延できる。本系はどちらも非遅延で宣言しており、 親子が 1
 * 文で同時に消える経路（店舗削除の CASCADE）でも挙動が変わらないことは PG 18 で実測した（{@code StoreDeletionCascadeIT}）。
 * 実際に違うのは違反の報告のされ方だけである。
 *
 * <p>各成員の字面が DDL に実在することと、上の NO ACTION 規律は適応度テスト（{@code DbConstraintLiteralTests}）が機械検証する。
 */
public enum DbConstraint {
  UQ_T_OPERATION_RECEIPTS_KEY("uq_t_operation_receipts_key"),
  UQ_T_NOTIFICATION_DELIVERIES_KEY("uq_t_notification_deliveries_key"),
  UQ_T_EXECUTION_REQUESTS_KEY("uq_t_execution_requests_key"),
  FK_T_CUSTOMER_CONTACTS_CUSTOMER("fk_t_customer_contacts_customer"),
  FK_T_CUSTOMER_CONTACTS_ORIGIN("fk_t_customer_contacts_origin"),
  FK_T_CUSTOMER_CONTACT_HISTORY_ORIGIN("fk_t_customer_contact_history_origin"),
  UQ_T_CAST_ENROLLMENTS_CURRENT("uq_t_cast_enrollments_current"),

  /** 私有添付の所有記録は、保持方針が未設定のまま親削除へ連鎖させない。 */
  FK_T_APPLICANT_UPLOADS_STORE("fk_t_applicant_uploads_store"),
  FK_T_APPLICANT_UPLOADS_APPLICANT_STORE("fk_t_applicant_uploads_applicant_store"),

  /** t_users.email の一意制約。 */
  UQ_T_USERS_EMAIL("uq_t_users_email"),

  /** 検証トークンの「利用者ごとに生きたトークンは高々 1 本」の部分一意索引。 */
  UQ_T_EMAIL_VERIFICATION_TOKENS_LIVE_USER("uq_t_email_verification_tokens_live_user"),

  /** t_users.line_user_id の一意制約。 */
  UQ_T_USERS_LINE_USER_ID("uq_t_users_line_user_id"),

  /** サービス ID の行に限った t_users.display_name の部分一意索引。 */
  UQ_T_USERS_SERVICE_DISPLAY_NAME("uq_t_users_service_display_name"),

  /** t_media の (store_id, name) 一意制約。 */
  UQ_T_MEDIA_STORE_NAME("uq_t_media_store_name"),

  /** t_advertising_costs → t_media(id, store_id) の複合 FK。広告費（削除済みを含む）が指す媒体の削除を拒む。 */
  FK_T_ADVERTISING_COSTS_MEDIUM("fk_t_advertising_costs_medium"),

  /** t_orders → t_media(id, store_id) の複合 FK。受注が知った媒体として指す媒体の削除を拒む。 */
  FK_T_ORDERS_MEDIUM("fk_t_orders_medium"),

  /** t_applicants → t_media(id, store_id) の複合 FK。応募者が応募元として指す媒体の削除を拒む。 */
  FK_T_APPLICANTS_MEDIUM("fk_t_applicants_medium"),

  /** t_roles.name の一意制約。 */
  UQ_T_ROLES_NAME("uq_t_roles_name"),

  /** t_user_roles → t_roles の FK。授与中のロールの削除を止める。 */
  FK_T_USER_ROLES_ROLE("fk_t_user_roles_role"),

  /** t_stores.short_name の一意制約。 */
  UQ_T_STORES_SHORT_NAME("uq_t_stores_short_name"),

  /** t_stores.domain の一意制約。 */
  UQ_T_STORES_DOMAIN("uq_t_stores_domain"),

  /** t_user_stores → t_stores の FK。 */
  FK_T_USER_STORES_STORE("fk_t_user_stores_store"),

  /** t_cast_invitations → t_cast_enrollments の FK。 */
  FK_T_CAST_INVITATIONS_CAST("fk_t_cast_invitations_cast"),

  /** t_orders → t_cast_enrollments の FK。受注が担当キャストを指したまま消えないようにする。 */
  FK_T_ORDERS_CAST("fk_t_orders_cast"),
  /** t_applicants → t_cast_enrollments の FK。応募者から登録した在籍が応募記録との対応を失ったまま消えないようにする。 */
  FK_T_APPLICANTS_ENROLLMENT("fk_t_applicants_enrollment"),

  /** t_order_applications → t_cast_enrollments の FK。予約申請が指名キャストを指したまま消えないようにする。 */
  FK_T_ORDER_APPLICATIONS_CAST("fk_t_order_applications_cast"),

  /** t_orders → t_customers(id, alive) の複合 FK。受注が顧客を指したまま顧客が消える・墓標になることを拒む。 */
  FK_T_ORDERS_CUSTOMER_ALIVE("fk_t_orders_customer_alive"),

  /** t_customer_member_links → t_customers(id, alive) の複合 FK。関連が残る顧客の墓標化を拒む（削除は連鎖）。 */
  FK_T_CUSTOMER_MEMBER_LINKS_CUSTOMER_ALIVE("fk_t_customer_member_links_customer_alive"),

  /** t_benefit_rule_stores → t_stores の FK。実在しない店舗を指した特典規則の保存を止める。 */
  FK_T_BENEFIT_RULE_STORES_STORE("fk_t_benefit_rule_stores_store"),

  /** 有効な特典規則の名前の部分一意索引。廃止した規則は名前を手放す。 */
  UQ_T_BENEFIT_RULES_ACTIVE_NAME("uq_t_benefit_rules_active_name"),

  FK_T_SERVICES_STORE("fk_t_services_store"),

  FK_T_SERVICE_REVISIONS_STORE("fk_t_service_revisions_store"),

  FK_T_GUARANTEE_TERMS_STORE("fk_t_guarantee_terms_store_id"),

  FK_T_BONUS_AWARDS_STORE("fk_t_bonus_awards_store_id"),

  /** t_point_entries.idempotency_key の一意制約（ADR 0007）。 */
  UQ_T_POINT_ENTRIES_IDEMPOTENCY_KEY("uq_t_point_entries_idempotency_key"),

  /** t_point_rollbacks.order_id の一意制約。同時に走った 2 つ目の巻き戻しをここで撥ねる。 */
  UQ_T_POINT_ROLLBACKS_ORDER("uq_t_point_rollbacks_order"),

  /** t_statement_acceptances の (store_id, person_id, business_date, content_digest) 一意索引。 */
  UQ_T_STATEMENT_ACCEPTANCES_CONTENT("uq_t_statement_acceptances_content"),

  /** ログイン特典の (規則, 会員, 付与日) 部分一意索引。同日の並行ログインの敗者を「二回目」として静かに終える。 */
  UQ_T_POINT_ENTRIES_LOGIN_BENEFIT_DAY("uq_t_point_entries_login_benefit_day"),

  /** t_customer_member_links の「店舗ごと会員 1 人につき有効な関連は高々 1 本」の部分一意索引。 */
  UQ_T_CUSTOMER_MEMBER_LINKS_ACTIVE_MEMBER("uq_t_customer_member_links_active_member"),

  /** t_customer_member_links の「顧客 1 行につき有効な関連は高々 1 本」の部分一意索引。 */
  UQ_T_CUSTOMER_MEMBER_LINKS_ACTIVE_CUSTOMER("uq_t_customer_member_links_active_customer"),

  /** t_customer_merges → t_customers（存続行）の FK。統合履歴の指す行の削除を止める。 */
  FK_T_CUSTOMER_MERGES_SURVIVING("fk_t_customer_merges_surviving"),

  /** t_customer_merges → t_customers（被統合行）の FK。統合履歴の指す行の削除を止める。 */
  FK_T_CUSTOMER_MERGES_MERGED("fk_t_customer_merges_merged"),

  /** t_customers.merged_into_id の自己参照 FK。墓標の指す先が消えると旧 ID の解決が切れる。 */
  FK_T_CUSTOMERS_MERGED_INTO("fk_t_customers_merged_into"),

  /** t_shifts の (store_id, cast_id, work_date, start_time, end_time) 一意制約。同じキャストの同じ枠は 1 行に限る。 */
  UQ_T_SHIFTS_SLOT("uq_t_shifts_slot"),

  /** t_attendances → t_cast_enrollments の FK。実績の指すキャストが消えることを拒む。 */
  FK_T_ATTENDANCES_CAST("fk_t_attendances_cast"),

  /** t_attendances → t_shifts の FK。キャスト削除がシフトへ連鎖する経路では、こちらが先に鳴る。 */
  FK_T_ATTENDANCES_SHIFT("fk_t_attendances_shift"),

  /** t_attendances の「1 シフトにつき未取消の実績は高々 1 行」の部分一意索引。 */
  UQ_T_ATTENDANCES_ACTIVE_SHIFT("uq_t_attendances_active_shift"),

  /** t_attendances の「1 営業日・1 キャストにつき未取消の実績は高々 1 行」の部分一意索引。 */
  UQ_T_ATTENDANCES_ACTIVE_CAST_BUSINESS_DATE("uq_t_attendances_active_cast_business_date");

  private final String sqlName;

  DbConstraint(String sqlName) {
    this.sqlName = sqlName;
  }

  /** DDL 上の制約名。 */
  public String sqlName() {
    return sqlName;
  }
}
