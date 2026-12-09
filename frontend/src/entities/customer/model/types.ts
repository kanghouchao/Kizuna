// 顧客（Customer）レスポンス
export interface CustomerResponse {
  preferred_contacts: ContactSummary[];
  id?: string;
  /** 更新・削除の If-Match に送る版。旧 ID で取得した応答では統合先の行の版 */
  version: number;
  name?: string;
  address?: string;
  building_name?: string;
  landmark?: string;
  classification?: string;
  has_pet?: boolean;
  usage_areas?: string;
  ng_type?: string;
  ng_content?: string;
  // 会員紐づけの有無。一覧・詳細・作成・更新の応答では常に真偽値が入る
  member_linked?: boolean;
  // 紐づけ済みの会員コード。未紐づけなら欠落
  linked_member_code?: string;
  // 統合済みの旧 ID で取得したか。生きた行を取得した応答では欠落する
  merged?: boolean;
  // 要求した旧 ID。本体は統合先の行なので、id との対で統合の向きが判る
  merged_from_id?: string;
}

/**
 * 顧客一覧の 1 行（GET /customers）。目当ての顧客を絞り込んで選ぶのに要る項目だけを持つ。
 *
 * 住所・NG の内容・利用エリアは詳細の読み口が返す。会員コードも持たない — 一覧で要るのは
 * 紐づけの有無だけである。
 */
export interface CustomerSummaryResponse {
  matched_contacts: ContactSummary[];
  preferred_contacts: ContactSummary[];
  id?: string;
  /** 削除の If-Match に送る版。 */
  version: number;
  name?: string;
  classification?: string;
  /** 会員紐づけの有無。一覧の応答では常に真偽値が入る。 */
  member_linked?: boolean;
  ng_type?: string;
  last_visit_date?: string;
  point_balance?: number;
}

/**
 * 統合の前に見比べる 1 行（GET /customers/duplicates のグループの中身、
 * および GET /customers/merge-comparison）。
 * customer/api/dto/CustomerMergeComparisonResponse.java に対応。
 *
 * 一覧の型より項目が多いのは、この読み口の用途が「絞り込んで選ぶ」ではなく「別人を誤って
 * 畳まないための見比べ」だからである。統合済みかどうかの欄は持たない — 見比べる対象は定義上
 * すべて生きた行である。
 */
export interface CustomerMergeComparisonResponse {
  preferred_contacts: ContactSummary[];
  id?: string;
  name?: string;
  address?: string;
  building_name?: string;
  classification?: string;
  has_pet?: boolean;
  usage_areas?: string;
  ng_type?: string;
  ng_content?: string;
  /** Java 側が primitive のため、キーは必ず応答に含まれる。 */
  member_linked: boolean;
  /** 状態を問わない受注の件数。Java 側が primitive のため、キーは必ず応答に含まれる。 */
  order_count: number;
}

/**
 * 同じ種類・値の有効連絡先を持つ未統合顧客のグループ。
 *
 * customers は全行か空のいずれかで、桁外れに大きいグループでは空になる。件数の表示には
 * 必ず total を使う（length を出すと 200 件のグループが 0 件と名乗る）。
 */
export interface CustomerDuplicateGroupResponse {
  matched_type: ContactType;
  matched_value: string;
  /** その番号を持つ生きた行の総数。Java 側が primitive のため、キーは必ず応答に含まれる。 */
  total: number;
  customers: CustomerMergeComparisonResponse[];
}

/**
 * 実行された顧客統合の応答。customer/api/dto/CustomerMergeResponse.java に対応。
 *
 * 件数は統合が実際に移した数で、統合履歴に残る値と同一である。取り消す端点は無い（ADR 0010）。
 */
export interface CustomerMergeResponse {
  merge_id: string;
  moved_contact_count: number;
  surviving_customer_id: string;
  moved_order_count: number;
  moved_link_count: number;
}

