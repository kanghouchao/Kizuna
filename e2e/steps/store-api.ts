import {
  expect,
  type APIRequestContext,
  type APIResponse,
  type Locator,
  type Page,
} from "@playwright/test";
import { APP_URL } from "../base-url";

// store1 は initial-setup プロジェクトが最初に登録する店舗（store_id=1）。店舗を要する API は
// 店舗を X-Store-ID ヘッダだけから受け取る。
export const STORE1_ID = "1";
export const STORE_HEADERS = { "X-Store-ID": STORE1_ID };
export const ADMIN_EMAIL = "tanaka.hanako@kizuna.test";
export const ADMIN_PASSWORD = "pass1234";
// URL が指す資源の版は If-Match の強い entity-tag で送る。古ければ 412、無ければ 428。
export const ifMatch = (version: number) => ({ "If-Match": `"${version}"` });

/**
 * 店長（store1/store2 双方に授権。initial-setup プロジェクトが作成する）でログインし
 * JWT を返す。返却トークンは STORE_HEADERS（X-Store-ID）と併用することで
 * 店舗を要する API に店舗文脈を確立できる。
 */
export async function loginAsStoreAdmin(
  request: APIRequestContext,
): Promise<string> {
  const res = await request.post("/api/auth/login", {
    data: { email: ADMIN_EMAIL, password: ADMIN_PASSWORD },
  });
  if (!res.ok()) {
    throw new Error(
      `login failed: ${res.status()} ${await res.text()}`,
    );
  }
  const body = await res.json();
  return body.token as string;
}

/**
 * ログインフォームを開く。ログイン画面はリフレッシュ cookie が生きていれば着地先へ移ってフォームを出さないため、
 * 同じブラウザで別の利用者に入り直す前にその cookie を捨てる。先に空のページへ移るのは、着地直後の画面が
 * 投げたリフレッシュの応答が、消した後の cookie を書き戻さないよう在途の要求を打ち切るため。
 */
export async function openLoginForm(page: Page): Promise<void> {
  await page.goto("about:blank");
  await page.context().clearCookies({ name: "refresh_token" });
  await page.goto(`${APP_URL}/auth/login`);
}

/** 店舗の画面のパス。subPath は '/' 始まりの店舗の中のパス（例 '/casts/create'）。 */
export function storePath(storeId: string | number, subPath: string): string {
  return `/store/${storeId}${subPath}`;
}

export function storeUrl(storeId: string | number, subPath: string): string {
  return `${APP_URL}${storePath(storeId, subPath)}`;
}

/** 店舗の画面の URL なら、その店舗 id を返す。 */
export function storeIdOfUrl(url: string): string | undefined {
  return /\/store\/(\d+)(?:\/|$)/.exec(new URL(url).pathname)?.[1];
}

/** 従業員の着地先（グループまたは店舗のダッシュボード）。どちらになるかは本人のメニューの木と店舗集合で決まる。 */
const STAFF_LANDING = /\/(admin|store\/\d+)\/dashboard\/?$/;

/**
 * ログインした従業員の着地を待つ。着地先の種類を断言しない手順の前提用で、着地先そのものを確かめるシナリオは
 * 「グループのダッシュボードへ遷移する」「店舗のダッシュボードへ遷移する」を使う。
 */
export async function waitStaffLanding(page: Page, timeout = 15000): Promise<void> {
  await expect(page).toHaveURL(STAFF_LANDING, { timeout });
}

/**
 * 統一ログイン UI から店長（ADMIN_EMAIL・2 店舗授権）で入り、グループのダッシュボードへの着地を待つ共通手順。
 * 店長はグループの木を持つのでグループへ着地する。店舗の画面は URL の店舗 id が文脈と X-Store-ID を決めるため、
 * 呼び手は返す STORE1_ID で storeUrl を組み、API（STORE_HEADERS）と同じ店舗を開く。
 */
export async function loginViaUiAndEnterStore(page: Page): Promise<string> {
  await openLoginForm(page);
  await page.getByLabel("メールアドレス", { exact: true }).fill(ADMIN_EMAIL);
  await page.getByLabel("パスワード", { exact: true }).fill(ADMIN_PASSWORD);
  await page.getByRole("button", { name: "ログイン", exact: true }).click();
  await expect(page).toHaveURL(/\/admin\/dashboard\/?$/, { timeout: 15000 });
  return STORE1_ID;
}

const sidebar = (page: Page): Locator => page.locator("aside");

/** 左端の文脈レール（グループと各店舗へのリンク）。文脈が 1 つしか無い利用者には無い。 */
export const sidebarRail = (page: Page): Locator =>
  sidebar(page).getByRole("navigation", { name: "文脈", exact: true });

/** レールの右のパネル（見出しとメニュー）。レールと同じ名前のリンクを拾わないよう、断言はここに絞る。 */
export const sidebarPanel = (page: Page): Locator =>
  sidebar(page).locator(":scope > div");

/**
 * メニューとレールが出揃うまで待つ。パネルの最上段のダッシュボードは文脈によらず必ず出る
 * （木が無い利用者にも全員の着地先として出る）ので、パネルが描かれたことの目印にできる。
 */
export async function waitSidebarReady(page: Page): Promise<void> {
  await expect(
    sidebarPanel(page).getByRole("link", { name: "ダッシュボード", exact: true }),
  ).toBeVisible({ timeout: 15000 });
}

/** レールの項目を選ぶ。項目はその文脈のダッシュボードへのリンクなので、選択表示と移動先の描画まで待つ。 */
async function clickRailEntry(page: Page, entry: Locator): Promise<void> {
  await entry.click();
  await expect(entry).toHaveAttribute("aria-current", "page");
  await expect(page).toHaveURL(STAFF_LANDING);
  await waitSidebarReady(page);
}

/** レールで文脈（"グループ" または店名）を選び、その文脈のダッシュボードへ移る。 */
export async function selectRailContext(
  page: Page,
  label: string,
): Promise<void> {
  await waitSidebarReady(page);
  await clickRailEntry(
    page,
    sidebarRail(page).getByRole("link", { name: label, exact: true }),
  );
}

/**
 * レールで店舗を選び、その店舗のダッシュボードへ移って店舗 id を返す。元の画面には留まらないので、
 * 店舗の別の画面を見るなら呼び手がパネルのリンクか storeUrl で開き直す。
 */
export async function switchStoreOnRail(
  page: Page,
  storeName: string,
): Promise<string> {
  await selectRailContext(page, storeName);
  const storeId = storeIdOfUrl(page.url());
  expect(storeId, `店舗 ${storeName} のダッシュボードへ移っていない`).toBeDefined();
  return storeId!;
}

/**
 * 指定のリンクを含む文脈を選んで、そのリンクの Locator を返す。
 * 表示中のパネル、レールの上から（グループ、作成日の新しい店舗の順）の順に探す。レールの項目は
 * その文脈のダッシュボードへ移るので、見つかったときは見つけた文脈のダッシュボードに居る。
 */
export async function revealSidebarLink(
  page: Page,
  link: (panel: Locator) => Locator,
): Promise<Locator> {
  await waitSidebarReady(page);
  const panel = sidebarPanel(page);
  if ((await link(panel).count()) > 0) return link(panel);
  const entries = sidebarRail(page).getByRole("link");
  const count = await entries.count();
  for (let i = 0; i < count; i++) {
    await clickRailEntry(page, entries.nth(i));
    if ((await link(panel).count()) > 0) return link(panel);
  }
  return link(panel);
}

/** どの文脈のパネルにも、そのリンクが無いことを断言する。 */
export async function expectSidebarLinkAbsentEverywhere(
  page: Page,
  link: (panel: Locator) => Locator,
): Promise<void> {
  await waitSidebarReady(page);
  const panel = sidebarPanel(page);
  await expect(link(panel)).toHaveCount(0);
  const entries = sidebarRail(page).getByRole("link");
  const count = await entries.count();
  for (let i = 0; i < count; i++) {
    await clickRailEntry(page, entries.nth(i));
    await expect(link(panel)).toHaveCount(0);
  }
}

/**
 * template_key を変更する（PUT /config, hasAuthority('PERM_STORE_PROFILE_MANAGE')）。
 * backend は Jackson SNAKE_CASE 設定のため JSON キーは template_key。
 */
