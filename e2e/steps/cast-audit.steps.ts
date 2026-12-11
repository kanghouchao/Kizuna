import { expect } from "@playwright/test";
import { createBdd } from "playwright-bdd";
import { randomUUID } from "node:crypto";
import {
  ADMIN_PASSWORD,
  STORE1_ID,
  STORE_HEADERS,
  createPermissionRole,
  createStaffFixture,
  authorizedStoreIds,
  createUnpublishedCast,
  castVersion,
  ifMatch,
  renameCast,
  setCastPublication,
  suspendCast,
  resumeCast,
  withdrawCast,
  todayInTokyo,
  castStatusHistory,
  getAuditEvent,
  listAuditEvents,
  getAuthorizedStores,
  listShifts,
  loginAsStoreAdmin,
  loginUser,
} from "./store-api";

const { Given, When, Then } = createBdd();
let ordinary = "",
  limited = "",
  auditor = "",
  secret = "",
  otherStore = "";
let ordinaryId = 0;
let cases: {
  id: string;
  actorId: number;
  histories: { id: string; actor_id: number; new_status: string }[];
}[] = [];
const headers = (token: string, storeId = STORE1_ID) => ({
  ...STORE_HEADERS,
  "X-Store-ID": storeId,
  Authorization: `Bearer ${token}`,
});
const enrollmentKeys = [
  "exists",
  "cast_id",
  "status",
  "ended_at",
  "enrollment_version",
  "profile_id",
  "profile_version",
  "publication_status",
];
const lifecycleKeys = ["exists", "cast_id", "status", "ended_at", "version"];
const profileKeys = ["enrollment_id", "version", "publication_status"];
const actions = [
  "CAST_ENROLLMENT_CREATED",
  "CAST_ENROLLMENT_UPDATED",
  "CAST_PROFILE_PUBLICATION_CHANGED",
  "CAST_ENROLLMENT_SUSPENDED",
  "CAST_ENROLLMENT_RESUMED",
  "CAST_ENROLLMENT_WITHDRAWN",
];

Given(
  "キャスト監査専用の担当と監査者が用意されている",
  async ({ request, $testInfo }) => {
    $testInfo.setTimeout(120000);
    cases = [];
    const suffix = randomUUID();
    secret = `監査へ複写しない秘密-${suffix}`;
    const manager = await loginAsStoreAdmin(request);
    const stores = await getAuthorizedStores(request, manager);
    const other = stores.find((store) => String(store.id) !== STORE1_ID);
    expect(other).toBeDefined();
    otherStore = String(other!.id);
    const owner = await loginUser(
      request,
      "admin@kizuna.test",
      ADMIN_PASSWORD,
    );
    const password = randomUUID();
    const ordinaryRole = await createPermissionRole(
      request,
      owner,
      `在籍担当-${suffix}`,
      ["CAST_MANAGE"],
    );
    const ordinaryEmail = `cast-audit-${suffix}@example.test`;
    ordinaryId = await createStaffFixture(
      request,
      manager,
      ordinaryEmail,
      password,
      [ordinaryRole],
      stores.map((store) => store.id),
    );
    ordinary = await loginUser(request, ordinaryEmail, password);
    const limitedRole = await createPermissionRole(
      request,
      owner,
      `勤務担当-${suffix}`,
      ["SHIFT_MANAGE"],
    );
    const limitedEmail = `cast-limited-${suffix}@example.test`;
    await createStaffFixture(
      request,
      manager,
      limitedEmail,
      password,
      [limitedRole],
      [Number(STORE1_ID)],
    );
    limited = await loginUser(request, limitedEmail, password);
    expect(
      (await getAuthorizedStores(request, limited)).map((store) =>
        String(store.id),
      ),
    ).toContain(STORE1_ID);
    const date = new Date().toISOString().slice(0, 10);
    await listShifts(request, limited, date, date);
    const auditRole = await createPermissionRole(
      request,
      owner,
      `在籍監査-${suffix}`,
      ["AUDIT_VIEW",],
    );
    const auditEmail = `cast-auditor-${suffix}@example.test`;
    await createStaffFixture(
      request,
      owner,
      auditEmail,
      password,
      [auditRole],
      await authorizedStoreIds(request, owner),
    );
    auditor = await loginUser(request, auditEmail, password);
  },
);