/**
 * 統合履歴 1 件が、開いている顧客から見てどちら側だったか。
 * customer/api/dto/MergeDirection.java に対応。
 *
 * SURVIVING はこの行が存続行として統合を受けた側、MERGED はこの行が被統合となり
 * 墓標になった側。同じ 1 件が、相手の画面では逆の値で現れる。
 */
export type CustomerMergeDirection = 'SURVIVING' | 'MERGED';

/**
 * 統合履歴 1 件（GET /customers/{id}/merges）。
 * customer/api/dto/CustomerMergeHistoryResponse.java に対応。
 *
 * 統合に取消は無く、誤統合の修復は「誰が・いつ・どの行をどの行へ・何を移したか」を根拠と
 * する人手作業である（ADR 0010）。相手の行は id と表示名の両方を持つ。
 */
export interface CustomerMergeHistoryResponse {
  moved_contact_count: number;
  operation_reason: string;
  id: string;
  direction: CustomerMergeDirection;
  counterpart_customer_id: string;
  /** 相手の行の名前。台帳の name 列は NOT NULL ではないため欠けうる。 */
  counterpart_customer_name?: string;
  /** 実行者の表示名。実行者が削除されると欠ける（行そのものは残る）。 */
  merged_by_name?: string;
  merged_at: string;
  /** Java 側が primitive のため、キーは必ず応答に含まれる。 */
  moved_order_count: number;
  /** Java 側が primitive のため、キーは必ず応答に含まれる。 */
  moved_link_count: number;
}

/** 会員紐づけの関連状態。customer/domain/LinkStatus.java と対応。 */
export type CustomerMemberLinkStatus = 'ACTIVE' | 'RELEASED';

/** 会員紐づけリクエスト。customer/api/dto/CustomerMemberLinkRequest.java に対応。 */
export interface CustomerMemberLinkRequest {
  member_code: string;
  expected_link_id?: string;
  operation_reason?: string;
}

/** 会員紐づけ応答。customer/api/dto/CustomerMemberLinkResponse.java に対応。 */
export interface CustomerMemberLinkResponse {
  id: string;
  /** 解除の If-Match に送る版。 */
  version: number;
  linked: boolean;
  member_code: string;
  linked_at: string;
}

/** 会員ポイント残高。customer/api/dto/CustomerPointBalanceResponse.java に対応。 */
export interface CustomerPointBalanceResponse {
  // 顧客が会員に紐づいているか。Java 側が primitive の boolean のため、キーは必ず応答に含まれる
  linked: boolean;
  // 紐づく会員の現在残高。未紐づけの顧客には台帳そのものが無いため欠落する
  balance?: number;
}

/** 会員ポイントの手動調整。customer/api/dto/CustomerPointAdjustmentRequest.java に対応。 */
export interface CustomerPointAdjustmentRequest {
  delta: number;
  reason: string;
  /** 加算するポイントの有効期限。無期限なら省略する（減算に指定するとサーバが撥ねる）。 */
  expires_on?: string;
  /** クライアント生成の冪等キー。応答喪失後の再送を初回と同じ操作として識別する（ADR 0007）。 */
  idempotency_key: string;
}

/** 確認済みの関連区間を理由付きで解除する。区間は URL で、版は If-Match で名指す。 */
export interface CustomerMemberLinkReleaseRequest {
  operation_reason: string;
}

export interface CustomerMemberLinkHistoryResponse {
  reason: 'MEMBER_CODE' | 'MEMBER_REQUEST' | 'MIGRATION';
  operation_reason?: string;
  release_reason?: string;
  linked_by?: number;
  released_by?: number;
  id: string;
  member_code: string;
  status: CustomerMemberLinkStatus;
  linked_at: string;
  linked_by_name?: string;
  released_at?: string;
  released_by_name?: string;
}

// 顧客作成リクエスト
export interface CustomerCreateRequest {
  contacts?: ContactInput[];
  name: string;
  address?: string;
  building_name?: string;
  landmark?: string;
  classification?: string;
  has_pet?: boolean;
  usage_areas?: string;
  ng_type?: string;
  ng_content?: string;
}

