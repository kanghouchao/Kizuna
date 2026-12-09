import { expect } from "@playwright/test";
import { createBdd } from "playwright-bdd";
import {
  listAuditEvents,
  getAuditEvent,
  createCustomer,
  customerVersion,
  ifMatch,
  updateCustomer,
  deleteCustomer,
  createCast,
  createCourse,
  createPermissionRole,
  createStaffFixture,
  authorizedStoreIds,
  getAuthorizedStores,
  getOrderReceptionists,
  loginAsStoreAdmin,
  loginUser,
  mergeCustomers,
  submitConfirmedStoreRequest,
  STORE1_ID,
  STORE_HEADERS,
} from "./store-api";

const { Given, When, Then } = createBdd();
const headers = (token: string) => ({
  ...STORE_HEADERS,
  Authorization: `Bearer ${token}`,
});
let staff = "",
  auditor = "",
  password = "",
  secret = "",
  otherStore = "";
type Expected = {
  target: string;
  action: string;
  before: Record<string, string>;
  after: Record<string, string>;
};
let expected: Expected[] = [];
let nestedCustomers: string[] = [];

Given(
  "顧客監査専用の担当と監査者が用意されている",
  async ({ request, $testInfo }) => {
    $testInfo.setTimeout(120000);
    expected = [];
    nestedCustomers = [];
    const suffix = Date.now().toString();
    secret = `顧客監査へ複写しない私的入力-${suffix}`;
    password = `Customer-${suffix}-fixture`;
    staff = await loginAsStoreAdmin(request);
    const owner = await loginUser(request, "admin@kizuna.test", "pass1234");
    const role = await createPermissionRole(
      request,
      owner,
      `顧客監査-${suffix}`,
      ["AUDIT_VIEW",],
    );
    const email = `customer-auditor-${suffix}@example.test`;
    await createStaffFixture(request, owner, email, password, [role], await authorizedStoreIds(request, owner));
    auditor = await loginUser(request, email, password);
    const stores = await getAuthorizedStores(request, staff);
    otherStore = String(
      stores.find((store: { id: number }) => String(store.id) !== STORE1_ID)!
        .id,
    );
  },
);