export async function setTemplateKey(
  request: APIRequestContext,
  token: string,
  templateKey: string,
): Promise<void> {
  const { version } = await getStoreConfig(request, token);
  const res = await request.put("/api/config", {
    headers: {
      ...STORE_HEADERS,
      Authorization: `Bearer ${token}`,
      ...ifMatch(version as number),
    },
    data: { template_key: templateKey },
  });
  if (!res.ok()) {
    throw new Error(
      `update template_key failed: ${res.status()} ${await res.text()}`,
    );
  }
}

/** 公開設定から現在の template_key を取得する（GET /config/public）。 */
export async function getPublicTemplateKey(
  request: APIRequestContext,
): Promise<string> {
  const res = await request.get("/api/config/public", {
    headers: STORE_HEADERS,
  });
  if (!res.ok()) {
    throw new Error(
      `get public config failed: ${res.status()} ${await res.text()}`,
    );
  }
  const body = await res.json();
  return body.template_key as string;
}

/** 管理画面向けの店舗設定を取得する（GET /config, hasAuthority('PERM_STORE_PROFILE_MANAGE')）。 */
export async function getStoreConfig(
  request: APIRequestContext,
  token: string,
): Promise<Record<string, unknown>> {
  const res = await request.get("/api/config", {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
  });
  if (!res.ok()) {
    throw new Error(
      `get store config failed: ${res.status()} ${await res.text()}`,
    );
  }
  return res.json();
}

/**
 * access_note のみ更新する（PUT /config, hasAuthority('PERM_STORE_PROFILE_MANAGE')）。
 * MapStruct が NullValuePropertyMappingStrategy.IGNORE のため、他フィールドは送らず不変のまま。
 */
export async function setAccessNote(
  request: APIRequestContext,
  token: string,
  accessNote: string,
): Promise<void> {
  const { version } = await getStoreConfig(request, token);
  const res = await request.put("/api/config", {
    headers: {
      ...STORE_HEADERS,
      Authorization: `Bearer ${token}`,
      ...ifMatch(version as number),
    },
    data: { access_note: accessNote },
  });
  if (!res.ok()) {
    throw new Error(
      `update access_note failed: ${res.status()} ${await res.text()}`,
    );
  }
}

/** 日本時間の当日（YYYY-MM-DD）。キャスト作成画面の入店日の既定値と同じ暦日。 */
export function todayInTokyo(): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tokyo" }).format(
    new Date(),
  );
}

const WEEKDAYS = "日月火水木金土";
/** 本人ポータルの日付の書式「9/30（火）」（今年でなければ「2025/9/30（火）」）。 */
export function dayLabel(date: string): string {
  const [y, m, d] = date.split("-").map(Number);
  const thisYear = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tokyo" })
    .format(new Date())
    .slice(0, 4);
  const weekday = WEEKDAYS[new Date(Date.UTC(y, m - 1, d)).getUTCDay()];
  return `${String(y) === thisYear ? "" : `${y}/`}${m}/${d}（${weekday}）`;
}

/** 時刻（API の UTC オフセット付き文字列）が属する日本時間の年月（YYYY-MM）。 */
export function monthInTokyo(instant: string): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tokyo" })
    .format(new Date(instant))
    .slice(0, 7);
}

/** キャストを作成し id を返す（POST /api/casts, hasAuthority('CAST_MANAGE')）。 */
export async function createUnpublishedCast(
  request: APIRequestContext,
  token: string,
  name: string,
  storeId: string = STORE1_ID,
): Promise<string> {
  const response = await request.post("/api/casts", {
    headers: { ...STORE_HEADERS, "X-Store-ID": storeId, Authorization: `Bearer ${token}` },
    data: { name, started_on: todayInTokyo() },
  });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()).id;
}

/**
 * 応募受付 → 面接記録 → 面接済 → 採用確定 → 在籍登録を API で行い、在籍 ID を返す
 * （RECRUITMENT_VIEW / MANAGE / DECIDE と CAST_MANAGE を要する）。
 */
export async function createEnrolledHire(
  request: APIRequestContext,
  token: string,
  hire: { sourceType: "DIRECT" | "MEDIA" | "REFERRAL" | "SCOUT"; mediumId: string | null; startedOn: string },
  storeId: string = STORE1_ID,
): Promise<string> {
  const headers = { ...STORE_HEADERS, "X-Store-ID": storeId, Authorization: `Bearer ${token}` };
  const introduced = hire.sourceType === "REFERRAL" || hire.sourceType === "SCOUT";
  let response = await request.post("/api/applicants", {
    headers,
    data: {
      name: "採用効果の検証応募者",
      channel: "PHONE",
      source_type: hire.sourceType,
      medium_id: hire.mediumId,
      referrer: introduced ? "検証紹介者" : null,
    },
  });
  expect(response.status(), await response.text()).toBe(201);
  let detail = await response.json();
  const path = `/api/applicants/${detail.id}`;
  response = await request.put(`${path}/interview`, {
    headers: { ...headers, ...ifMatch(detail.version) },
    data: { interview_at: "2026-10-01T10:30:00+09:00", interviewer: "面接担当者", checklist: {} },
  });
  expect(response.status(), await response.text()).toBe(200);
  detail = await response.json();
  for (const status of ["SCREENING", "INTERVIEWED"]) {
    response = await request.post(`${path}/transitions`, {
      headers: { ...headers, ...ifMatch(detail.version) },
      data: { status, reason: "選考を進める" },
    });
    expect(response.status(), await response.text()).toBe(200);
    detail = await response.json();
  }
  response = await request.post(`${path}/decision`, {
    headers: { ...headers, ...ifMatch(detail.version) },
    data: { status: "HIRED", reason: "採用効果の検証" },
  });
  expect(response.status(), await response.text()).toBe(200);
  detail = await response.json();
  response = await request.post(`${path}/enrollment`, {
    headers: { ...headers, ...ifMatch(detail.version) },
    data: { name: "採用効果の検証在籍", started_on: hire.startedOn },
  });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()).enrollment_id;
}

/** キャストの書き込みが If-Match に載せる在籍の版。プロフィールだけの変更でも進む。 */
export async function castVersion(
  request: APIRequestContext,
  token: string,
  id: string,
  storeId: string = STORE1_ID,
): Promise<number> {
  const response = await request.get(`/api/casts/${id}`, {
    headers: { ...STORE_HEADERS, "X-Store-ID": storeId, Authorization: `Bearer ${token}` },
  });
  expect(response.status(), await response.text()).toBe(200);
  return (await response.json()).version;
}

export async function setCastPublication(
  request: APIRequestContext,
  token: string,
  id: string,
  publicationStatus: "PUBLISHED" | "UNPUBLISHED",
  storeId: string = STORE1_ID,
): Promise<void> {
  const version = await castVersion(request, token, id, storeId);
  const response = await request.patch(`/api/casts/${id}/publication`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
      ...ifMatch(version),
    },
    data: { publication_status: publicationStatus },
  });
  expect(response.status(), await response.text()).toBe(200);
}

export async function createCast(
  request: APIRequestContext,
  token: string,
  name: string,
  storeId: string = STORE1_ID,
): Promise<string> {
  const id = await createUnpublishedCast(request, token, name, storeId);
  await setCastPublication(request, token, id, "PUBLISHED", storeId);
  return id;
}

export async function renameCast(request: APIRequestContext, token: string, id: string, name: string): Promise<void> {
  const version = await castVersion(request, token, id);
  const response = await request.put(`/api/casts/${id}`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) }, data: { name },
  });
  expect(response.status(), await response.text()).toBe(200);
}

export async function resumeCast(request: APIRequestContext, token: string, id: string): Promise<void> {
  const version = await castVersion(request, token, id);
  const response = await request.post(`/api/casts/${id}/resumption`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) },
  });
  expect(response.status(), await response.text()).toBe(200);
}

export async function castStatusHistory(request: APIRequestContext, token: string, id: string): Promise<{ content: { id: string; actor_id: number; new_status: string }[] }> {
  const response = await request.get(`/api/casts/${id}/status-histories`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
  });
  expect(response.status(), await response.text()).toBe(200);
  return response.json();
}