// 顧客更新リクエスト
export interface CustomerUpdateRequest {
  name?: string;
  address?: string;
  building_name?: string;
  landmark?: string;
  classification?: string;
  has_pet?: boolean;
  usage_areas?: string;
  ng_type?: string;
  ng_content?: string;
}

export type ContactPermissionStatus = 'UNKNOWN' | 'ALLOWED' | 'DENIED';
export type ContactPurpose = 'BUSINESS' | 'MARKETING';
export interface ContactPermissionInput {
  status: ContactPermissionStatus;
  source: string;
  reason: string;
}
export type ContactType = 'PHONE' | 'EMAIL' | 'LINE';
export interface ContactInput {
  type: ContactType;
  value: string;
}
export interface ContactSummary extends ContactInput {
  id: string;
}
export interface ContactResponse extends ContactSummary {
  /** 更新・可否・削除・優先の If-Match に送る版。 */
  version: number;
  business_status: ContactPermissionStatus;
  marketing_status: ContactPermissionStatus;
  effective_business_status: ContactPermissionStatus;
  effective_marketing_status: ContactPermissionStatus;
  customer_id: string;
  origin_customer_id: string;
  preferred: boolean;
  created_at: string;
  updated_at: string;
}
export interface ContactState extends ContactInput {
  business_status: ContactPermissionStatus;
  marketing_status: ContactPermissionStatus;
  customer_id: string;
  preferred: boolean;
  deleted: boolean;
}
export interface ContactHistoryResponse {
  id: string;
  contact_id: string;
  origin_customer_id: string;
  action:
    | 'CREATE'
    | 'UPDATE'
    | 'DELETE'
    | 'PREFERENCE'
    | 'TRANSFER'
    | 'PERMISSION_CHANGE'
    | 'RESTRICTION_INHERITANCE';
  operation_id: string;
  purpose?: ContactPurpose;
  source?: string;
  reason?: string;
  source_contact_id?: string;
  actor_id: number;
  occurred_at: string;
  before?: ContactState;
  after: ContactState;
}

export interface MergeProfile {
  name: string | null;
  address: string | null;
  building_name: string | null;
  landmark: string | null;
  classification: string | null;
  has_pet: boolean | null;
  usage_areas: string | null;
  ng_type: string | null;
  ng_content: string | null;
}
export interface MergePreferences {
  phone: string | null;
  email: string | null;
  line: string | null;
}
export interface MergeSnapshot {
  id: string;
  profile: MergeProfile;
  contacts: (Omit<ContactResponse, 'version'> & { deleted: boolean })[];
  member_links: (CustomerMemberLinkHistoryResponse & { customer_id: string })[];
}
export interface MergePreviewRequest {
  merged_customer_id: string;
  profile?: MergeProfile;
  preferred_contacts?: MergePreferences;
}
export interface MergeRequest extends MergePreviewRequest {
  preview_token: string;
  preferred_contacts: MergePreferences;
  warnings_acknowledged: boolean;
  operation_reason: string;
}
export interface MergePreview {
  surviving: MergeSnapshot;
  merged: MergeSnapshot;
  profile: MergeProfile;
  preferred_contacts: MergePreferences;
  preference_conflicts: ContactType[];
  member_linked: boolean;
  final_member_code?: string;
  point_balance?: number;
  unfinished_order_count: number;
  moved_order_count: number;
  moved_contact_count: number;
  moved_link_count: number;
  preview_token?: string;
}
export interface MergeAudit {
  id: string;
  surviving_customer_id: string;
  merged_customer_id: string;
  before_surviving: MergeSnapshot;
  before_merged: MergeSnapshot;
  after_surviving: MergeSnapshot;
  moved_order_ids: string[];
  moved_contact_ids: string[];
  moved_link_ids: string[];
  operation_reason: string;
  merged_by: number;
  merged_by_name?: string;
  merged_at: string;
}