When(
  "通常担当で顧客作成と編集と削除を操作する",
  async ({ request }) => {
    const cast = await createCast(request, staff, "顧客監査担当");
    const course = await createCourse(request, staff, "顧客監査コース");
    const receptionist = (await getOrderReceptionists(request, staff))[0].id;
    for (const token of [staff]) {
      const mark = (
        target: string,
        action: string,
        before: Record<string, string>,
        after: Record<string, string>,
      ) =>
        expected.push({
          target,
          action: `CUSTOMER_${action}`,
          before,
          after,
        });
      const created = (id: string) =>
        mark(
          id,
          "CREATED",
          {},
          { exists: "true", version: "0", redacted_fields_changed: "name" },
        );
      const current = async (id: string) =>
        ifMatch(await customerVersion(request, token, id));
      const customer = await createCustomer(request, token, secret);
      created(customer);
      const path = `/api/customers/${customer}`;
      const patch = {
        name: `${secret}-編集`,
        address: secret,
        building_name: secret,
        landmark: secret,
        classification: secret,
        has_pet: false,
        usage_areas: secret,
        ng_type: secret,
        ng_content: secret,
      };
      await updateCustomer(request, token, customer, patch);
      mark(
        customer,
        "UPDATED",
        { exists: "true", version: "0" },
        {
          exists: "true",
          version: "1",
          redacted_fields_changed:
            "address,building_name,classification,has_pet,landmark,name,ng_content,ng_type,usage_areas",
        },
      );
      await updateCustomer(request, token, customer, patch);
      await updateCustomer(request, token, customer, {});
      // 権限・店舗の拒否より先に If-Match の欠落（428）が答えるので、拒否の確認にも版を付ける
      const version = await current(customer);
      expect(
        (
          await request.put(path, {
            headers: { ...headers(token), ...version },
            data: { name: null },
          })
        ).status(),
      ).toBe(200);
      expect(
        (await request.get(path, { headers: headers(token) })).status(),
      ).toBe(200);
      expect(
        (
          await request.put(path, {
            headers: { ...headers(auditor), ...version },
            data: { name: secret },
          })
        ).status(),
      ).toBe(403);
      expect(
        (
          await request.delete(path, {
            headers: { ...headers(auditor), ...version },
          })
        ).status(),
      ).toBe(403);
      expect(
        (
          await request.post("/api/customers", {
            headers: headers(auditor),
            data: { name: secret },
          })
        ).status(),
      ).toBe(403);
      expect(
        (
          await request.post("/api/customers", {
            headers: headers(token),
            data: { name: "" },
          })
        ).status(),
      ).toBe(400);
      expect(
        (
          await request.put(path, {
            headers: { ...headers(token), "X-Store-ID": otherStore, ...version },
            data: { name: secret },
          })
        ).status(),
      ).toBe(404);
      expect(
        (
          await request.delete(path, {
            headers: { ...headers(token), "X-Store-ID": otherStore, ...version },
          })
        ).status(),
      ).toBe(404);
      await deleteCustomer(request, token, customer);
      mark(
        customer,
        "DELETED",
        { exists: "true", version: "1" },
        { exists: "false" },
      );
      expect(
        (await request.get(path, { headers: headers(token) })).status(),
      ).toBe(404);
      expect(
        (
          await request.delete(path, {
            headers: { ...headers(token), ...version },
          })
        ).status(),
      ).toBe(404);
      expect(
        (
          await request.put(path, {
            headers: { ...headers(token), ...version },
            data: { name: secret },
          })
        ).status(),
      ).toBe(404);

      const contactParent = await createCustomer(request, token, secret, [
        { type: "LINE", value: secret },
      ]);
      created(contactParent);
      nestedCustomers.push(contactParent);
      expect(
        (
          await request.delete(`/api/customers/${contactParent}`, {
            headers: { ...headers(token), ...(await current(contactParent)) },
          })
        ).status(),
      ).toBe(409);

      const ordered = await createCustomer(request, token, secret);
      created(ordered);
      await submitConfirmedStoreRequest(
        request,
        token,
        "/api/orders/preview",
        "/api/orders",
        {
          cast_id: cast,
          receptionist_id: receptionist,
          course_id: course,
          customer_selection: { mode: "EXISTING", customer_id: ordered },
          business_date: new Intl.DateTimeFormat("en-CA", {
            timeZone: "Asia/Tokyo",
          }).format(new Date()),
        },
      );
      expect(
        (
          await request.delete(`/api/customers/${ordered}`, {
            headers: { ...headers(token), ...(await current(ordered)) },
          })
        ).status(),
      ).toBe(409);

      const surviving = await createCustomer(request, token, secret);
      const merged = await createCustomer(request, token, secret);
      created(surviving);
      created(merged);
      // 統合後の詳細は存続側へ解決されるので、被統合側の版は統合の前に読む
      const mergedVersion = await customerVersion(request, token, merged);
      await mergeCustomers(
        request,
        token,
        surviving,
        merged,
        "顧客監査拒否の検証",
      );
      // 統合は被統合側の版を 1 つ進める。統合前に読んだ版は 412、進んだ版なら統合済みの 409
      for (const [stale, status] of [
        [mergedVersion, 412],
        [mergedVersion + 1, 409],
      ] as const) {
        expect(
          (
            await request.put(`/api/customers/${merged}`, {
              headers: { ...headers(token), ...ifMatch(stale) },
              data: { name: secret },
            })
          ).status(),
        ).toBe(status);
        expect(
          (
            await request.delete(`/api/customers/${merged}`, {
              headers: { ...headers(token), ...ifMatch(stale) },
            })
          ).status(),
        ).toBe(status);
      }
      expect(
        (
          await request.delete(`/api/customers/${surviving}`, {
            headers: { ...headers(token), ...(await current(surviving)) },
          })
        ).status(),
      ).toBe(409);
    }
  },
);

Then("実変更と削除後の顧客監査だけが安全に照会できる", async ({ request }) => {
  const targets = new Set(expected.map((item) => item.target));
  for (const action of [
    "CUSTOMER_CREATED",
    "CUSTOMER_UPDATED",
    "CUSTOMER_DELETED",
  ]) {
    const events = (await listAuditEvents(request, auditor, action)).content
      .filter((event) => targets.has(event.target_id))
      .sort((a, b) => a.id - b.id);
    const matches = expected.filter((item) => item.action === action);
    expect(events).toHaveLength(matches.length);
    for (let i = 0; i < matches.length; i++) {
      const event = events[i],
        item = matches[i];
      expect(event.target_id).toBe(item.target);
      expect(event.target_type).toBe("CUSTOMER");
      expect(event.actor_type).toBe("STAFF");
      expect(event.store_id).toBe(Number(STORE1_ID));
      expect(event.result).toBe("SUCCEEDED");
      expect(event.source_type ?? null).toBeNull();
      expect(event.source_id ?? null).toBeNull();
      const detail = await getAuditEvent(request, auditor, event.id);
      expect(detail.before_values).toEqual(item.before);
      expect(detail.after_values).toEqual(item.after);
      for (const value of [secret, password])
        expect(JSON.stringify(detail)).not.toContain(value);
    }
  }
  const contacts = (
    await listAuditEvents(request, auditor, "CUSTOMER_CONTACT_CREATED")
  ).content;
  for (const customer of nestedCustomers) {
    const matches = [];
    for (const event of contacts) {
      const detail = await getAuditEvent(request, auditor, event.id);
      if (detail.after_values.customer_id === customer) matches.push(detail);
    }
    expect(matches).toHaveLength(1);
    expect(matches[0].event.source_type).toBe("CUSTOMER_CONTACT_HISTORY");
    expect(matches[0].event.source_id).toBeTruthy();
    expect(JSON.stringify(matches[0])).not.toContain(secret);
  }
  expect(expected).toHaveLength(7);
});