/** キャストを削除する（DELETE /api/casts/{id}, hasAuthority('CAST_MANAGE')）。 */
export async function deleteCast(
  request: APIRequestContext,
  token: string,
  id: string,
  storeId: string = STORE1_ID,
): Promise<void> {
  const version = await castVersion(request, token, id, storeId);
  const res = await request.delete(`/api/casts/${id}`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
      ...ifMatch(version),
    },
  });
  if (!res.ok()) {
    throw new Error(`delete cast failed: ${res.status()} ${await res.text()}`);
  }
}

/** カスタムフィールド定義作成パラメータ（JSON キーは snake_case で送信する）。 */
export interface CreateCastFieldDefinitionParams {
  key: string;
  label: string;
  isPublic: boolean;
}

/** 定義の変更は CAST_FIELD_DEF_MANAGE を要する。 */
export async function createCastFieldDefinition(
  request: APIRequestContext,
  token: string,
  params: CreateCastFieldDefinitionParams,
): Promise<string> {
  const res = await request.post("/api/casts/fields", {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
    data: { key: params.key, label: params.label, is_public: params.isPublic },
  });
  expect(res.status(), await res.text()).toBe(201);
  const body = await res.json();
  return body.id as string;
}

export async function deleteCastFieldDefinition(
  request: APIRequestContext,
  token: string,
  id: string,
): Promise<void> {
  const version = await castFieldDefinitionVersion(request, token, id);
  const res = await request.delete(`/api/casts/fields/${id}`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) },
  });
  expect(res.status(), await res.text()).toBe(204);
}

export type CastFieldDefinition = {
  id: string;
  key: string;
  label: string;
  is_public: boolean;
  display_order: number;
  version: number;
};

/** 定義の書き込みが If-Match に載せる定義の版。単体の読み口が無いので一覧から引く。 */
export async function castFieldDefinitionVersion(
  request: APIRequestContext,
  token: string,
  id: string,
  storeId: string = STORE1_ID,
): Promise<number> {
  const definition = (await listCastFieldDefinitions(request, token, storeId)).find(
    (row) => row.id === id,
  );
  if (!definition) throw new Error(`cast field definition not found: ${id}`);
  return definition.version;
}

export async function listCastFieldDefinitions(
  request: APIRequestContext,
  token: string,
  storeId: string = STORE1_ID,
): Promise<CastFieldDefinition[]> {
  const response = await request.get("/api/casts/fields", {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
    },
  });
  expect(response.status(), await response.text()).toBe(200);
  return response.json();
}

export async function updateCastFieldDefinition(request: APIRequestContext, token: string, id: string, data: { label?: string; display_order?: number; is_public?: boolean }): Promise<CastFieldDefinition> {
  const version = await castFieldDefinitionVersion(request, token, id);
  const response = await request.put(`/api/casts/fields/${id}`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) }, data,
  });
  expect(response.status(), await response.text()).toBe(200);
  return response.json();
}

export async function setCastCustomFields(request: APIRequestContext, token: string, id: string, values: Record<string, string>): Promise<void> {
  const version = await castVersion(request, token, id);
  const response = await request.put(`/api/casts/${id}`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) }, data: { custom_fields: values },
  });
  expect(response.status(), await response.text()).toBe(200);
}

export async function getCastCustomFields(request: APIRequestContext, token: string, id: string): Promise<Record<string, string>> {
  const response = await request.get(`/api/casts/${id}`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
  });
  expect(response.status(), await response.text()).toBe(200);
  return (await response.json()).custom_fields;
}

export async function castFieldSnapshots(request: APIRequestContext, token: string, id: string): Promise<{content: {id: string; actor_id: number; custom_fields: Record<string, string>}[]}> {
  const response = await request.get(`/api/casts/${id}/snapshots`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
  });
  expect(response.status(), await response.text()).toBe(200);
  return response.json();
}

/** シフト作成パラメータ（JSON キーは snake_case で送信する）。 */
export interface CreateShiftParams {
  castId: string;
  workDate: string;
  startTime: string;
  endTime: string;
  status: string;
}

export async function listShifts(
  request: APIRequestContext,
  token: string,
  from: string,
  to: string,
): Promise<{ id: string }[]> {
  const response = await request.get("/api/shifts", {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
    params: { from, to },
  });
  expect(response.status(), await response.text()).toBe(200);
  return response.json();
}

/** シフトを作成し id を返す（POST /api/shifts, hasAuthority('PERM_SHIFT_MANAGE')）。 */
export async function createShift(
  request: APIRequestContext,
  token: string,
  params: CreateShiftParams,
): Promise<string> {
  const res = await request.post("/api/shifts", {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
    data: {
      cast_id: params.castId,
      work_date: params.workDate,
      start_time: params.startTime,
      end_time: params.endTime,
      status: params.status,
    },
  });
  if (!res.ok()) {
    throw new Error(`create shift failed: ${res.status()} ${await res.text()}`);
  }
  const body = await res.json();
  return body.id as string;
}

/**
 * シフトの今の版。詳細は版を載せないので、詳細で勤務日を引き、その日の一覧の行から読む。
 * 書き込みの補助はこれで最新の版を送る — 古い版の 412 を確かめる手順は版を自分で持つ。
 */
export async function shiftVersion(
  request: APIRequestContext,
  token: string,
  id: string,
): Promise<number> {
  const headers = { ...STORE_HEADERS, Authorization: `Bearer ${token}` };
  const detail = await request.get(`/api/shifts/${id}`, { headers });
  expect(detail.status(), await detail.text()).toBe(200);
  const { work_date } = await detail.json();
  const list = await request.get("/api/shifts", {
    headers,
    params: { from: work_date, to: work_date },
  });
  expect(list.status(), await list.text()).toBe(200);
  const rows: { id: string; version: number }[] = await list.json();
  return rows.find((row) => row.id === id)!.version;
}

/** シフトを削除する（DELETE /api/shifts/{id}, hasAuthority('PERM_SHIFT_MANAGE')）。 */
export async function deleteShift(
  request: APIRequestContext,
  token: string,
  id: string,
): Promise<void> {
  const version = await shiftVersion(request, token, id);
  const res = await request.delete(`/api/shifts/${id}`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) },
  });
  if (!res.ok()) {
    throw new Error(`delete shift failed: ${res.status()} ${await res.text()}`);
  }
}

/** キャスト招待を発行し token を返す（POST /api/casts/{id}/invitation, hasAuthority('PERM_CAST_INVITE')）。 */
export async function issueCastInvitation(
  request: APIRequestContext,
  token: string,
  castId: string,
  storeId: string = STORE1_ID,
): Promise<string> {
  const res = await request.post(`/api/casts/${castId}/invitation`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
    },
  });
  if (!res.ok()) {
    throw new Error(
      `issue cast invitation failed: ${res.status()} ${await res.text()}`,
    );
  }
  const body = await res.json();
  return body.token as string;
}

/**
 * キャスト招待を新規登録で受諾し、CAST 用のグループ共通アカウントを作成する
 * （POST /api/cast-invitations/acceptance, PermitAll）。
 * トークンはパスではなく本文で送る（パスはアクセスログに残るため）。
 * X-Store-ID は付けない（店舗を X-Store-ID から受け取るのは @CurrentStore を宣言する handler だけで、この端点は宣言しない）。
 */
export async function acceptCastInvitation(
  request: APIRequestContext,
  invitationToken: string,
  email: string,
  password: string,
  displayName: string,
): Promise<void> {
  const res = await request.post("/api/cast-invitations/acceptance", {
    data: {
      token: invitationToken,
      email,
      password,
      display_name: displayName,
    },
  });
  if (!res.ok()) {
    throw new Error(
      `accept cast invitation failed: ${res.status()} ${await res.text()}`,
    );
  }
}

/** 出勤希望の今の版。店舗側の一覧（状態を問わない）の行から読む。 */
export async function shiftRequestVersion(
  request: APIRequestContext,
  token: string,
  id: string,
): Promise<number> {
  const res = await request.get("/api/shift-requests", {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
  });
  expect(res.status(), await res.text()).toBe(200);
  const rows: { id: string; version: number }[] = await res.json();
  return rows.find((row) => row.id === id)!.version;
}

/** 出勤希望を承認する（POST /api/shift-requests/{id}/approval, hasAuthority('PERM_SHIFT_MANAGE')）。 */
export async function approveShiftRequest(
  request: APIRequestContext,
  token: string,
  id: string,
  published?: boolean,
): Promise<{ shift_id: string }> {
  const version = await shiftRequestVersion(request, token, id);
  const res = await request.post(`/api/shift-requests/${id}/approval`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) },
    ...(published === undefined ? {} : { data: { published } }),
  });
  expect(res.status(), await res.text()).toBe(200);
  return res.json();
}