When(
  "通常担当がキャストの六操作と拒否操作を実行する",
  async ({ request }) => {
    for (const [token, actorId] of [[ordinary, ordinaryId]] as const) {
      const id = await createUnpublishedCast(request, token, secret);
      await renameCast(request, token, id, secret);
      await setCastPublication(request, token, id, "UNPUBLISHED");
      const mutations = [
        {
          path: "/api/casts",
          method: "POST",
          data: { name: secret, started_on: todayInTokyo() },
        },
        {
          path: `/api/casts/${id}`,
          method: "PUT",
          data: { name: secret },
        },
        {
          path: `/api/casts/${id}/publication`,
          method: "PATCH",
          data: { publication_status: "PUBLISHED" },
        },
        { path: `/api/casts/${id}/suspension`, method: "POST" },
        { path: `/api/casts/${id}/resumption`, method: "POST" },
        { path: `/api/casts/${id}/withdrawal`, method: "POST" },
      ];
      for (const mutation of mutations) {
        // 版の欠落（428）は権限の判定より先に答えるので、形の正しい版を付けて権限だけを試す
        const denied = await request.fetch(mutation.path, {
          method: mutation.method,
          data: mutation.data,
          headers: { ...headers(limited), ...ifMatch(0) },
        });
        expect(denied.status(), await denied.text()).toBe(403);
      }
      for (const mutation of mutations.slice(1)) {
        const hidden = await request.fetch(mutation.path, {
          method: mutation.method,
          data: mutation.data,
          headers: { ...headers(token, otherStore), ...ifMatch(0) },
        });
        expect(hidden.status(), await hidden.text()).toBe(404);
      }
      await renameCast(request, token, id, `${secret}-更新`);
      await setCastPublication(request, token, id, "PUBLISHED");
      await setCastPublication(request, token, id, "PUBLISHED");
      // 停止・再開は状態だけを指す操作なので、既にその状態なら何も変えずに 200。退店は取り消せないので繰り返しを 409 で拒む
      await suspendCast(request, token, id);
      const repeatedSuspend = await request.post(
        `/api/casts/${id}/suspension`,
        { headers: { ...headers(token), ...ifMatch(await castVersion(request, token, id)) } },
      );
      expect(repeatedSuspend.status()).toBe(200);
      await resumeCast(request, token, id);
      const repeatedResume = await request.post(
        `/api/casts/${id}/resumption`,
        { headers: { ...headers(token), ...ifMatch(await castVersion(request, token, id)) } },
      );
      expect(repeatedResume.status()).toBe(200);
      await withdrawCast(request, token, id);
      const repeatedWithdrawal = await request.post(
        `/api/casts/${id}/withdrawal`,
        { headers: { ...headers(token), ...ifMatch(await castVersion(request, token, id)) } },
      );
      expect(repeatedWithdrawal.status()).toBe(409);
      const histories = (await castStatusHistory(request, token, id)).content;
      expect(histories).toHaveLength(4);
      expect(histories.every((row) => row.actor_id === actorId)).toBe(true);
      cases.push({ id, actorId, histories });
    }
  },
);

Then(
  "キャストの実変更だけが安全な前後値と正本参照で監査される",
  async ({ request }) => {
    for (const item of cases) {
      let profileId = "";
      for (const [index, action] of actions.entries()) {
        const events = (
          await listAuditEvents(request, auditor, action)
        ).content.filter((event) =>
          action === "CAST_PROFILE_PUBLICATION_CHANGED"
            ? event.source_id === item.id
            : event.target_id === item.id,
        );
        expect(events).toHaveLength(1);
        const event = events[0];
        expect(event.actor_id).toBe(item.actorId);
        expect(event.actor_type).toBe("STAFF");
        expect(event.store_id).toBe(Number(STORE1_ID));
        expect(event.result).toBe("SUCCEEDED");
        const detail = await getAuditEvent(request, auditor, event.id);
        const before = detail.before_values,
          after = detail.after_values;
        const keys =
          index < 2
            ? enrollmentKeys
            : index === 2
              ? profileKeys
              : lifecycleKeys;
        expect(Object.keys(after).sort()).toEqual(
          [
            ...keys,
            ...(index === 1 ? ["redacted_fields_changed"] : []),
          ].sort(),
        );
        expect(Object.keys(before).sort()).toEqual(
          index === 0 ? [] : [...keys].sort(),
        );
        expect(event.target_type).toBe(
          index === 2 ? "CAST_PROFILE" : "CAST_ENROLLMENT",
        );
        if (index === 0) {
          profileId = after.profile_id;
          expect(profileId).toBeTruthy();
          expect(after.enrollment_version).toBe("0");
          expect(after.profile_version).toBe("0");
          expect(after.status).toBe("ENROLLED");
          expect(after.publication_status).toBe("UNPUBLISHED");
          expect(event.source_type).toBeUndefined();
          expect(event.source_id).toBeUndefined();
        } else if (index === 1) {
          expect(before.profile_id).toBe(profileId);
          expect(after.profile_id).toBe(profileId);
          expect(before.enrollment_version).toBe("0");
          // プロフィールだけの変更でも、画面が持つ在籍の版を進める
          expect(after.enrollment_version).toBe("1");
          expect(before.profile_version).toBe("0");
          expect(after.profile_version).toBe("1");
          expect(after.redacted_fields_changed).toBe("name");
          expect(event.source_type).toBeUndefined();
          expect(event.source_id).toBeUndefined();
        } else if (index === 2) {
          expect(event.target_id).toBe(profileId);
          expect(event.source_type).toBe("CAST_ENROLLMENT");
          expect(event.source_id).toBe(item.id);
          expect(after.enrollment_id).toBe(item.id);
          expect(before.version).toBe("1");
          expect(after.version).toBe("2");
          expect(before.publication_status).toBe("UNPUBLISHED");
          expect(after.publication_status).toBe("PUBLISHED");
        } else {
          expect(event.source_type).toBe("CAST_ENROLLMENT_STATUS_HISTORY");
          const history = item.histories.find(
            (row) => row.id === event.source_id,
          );
          expect(history).toBeDefined();
          expect(history!.new_status).toBe(after.status);
          // 名前の変更と公開の切り替えで在籍の版は 2 まで進んでいる
          expect(before.version).toBe(String(index - 1));
          expect(after.version).toBe(String(index));
          expect(before.status).toBe(index === 4 ? "SUSPENDED" : "ENROLLED");
          expect(after.status).toBe(
            index === 3 ? "SUSPENDED" : index === 4 ? "ENROLLED" : "WITHDRAWN",
          );
          expect(before.ended_at).toBe("");
          if (index === 5) expect(after.ended_at).toBeTruthy();
          else expect(after.ended_at).toBe("");
        }
        expect(JSON.stringify(detail)).not.toContain(secret);
      }
    }
  },
);