/** 会員を自助登録し会員コードを返す（POST /api/members, 匿名）。 */
export async function registerMember(
  request: APIRequestContext,
  email: string,
  password: string,
  displayName: string,
): Promise<string> {
  const res = await request.post("/api/members", {
    data: { email, password, display_name: displayName },
  });
  if (!res.ok()) {
    throw new Error(
      `register member failed: ${res.status()} ${await res.text()}`,
    );
  }
  const body = await res.json();
  return body.member_code as string;
}

/** 電子メールで会員を引き、会員 ID を返す（GET /api/members?search=, MEMBER_VIEW）。 */
export async function memberIdOf(
  request: APIRequestContext,
  token: string,
  email: string,
) {
  const response = await request.get("/api/members", {
    headers: { Authorization: `Bearer ${token}` },
    params: { search: email },
  });
  expect(response.status()).toBe(200);
  const rows = (await response.json()).content as { id: number }[];
  expect(rows).toHaveLength(1);
  return String(rows[0].id);
}

/** 職員が読む会員行の版（GET /api/members/{id}, MEMBER_VIEW）。代行退会の If-Match に送る。 */
export async function memberVersionOf(
  request: APIRequestContext,
  token: string,
  memberId: string,
) {
  const response = await request.get(`/api/members/${memberId}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  expect(response.status(), await response.text()).toBe(200);
  return (await response.json()).version as number;
}

/** 会員本人が読む自分の会員行の版（GET /api/me/member）。本人退会の If-Match に送る。 */
export async function ownMemberVersion(request: APIRequestContext, memberToken: string) {
  const response = await request.get("/api/me/member", {
    headers: { Authorization: `Bearer ${memberToken}` },
  });
  expect(response.status(), await response.text()).toBe(200);
  return (await response.json()).version as number;
}

/** 顧客を作成し id を返す（POST /api/customers, hasAuthority('CUSTOMER_MANAGE')）。 */
export async function createCustomer(
  request: APIRequestContext,
  token: string,
  name: string,
  contacts: { type: "PHONE" | "EMAIL" | "LINE"; value: string }[] = [],
): Promise<string> {
  const res = await request.post("/api/customers", {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
    data: { name, contacts },
  });
  if (!res.ok()) {
    throw new Error(
      `create customer failed: ${res.status()} ${await res.text()}`,
    );
  }
  const body = await res.json();
  return body.id as string;
}

export async function adjustCustomerPoints(
  request: APIRequestContext,
  token: string,
  customerId: string,
  delta: number,
  reason: string,
  storeId: string = STORE1_ID,
): Promise<void> {
  const response = await request.post(
    `/api/customers/${customerId}/point-adjustments`,
    {
      headers: {
        ...STORE_HEADERS,
        "X-Store-ID": storeId,
        Authorization: `Bearer ${token}`,
      },
      data: { delta, reason, idempotency_key: crypto.randomUUID() },
    },
  );
  expect(response.status()).toBe(200);
}

export async function updateCustomer(
  request: APIRequestContext,
  token: string,
  id: string,
  data: {
    name?: string;
    address?: string;
    building_name?: string;
    landmark?: string;
    classification?: string;
    has_pet?: boolean;
    usage_areas?: string;
    ng_type?: string;
    ng_content?: string;
  },
): Promise<void> {
  const version = await customerVersion(request, token, id);
  const response = await request.put(`/api/customers/${id}`, {
    headers: {
      ...STORE_HEADERS,
      Authorization: `Bearer ${token}`,
      ...ifMatch(version),
    },
    data,
  });
  if (!response.ok())
    throw new Error(
      `顧客の更新に失敗しました: ${response.status()} ${await response.text()}`,
    );
}

/** 顧客の今の版。顧客の更新と削除は、この版を If-Match で送る。 */
export async function customerVersion(
  request: APIRequestContext,
  token: string,
  id: string,
): Promise<number> {
  const response = await request.get(`/api/customers/${id}`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
  });
  if (!response.ok())
    throw new Error(
      `顧客の照会に失敗しました: ${response.status()} ${await response.text()}`,
    );
  return (await response.json()).version as number;
}

/** 有効な連絡先の今の版。連絡先への書き込みは、この版を If-Match で送る。 */
export async function contactVersion(
  request: APIRequestContext,
  token: string,
  customerId: string,
  contactId: string,
): Promise<number> {
  const response = await request.get(`/api/customers/${customerId}/contacts`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
    params: { size: 100 },
  });
  if (!response.ok())
    throw new Error(
      `連絡先の照会に失敗しました: ${response.status()} ${await response.text()}`,
    );
  const contact = (
    (await response.json()).content as { id: string; version: number }[]
  ).find((row) => row.id === contactId);
  if (!contact) throw new Error(`連絡先 ${contactId} が見つかりません`);
  return contact.version;
}

/** 顧客へ非優先の連絡先を追加する。 */
export async function addCustomerContact(
  request: APIRequestContext,
  token: string,
  id: string,
  type: "PHONE" | "EMAIL" | "LINE",
  value: string,
): Promise<string> {
  const response = await request.post(`/api/customers/${id}/contacts`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
    data: { type, value },
  });
  if (!response.ok())
    throw new Error(
      `連絡先の追加に失敗しました: ${response.status()} ${await response.text()}`,
    );
  return (await response.json()).id as string;
}

/** 連絡先を同じ種類の優先にする。前の優先は同じ操作で外れる。 */
export async function preferCustomerContact(
  request: APIRequestContext,
  token: string,
  customerId: string,
  contactId: string,
): Promise<void> {
  const version = await contactVersion(request, token, customerId, contactId);
  const response = await request.put(
    `/api/customers/${customerId}/contacts/${contactId}/preference`,
    {
      headers: {
        ...STORE_HEADERS,
        Authorization: `Bearer ${token}`,
        ...ifMatch(version),
      },
    },
  );
  if (response.status() !== 204)
    throw new Error(
      `優先連絡先の更新に失敗しました: ${response.status()} ${await response.text()}`,
    );
}

/** 顧客を削除する（DELETE /api/customers/{id}, hasAuthority('CUSTOMER_MANAGE')）。 */
export async function deleteCustomer(
  request: APIRequestContext,
  token: string,
  id: string,
): Promise<void> {
  const version = await customerVersion(request, token, id);
  const res = await request.delete(`/api/customers/${id}`, {
    headers: {
      ...STORE_HEADERS,
      Authorization: `Bearer ${token}`,
      ...ifMatch(version),
    },
  });
  if (!res.ok()) {
    throw new Error(
      `delete customer failed: ${res.status()} ${await res.text()}`,
    );
  }
}

/** 会員コードを顧客台帳へ紐づける（POST /api/customers/{id}/member-link）。 */
export async function linkMemberToCustomer(
  request: APIRequestContext,
  token: string,
  customerId: string,
  memberCode: string,
  operation?: { expected_link_id: string; operation_reason: string },
): Promise<void> {
  const res = await request.post(
    `/api/customers/${customerId}/member-link`,
    {
      headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
      data: { member_code: memberCode, ...operation },
    },
  );
  if (!res.ok()) {
    throw new Error(`link member failed: ${res.status()} ${await res.text()}`);
  }
}

/**
 * 予約申請を理由付きで謝絶する（POST /api/order-applications/{id}/refusal,
 * hasAuthority('ORDER_MANAGE')）。申請行は終端（DECLINED）で残り続けるが、受付箱からは外れる。
 */
export async function declineApplication(
  request: APIRequestContext,
  token: string,
  id: string,
  reason: string,
): Promise<void> {
  const version = await getApplicationVersion(request, token, id);
  const res = await request.post(
    `/api/order-applications/${id}/refusal`,
    {
      headers: {
        ...STORE_HEADERS,
        Authorization: `Bearer ${token}`,
        ...ifMatch(version),
      },
      data: { reason },
    },
  );
  if (!res.ok()) {
    throw new Error(
      `refuse application failed: ${res.status()} ${await res.text()}`,
    );
  }
}

/** 予約申請の詳細から、決定・謝絶の If-Match に載せる版を読む。 */
export async function getApplicationVersion(
  request: APIRequestContext,
  token: string,
  id: string,
  storeId: string = STORE1_ID,
): Promise<number> {
  const response = await request.get(`/api/order-applications/${id}`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
    },
  });
  expect(response.status(), await response.text()).toBe(200);
  return (await response.json()).version;
}

export async function getOrder(
  request: APIRequestContext,
  token: string,
  storeId: string,
  id: string,
): Promise<{
  id: string;
  customer_id: string | null;
  contact_snapshot: {
    name: string | null;
    phone_number: string | null;
    email: string | null;
    line_id: string | null;
  };
  business_date: string;
  completed_at?: string;
  version: number;
  total_fee: number;
  accrued_remuneration: number;
  fee_lines: { kind: string; amount: number; system_owned: boolean }[];
}> {
  const response = await request.get(`${APP_URL}/api/orders/${id}`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
    },
  });
  expect(response.ok()).toBeTruthy();
  return response.json();
}

/**
 * 確定済みの受注を理由付きで取消す（POST /api/orders/{id}/cancellation,
 * hasAuthority('ORDER_MANAGE')）。
 *
 * 受注を消す口は無い（ADR 0013 — 誤登録も行を消さず取消として残す）ので、後片付けはこれが終端になる。
 * 行そのものは共有の店舗に残り続けるが、対応が要る群からは外れるので後続のシナリオを妨げない。
 */
export async function cancelOrder(
  request: APIRequestContext,
  token: string,
  id: string,
  reason: string,
  storeId: string = STORE1_ID,
): Promise<void> {
  const order = await getOrder(request, token, storeId, id);
  const res = await request.post(`/api/orders/${id}/cancellation`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
      ...ifMatch(order.version),
    },
    data: { reason },
  });
  if (!res.ok()) {
    throw new Error(`cancel order failed: ${res.status()} ${await res.text()}`);
  }
}

export async function loginUser(
  request: APIRequestContext,
  email: string,
  password: string,
): Promise<string> {
  const response = await request.post("/api/auth/login", {
    data: { email, password },
  });
  expect(response.ok()).toBeTruthy();
  return (await response.json()).token;
}

/**
 * ブラウザ文脈と cookie を共有する要求でログインし、リフレッシュ cookie をそのブラウザに置く。
 * ログイン画面はログイン済みなら着地先へ移るため、同じブラウザで別のアカウントにログインした状況はこれで作る。
 */
export async function loginInBrowser(page: Page, email: string, password: string): Promise<void> {
  const res = await page.context().request.post(`${APP_URL}/api/auth/login`, {
    data: { email, password },
  });
  expect(res.status(), await res.text()).toBe(200);
}

/** 本人のパスワードを変更する（PUT /api/me/password）。資格情報の版が増え、既存のセッションはすべて失効する。 */
export async function changeOwnPassword(
  request: APIRequestContext,
  email: string,
  currentPassword: string,
  newPassword: string,
): Promise<void> {
  const token = await loginUser(request, email, currentPassword);
  const res = await request.put("/api/me/password", {
    headers: { Authorization: `Bearer ${token}` },
    data: { current_password: currentPassword, new_password: newPassword },
  });
  expect(res.status(), await res.text()).toBeLessThan(300);
}

export async function getAuthorizedStores(
  request: APIRequestContext,
  token: string,
): Promise<{ id: number; name: string }[]> {
  const response = await request.get("/api/stores/me", {
    headers: { Authorization: `Bearer ${token}` },
  });
  expect(response.ok()).toBeTruthy();
  return response.json();
}

/** 既存の CAST アカウントの資格情報を添えて招待を受諾する（匿名の一回の要求で、トークンは発行されない）。 */
export async function acceptExistingCastInvitation(
  request: APIRequestContext,
  invitation: string,
  email: string,
  password: string,
): Promise<void> {
  const response = await request.post(
    "/api/cast-invitations/acceptance/existing",
    { data: { token: invitation, email, password } },
  );
  expect(response.ok()).toBeTruthy();
}

export async function withdrawCast(
  request: APIRequestContext,
  token: string,
  castId: string,
  storeId: string = STORE1_ID,
): Promise<void> {
  const version = await castVersion(request, token, castId, storeId);
  const response = await request.post(`/api/casts/${castId}/withdrawal`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
      ...ifMatch(version),
    },
  });
  expect(response.status(), await response.text()).toBe(200);
}

export async function suspendCast(
  request: APIRequestContext,
  token: string,
  castId: string,
  storeId: string = STORE1_ID,
): Promise<void> {
  const version = await castVersion(request, token, castId, storeId);
  const response = await request.post(`/api/casts/${castId}/suspension`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
      ...ifMatch(version),
    },
  });
  expect(response.status()).toBe(200);
}

export async function correctOrderExtension(
  request: APIRequestContext,
  token: string,
  orderId: string,
  reason: string,
  storeId: string = STORE1_ID,
): Promise<void> {
  const order = await getOrder(request, token, storeId, orderId);
  const headers = {
    ...STORE_HEADERS,
    "X-Store-ID": storeId,
    Authorization: `Bearer ${token}`,
    ...ifMatch(order.version),
  };
  const data = {
    reason,
    fee_lines: [{ kind: "EXTENSION", name: "追加延長", duration_minutes: 30, amount: 4000, remuneration: 2000 }],
  };
  const preview = await request.post(`/api/orders/${orderId}/correction-preview`, { headers, data });
  expect(preview.status(), await preview.text()).toBe(200);
  const response = await request.post(`/api/orders/${orderId}/corrections`, {
    headers,
    data: { ...data, confirmation_token: (await preview.json()).confirmation_token },
  });
  expect(response.status(), await response.text()).toBe(201);
}

export async function createSpecialService(
  request: APIRequestContext,
  token: string,
  name: string,
  storeId: string = STORE1_ID,
): Promise<string> {
  const response = await request.post("/api/services", {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
    },
    data: {
      kind: "SPECIAL_SERVICE",
      name,
      charge_type: "PAID",
      price: 2000,
      remuneration: 1500,
    },
  });
  expect(response.status()).toBe(201);
  return (await response.json()).id;
}

export async function reviseSpecialService(
  request: APIRequestContext,
  token: string,
  id: string,
  name: string,
): Promise<void> {
  const response = await request.put(`/api/services/${id}`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(1) },
    data: {
      name,
      charge_type: "FREE",
      price: 0,
      remuneration: 0,
    },
  });
  expect(response.status()).toBe(200);
}

export async function createCourse(
  request: APIRequestContext,
  token: string,
  name: string,
  storeId: string = STORE1_ID,
): Promise<string> {
  const response = await request.post("/api/services", {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
    },
    data: {
      kind: "COURSE",
      name,
      duration_minutes: 60,
      price: 12000,
      remuneration: 7000,
    },
  });
  expect(response.status()).toBe(201);
  return (await response.json()).id;
}

export async function submitConfirmedStoreRequest(
  request: APIRequestContext,
  token: string,
  previewPath: string,
  path: string,
  data: object,
  options: { method?: "post" | "put"; storeId?: string; version?: number } = {},
): Promise<APIResponse> {
  const { method = "post", storeId = STORE1_ID, version } = options;
  const headers = {
    ...STORE_HEADERS,
    "X-Store-ID": storeId,
    Authorization: `Bearer ${token}`,
    ...(version === undefined ? {} : ifMatch(version)),
  };
  const preview = await request.post(previewPath, { headers, data });
  expect(preview.status(), await preview.text()).toBe(200);
  const response = await request[method](path, {
    headers,
    data: {
      ...data,
      confirmation_token: (await preview.json()).confirmation_token,
    },
  });
  expect(response.ok(), await response.text()).toBeTruthy();
  return response;
}

export async function getOrderReceptionists(
  request: APIRequestContext,
  token: string,
): Promise<{ id: number }[]> {
  const response = await request.get("/api/orders/receptionists", {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
  });
  expect(response.status()).toBe(200);
  return response.json();
}

export async function createAgreedOrder(
  request: APIRequestContext,
  token: string,
  castId: string,
  courseId: string,
  customerName: string,
  options: { storeId?: string; businessDate?: string } = {},
): Promise<string> {
  const data = {
    cast_id: castId,
    course_id: courseId,
    customer_selection: { mode: "NONE" },
    contact_snapshot: { name: customerName },
    business_date:
      options.businessDate ??
      new Intl.DateTimeFormat("en-CA", {
        timeZone: "Asia/Tokyo",
      }).format(new Date()),
  };
  const result = await submitConfirmedStoreRequest(
    request,
    token,
    "/api/orders/preview",
    "/api/orders",
    data,
    { storeId: options.storeId },
  );
  expect(result.status()).toBe(201);
  return (await result.json()).id;
}

export async function completeAgreedOrder(
  request: APIRequestContext,
  token: string,
  id: string,
  storeId: string = STORE1_ID,
): Promise<void> {
  const order = await getOrder(request, token, storeId, id);
  await submitConfirmedStoreRequest(
    request,
    token,
    `/api/orders/${id}/completion-preview`,
    `/api/orders/${id}/completion`,
    { fee_lines: [] },
    { storeId, version: order.version },
  );
}

export async function invalidateOrder(
  request: APIRequestContext,
  token: string,
  id: string,
  reason: string,
  storeId: string = STORE1_ID,
): Promise<void> {
  const headers = { ...STORE_HEADERS, "X-Store-ID": storeId, Authorization: `Bearer ${token}` };
  const order = await getOrder(request, token, storeId, id);
  const result = await request.post(
    `/api/orders/${id}/completion-invalidation`,
    { headers: { ...headers, ...ifMatch(order.version) }, data: { reason } },
  );
  expect(result.status()).toBe(201);
}

/** 現在の会員関連を照会する。 */
export async function currentCustomerMemberLink(
  request: APIRequestContext,
  token: string,
  customerId: string,
) {
  const response = await request.get(
    `/api/customers/${customerId}/member-link`,
    {
      headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
    },
  );
  if (!response.ok())
    throw new Error(`関連照会に失敗しました: ${response.status()}`);
  return response.json();
}

/** 有効な区間を、その版を If-Match に載せて理由付きで解除し、204 を確認する。 */
export async function releaseCustomerMemberLink(
  request: APIRequestContext,
  token: string,
  customerId: string,
  link: { id: string; version: number },
  reason: string,
): Promise<void> {
  const response = await request.post(
    `/api/customers/${customerId}/member-link/${link.id}/releases`,
    {
      headers: {
        ...STORE_HEADERS,
        Authorization: `Bearer ${token}`,
        ...ifMatch(link.version),
      },
      data: { operation_reason: reason },
    },
  );
  expect(response.status(), await response.text()).toBe(204);
}

/** 会員関連の区間履歴の先頭ページを照会する。 */
export async function customerMemberLinkHistory(
  request: APIRequestContext,
  token: string,
  customerId: string,
) {
  const response = await request.get(
    `/api/customers/${customerId}/member-link/history`,
    {
      headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
    },
  );
  if (!response.ok())
    throw new Error(`関連履歴の照会に失敗しました: ${response.status()}`);
  return response.json();
}

/** 使い捨てスタックで、既定ロールを変更せず検証用の権限集合を作る。 */
export async function createPermissionRole(request: APIRequestContext, token: string, name: string, permissions: string[]): Promise<number> {
  const response = await request.post('/api/roles', { headers: { Authorization: `Bearer ${token}` }, data: { name, permissions } });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()).id;
}

/** 作成者が授権されている店舗をすべて選ぶ。画面の「すべて選択」と同じく、その時点の店舗だけを含む。 */
export async function authorizedStoreIds(request: APIRequestContext, token: string): Promise<number[]> {
  return (await getAuthorizedStores(request, token)).map((store) => store.id);
}

/** 検証専用スタッフを作り、既存アカウントの授権に影響を与えない。店舗は明示した集合だけを授ける。 */
export async function createStaffFixture(request: APIRequestContext, token: string, email: string, password: string, roleIds: number[], storeIds: number[]): Promise<number> {
  return createStaffAccount(request, token, { email, password, displayName: '検証担当', roleIds, storeIds });
}

/** 定期処理を実行するサービス ID を作り、id を返す。定期処理は店舗集合で店舗のデータを絞るため、処理させる店舗を明示する。 */
export async function createServiceIdentity(request: APIRequestContext, token: string, displayName: string, roleIds: number[], storeIds: number[]): Promise<number> {
  const response = await request.post('/api/service-identities', { headers: { Authorization: `Bearer ${token}` }, data: { display_name: displayName, role_ids: roleIds, store_ids: storeIds } });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()).id;
}

/** サービス ID の現在の版（GET /service-identities/{id}, PERM_SERVICE_ID_MANAGE）。停止・再開の If-Match に送る。 */
export async function serviceIdentityVersion(request: APIRequestContext, token: string, id: number): Promise<number> {
  const response = await request.get(`/api/service-identities/${id}`, { headers: { Authorization: `Bearer ${token}` } });
  expect(response.status(), await response.text()).toBe(200);
  return (await response.json()).version;
}

/** 表示名を指定し、個別店舗に授権した従業員を作る（POST /staff, PERM_STAFF_MANAGE）。 */
export async function createStaffAccount(request: APIRequestContext, token: string, staff: { email: string; password: string; displayName: string; roleIds: number[]; storeIds: number[] }): Promise<number> {
  const response = await request.post('/api/staff', { headers: { Authorization: `Bearer ${token}` }, data: { email: staff.email, password: staff.password, display_name: staff.displayName, role_ids: staff.roleIds, store_ids: staff.storeIds } });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()).id;
}

/** 店舗を登録する（POST /stores, PERM_STORE_MANAGE）。 */
export async function createStore(request: APIRequestContext, token: string, store: { name: string; short_name: string; domain: string }): Promise<void> {
  const response = await request.post('/api/stores', { headers: { Authorization: `Bearer ${token}` }, data: store });
  expect(response.status(), await response.text()).toBe(201);
}

/** ロール名から id を引く（GET /roles, PERM_ROLE_MANAGE）。 */
export async function findRoleIdByName(request: APIRequestContext, token: string, name: string): Promise<number> {
  const response = await request.get('/api/roles', { headers: { Authorization: `Bearer ${token}` } });
  expect(response.status()).toBe(200);
  const role = ((await response.json()) as { id: number; name: string }[]).find((row) => row.name === name);
  expect(role, `ロール ${name} がありません`).toBeDefined();
  return role!.id;
}

/** 店舗の現在の版（GET /stores/{id}, PERM_STORE_MANAGE）。店舗の更新・削除・稼働の If-Match に送る。 */
export async function storeVersion(request: APIRequestContext, token: string, id: string): Promise<number> {
  const response = await request.get(`/api/stores/${id}`, { headers: { Authorization: `Bearer ${token}` } });
  expect(response.status(), await response.text()).toBe(200);
  return (await response.json()).version;
}

/** システム設定の現在の版（GET /system-configs, PERM_SYSTEM_CONFIG_MANAGE）。設定の更新の If-Match に送る。 */
export async function systemConfigVersion(request: APIRequestContext, token: string, key: string): Promise<number> {
  const response = await request.get('/api/system-configs', { headers: { Authorization: `Bearer ${token}` } });
  expect(response.status(), await response.text()).toBe(200);
  const config = ((await response.json()) as { config_key: string; version: number }[]).find((row) => row.config_key === key);
  expect(config, `設定 ${key} がありません`).toBeDefined();
  return config!.version;
}

/** 店舗ドメインから id を引く（GET /stores, PERM_STORE_MANAGE）。検索は部分一致のため、ドメインの完全一致で選び直す。 */
export async function findStoreIdByDomain(request: APIRequestContext, token: string, domain: string): Promise<string> {
  const response = await request.get('/api/stores', { headers: { Authorization: `Bearer ${token}` }, params: { search: domain } });
  expect(response.status()).toBe(200);
  const store = ((await response.json()).content as { id: string; domain: string }[]).find((row) => row.domain === domain);
  expect(store, `店舗 ${domain} がありません`).toBeDefined();
  return store!.id;
}

/** 現行同意文面で業務連絡を許可したゲスト申請を隔離テスト用に作る。 */
export async function createConsentingGuestApplication(
  request: APIRequestContext,
  email: string,
): Promise<string> {
  const consent = await request.get('/api/order-applications/public/contact-consent', { headers: STORE_HEADERS });
  expect(consent.status()).toBe(200);
  const response = await request.post('/api/order-applications/public', {
    headers: STORE_HEADERS,
    data: {
      business_date: new Date(Date.now() + 86400000).toISOString().slice(0, 10),
      pax: 1,
      contact_snapshot: { name: '通知検証ゲスト', email },
      contact_consent: { version: (await consent.json()).version, business_allowed: true, marketing_allowed: false },
    },
  });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()).id;
}

export async function updateCustomerContact(
  request: APIRequestContext,
  token: string,
  customerId: string,
  contactId: string,
  type: "PHONE" | "EMAIL" | "LINE",
  value: string,
): Promise<void> {
  const version = await contactVersion(request, token, customerId, contactId);
  const response = await request.put(
    `/api/customers/${customerId}/contacts/${contactId}`,
    {
      headers: {
        ...STORE_HEADERS,
        Authorization: `Bearer ${token}`,
        ...ifMatch(version),
      },
      data: { type, value },
    },
  );
  expect(response.status()).toBe(200);
}

export async function changeCustomerContactPermission(
  request: APIRequestContext,
  token: string,
  customerId: string,
  contactId: string,
  purpose: "BUSINESS" | "MARKETING",
  status: "UNKNOWN" | "ALLOWED" | "DENIED",
  source: string,
  reason: string,
): Promise<void> {
  const version = await contactVersion(request, token, customerId, contactId);
  const response = await request.put(
    `/api/customers/${customerId}/contacts/${contactId}/permissions/${purpose}`,
    {
      headers: {
        ...STORE_HEADERS,
        Authorization: `Bearer ${token}`,
        ...ifMatch(version),
      },
      data: { status, source, reason },
    },
  );
  expect(response.status()).toBe(200);
}

export async function deleteCustomerContact(
  request: APIRequestContext,
  token: string,
  customerId: string,
  contactId: string,
): Promise<void> {
  const version = await contactVersion(request, token, customerId, contactId);
  const response = await request.delete(
    `/api/customers/${customerId}/contacts/${contactId}`,
    {
      headers: {
        ...STORE_HEADERS,
        Authorization: `Bearer ${token}`,
        ...ifMatch(version),
      },
    },
  );
  expect(response.status()).toBe(204);
}

export type AuditEventSummary = {
  id: number;
  actor_id: number;
  actor_type: string;
  store_id: number | null;
  target_id: string;
  target_type: string;
  result: string;
  source_type?: string;
  source_id?: string;
};

export async function listAuditEvents(
  request: APIRequestContext,
  token: string,
  action: string,
): Promise<{ content: AuditEventSummary[]; page: { total_elements: number } }> {
  const response = await request.get("/api/audit-events", {
    headers: { Authorization: `Bearer ${token}` },
    params: { action, size: 100 },
  });
  expect(response.status()).toBe(200);
  return response.json();
}

export async function getAuditEvent(
  request: APIRequestContext,
  token: string,
  id: number,
): Promise<{
  event: AuditEventSummary;
  before_values: Record<string, string>;
  after_values: Record<string, string>;
}> {
  const response = await request.get(`/api/audit-events/${id}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  expect(response.status()).toBe(200);
  return response.json();
}

export async function mergeCustomers(
  request: APIRequestContext,
  token: string,
  survivingId: string,
  mergedId: string,
  reason: string,
): Promise<void> {
  const headers = { ...STORE_HEADERS, Authorization: `Bearer ${token}` };
  const preview = await request.post(
    `/api/customers/${survivingId}/merge-preview`,
    { headers, data: { merged_customer_id: mergedId } },
  );
  expect(preview.status()).toBe(200);
  const selected = await preview.json();
  const response = await request.post(
    `/api/customers/${survivingId}/merges`,
    {
      headers,
      data: {
        merged_customer_id: mergedId,
        preview_token: selected.preview_token,
        profile: selected.profile,
        preferred_contacts: selected.preferred_contacts,
        warnings_acknowledged: true,
        operation_reason: reason,
      },
    },
  );
  expect(response.status()).toBe(200);
}

export async function submitCastShiftRequest(
  request: APIRequestContext,
  token: string,
  data: {
    store_id: number;
    work_date: string;
    start_time: string;
    end_time: string;
    note?: string;
  },
): Promise<{ id: string }> {
  const res = await request.post("/api/me/shift-requests", {
    headers: { Authorization: `Bearer ${token}` },
    data,
  });
  expect(res.status(), await res.text()).toBe(201);
  return res.json();
}

export async function submitCastShiftChangeRequest(
  request: APIRequestContext,
  token: string,
  data: {
    shift_id: string;
    work_date: string;
    start_time: string;
    end_time: string;
    note?: string;
  },
): Promise<{ id: string }> {
  const res = await request.post("/api/me/shift-requests/changes", {
    headers: { Authorization: `Bearer ${token}` },
    data,
  });
  expect(res.status(), await res.text()).toBe(201);
  return res.json();
}

export async function declineShiftRequest(
  request: APIRequestContext,
  token: string,
  id: string,
): Promise<void> {
  const version = await shiftRequestVersion(request, token, id);
  const res = await request.post(`/api/shift-requests/${id}/rejection`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) },
  });
  expect(res.status(), await res.text()).toBe(200);
}

export async function updateShift(
  request: APIRequestContext,
  token: string,
  id: string,
  data: {
    cast_id?: string;
    work_date?: string;
    start_time?: string;
    end_time?: string;
    status?: string;
  },
): Promise<void> {
  const version = await shiftVersion(request, token, id);
  const res = await request.put(`/api/shifts/${id}`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) },
    data,
  });
  expect(res.status(), await res.text()).toBe(200);
}

export async function changeShiftPublication(
  request: APIRequestContext,
  token: string,
  id: string,
  published: boolean,
): Promise<void> {
  const version = await shiftVersion(request, token, id);
  const res = await request.put(`/api/shifts/${id}/publication`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) },
    data: { published },
  });
  expect(res.status(), await res.text()).toBe(200);
}

export async function recordAttendance(
  request: APIRequestContext,
  token: string,
  data: {
    cast_id: string;
    shift_id?: string;
    actual_start_at: string;
    actual_end_at?: string | null;
    waiting_place?: string | null;
  },
): Promise<{ id: string; version: number }> {
  const res = await request.post("/api/attendances", {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
    data,
  });
  expect(res.status(), await res.text()).toBe(201);
  return res.json();
}

/** 実績を訂正し、訂正後の版を返す。取消済みの実績は一覧に出ないので、版は呼び出し側が書き込みの応答から持つ。 */
export async function correctAttendance(
  request: APIRequestContext,
  token: string,
  id: string,
  version: number,
  data: {
    business_date: string;
    actual_start_at: string;
    actual_end_at?: string | null;
    waiting_place?: string | null;
  },
): Promise<{ version: number }> {
  const res = await request.put(`/api/attendances/${id}`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) },
    data,
  });
  expect(res.status(), await res.text()).toBe(200);
  return res.json();
}

export async function cancelAttendance(
  request: APIRequestContext,
  token: string,
  id: string,
  version: number,
  reason: string,
): Promise<void> {
  const res = await request.post(`/api/attendances/${id}/cancellation`, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...ifMatch(version) },
    data: { reason },
  });
  expect(res.status(), await res.text()).toBe(204);
}

export async function deleteService(
  request: APIRequestContext,
  token: string,
  id: string,
  version: number,
  storeId: string = STORE1_ID,
): Promise<void> {
  const response = await request.delete(`/api/services/${id}`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
      ...ifMatch(version),
    },
  });
  expect(response.status(), await response.text()).toBe(204);
}

export async function createBonusAward(
  request: APIRequestContext,
  token: string,
  personId: number,
  awardDate: string,
  amount: number,
  reason: string,
  storeId: string = STORE1_ID,
  requestId: string = crypto.randomUUID(),
): Promise<{ id: string; version: number }> {
  const response = await request.post('/api/bonus-awards', {
    headers: { 'X-Store-ID': storeId, Authorization: `Bearer ${token}` },
    data: { person_id: personId, award_date: awardDate, amount, reason, request_id: requestId },
  });
  expect(response.status(), await response.text()).toBe(201);
  return (await response.json()).bonus;
}

export async function cancelBonusAward(
  request: APIRequestContext,
  token: string,
  id: string,
  expectedVersion: number,
  reason: string,
  storeId: string = STORE1_ID,
  requestId: string = crypto.randomUUID(),
): Promise<void> {
  const response = await request.post(`/api/bonus-awards/${id}/cancellation`, {
    headers: { 'X-Store-ID': storeId, Authorization: `Bearer ${token}`, ...ifMatch(expectedVersion) },
    data: { reason, request_id: requestId },
  });
  expect(response.status(), await response.text()).toBe(200);
}

/**
 * 店舗の媒体を名前で用意して ID を返す。媒体名は店舗内で一意で月をまたいで残るため、
 * 既にあれば（停止中なら再開して）その ID を使い、再試行や別シナリオと衝突させない。
 */
export async function ensureMedium(
  request: APIRequestContext, token: string, name: string, storeId = STORE1_ID,
): Promise<string> {
  const headers = { 'X-Store-ID': storeId, Authorization: `Bearer ${token}` };
  const created = await request.post('/api/media', { headers, data: { name } });
  if (created.status() === 201) return (await created.json()).id;
  expect(created.status(), await created.text()).toBe(409);
  const list = await request.get('/api/media', { headers });
  expect(list.status(), await list.text()).toBe(200);
  const found = (await list.json()).items.find((m: { name: string }) => m.name === name.trim());
  expect(found, `媒体「${name}」が見つかりません`).toBeTruthy();
  if (found.status === 'STOPPED') {
    const resumed = await request.post(`/api/media/${found.id}/resume`, {
      headers: { ...headers, ...ifMatch(found.version) },
    });
    expect(resumed.status(), await resumed.text()).toBe(200);
  }
  return found.id;
}

export type AdvertisingCostValues = {
  category: 'SALES' | 'RECRUITMENT';
  medium_id: string;
  agency_name: string | null;
  plan_name: string | null;
  inquiry_count: number | null;
  amount: number;
};

export async function createAdvertisingCost(
  request: APIRequestContext, token: string, month: string, values: AdvertisingCostValues,
  storeId = STORE1_ID,
): Promise<{ id: string; version: number }> {
  const response = await request.post('/api/advertising-costs', {
    headers: { 'X-Store-ID': storeId, Authorization: `Bearer ${token}` },
    data: { ...values, month, request_id: crypto.randomUUID() },
  });
  expect(response.status(), await response.text()).toBe(201);
  return response.json();
}

export async function updateAdvertisingCost(
  request: APIRequestContext, token: string, cost: { id: string; version: number },
  values: AdvertisingCostValues, reason: string, storeId = STORE1_ID,
): Promise<{ id: string; version: number }> {
  const response = await request.put(`/api/advertising-costs/${cost.id}`, {
    headers: { 'X-Store-ID': storeId, Authorization: `Bearer ${token}`, ...ifMatch(cost.version) },
    data: { ...values, reason, request_id: crypto.randomUUID() },
  });
  expect(response.status(), await response.text()).toBe(200);
  return response.json();
}

export async function deleteAdvertisingCost(
  request: APIRequestContext, token: string, cost: { id: string; version: number },
  reason: string, storeId = STORE1_ID,
): Promise<void> {
  const response = await request.delete(`/api/advertising-costs/${cost.id}`, {
    headers: { 'X-Store-ID': storeId, Authorization: `Bearer ${token}`, ...ifMatch(cost.version) },
    data: { reason, request_id: crypto.randomUUID() },
  });
  expect(response.status(), await response.text()).toBe(204);
}

export async function getRemunerationCandidates(
  request: APIRequestContext, token: string, search: string, storeId = STORE1_ID,
): Promise<{ content: { person_id: number }[] }> {
  const response = await request.get('/api/monthly-remunerations/casts', {
    headers: { 'X-Store-ID': storeId, Authorization: `Bearer ${token}` },
    params: { search },
  });
  expect(response.status(), await response.text()).toBe(200);
  return response.json();
}

/** timelineVersion は保証条件の一覧が返す本人の時間線の版。 */
export async function createRemunerationGuarantee(
  request: APIRequestContext, token: string, personId: number, timelineVersion: number,
  data: { effective_from: string; state: 'ACTIVE'; daily_amount: number; reason: string },
  storeId = STORE1_ID,
): Promise<void> {
  const response = await request.post(`/api/cast-persons/${personId}/remuneration-guarantees`, {
    headers: { 'X-Store-ID': storeId, Authorization: `Bearer ${token}`, ...ifMatch(timelineVersion) },
    data: { ...data, request_id: crypto.randomUUID() },
  });
  expect(response.status(), await response.text()).toBe(201);
}

export type ServiceSettingChange = {
  name: string;
  duration_minutes?: number;
  charge_type?: "FREE" | "PAID";
  price: number;
  remuneration: number;
};

export async function getServiceSetting(
  request: APIRequestContext,
  token: string,
  id: string,
  storeId: string = STORE1_ID,
): Promise<{ id: string; version: number; deleted: boolean }> {
  const response = await request.get(`/api/services/${id}`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
    },
  });
  expect(response.status()).toBe(200);
  return response.json();
}

export async function updateServiceSetting(
  request: APIRequestContext,
  token: string,
  id: string,
  data: ServiceSettingChange,
  version: number,
  storeId: string = STORE1_ID,
): Promise<{ id: string; version: number }> {
  const response = await request.put(`/api/services/${id}`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
      ...ifMatch(version),
    },
    data,
  });
  expect(response.status()).toBe(200);
  return response.json();
}

export async function deleteServiceSetting(
  request: APIRequestContext,
  token: string,
  id: string,
  version: number,
  storeId: string = STORE1_ID,
): Promise<void> {
  const response = await request.delete(`/api/services/${id}`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
      ...ifMatch(version),
    },
  });
  expect(response.status()).toBe(204);
}

export async function decideOwnServiceCondition(
  request: APIRequestContext,
  token: string,
  id: string,
  termsVersion: number,
  consentVersion: number,
  decision: "ACCEPTED" | "REJECTED",
  storeId = STORE1_ID,
): Promise<{
  consent_version: number;
  terms_version: number;
  consent_status: string;
}> {
  const response = await request.put(
    `/api/me/service-conditions/${id}/consent`,
    {
      headers: { Authorization: `Bearer ${token}`, ...ifMatch(consentVersion) },
      params: { store_id: storeId },
      data: {
        terms_version: termsVersion,
        decision,
      },
    },
  );
  expect(response.status()).toBe(200);
  return response.json();
}

export async function getMe(
  request: APIRequestContext,
  token: string,
): Promise<{ email: string; user_type: string }> {
  const response = await request.get("/api/me", {
    headers: { Authorization: `Bearer ${token}` },
  });
  expect(response.status()).toBe(200);
  return response.json();
}

export async function listServiceRevisions(
  request: APIRequestContext,
  token: string,
  id: string,
  storeId: string = STORE1_ID,
): Promise<{ content: { id: string; version: number }[] }> {
  const response = await request.get(`/api/services/${id}/revisions`, {
    headers: {
      ...STORE_HEADERS,
      "X-Store-ID": storeId,
      Authorization: `Bearer ${token}`,
    },
  });
  expect(response.status()).toBe(200);
  return response.json();
}

export async function findCastUserId(
  request: APIRequestContext,
  token: string,
  displayName: string,
): Promise<number> {
  const headers = { Authorization: `Bearer ${token}` };
  const found = await request.get("/api/cast-persons", {
    headers,
    params: { search: displayName },
  });
  expect(found.status()).toBe(200);
  const rows = (await found.json()).content as {
    id: number;
    display_name: string;
  }[];
  const matching = rows.filter((row) => row.display_name === displayName);
  expect(matching).toHaveLength(1);
  const detail = await request.get(`/api/cast-persons/${matching[0].id}`, {
    headers,
  });
  expect(detail.status()).toBe(200);
  return (await detail.json()).user_id;
}

/** 1×1 の PNG。保存と取得で同じバイト列が返ることを比べる基準にする。 */
export const SAMPLE_PNG = Buffer.from(
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aWQAAAABJRU5ErkJggg==",
  "base64",
);

/** 店舗 1 の領域へ SAMPLE_PNG を店舗ロゴとしてアップロードする（POST /api/files）。 */
export function uploadStoreImage(
  request: APIRequestContext,
  token: string,
  purpose = "store-logo",
): Promise<APIResponse> {
  return request.post("/api/files", {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}` },
    multipart: {
      purpose,
      file: { name: "storage-probe.png", mimeType: "image/png", buffer: SAMPLE_PNG },
    },
  });
}
