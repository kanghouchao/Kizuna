import { expect } from '@playwright/test';
import { createBdd } from 'playwright-bdd';
import { APP_URL } from '../base-url';
import {
  createPermissionRole,
  createServiceIdentity,
  serviceIdentityVersion,
  createStaffFixture,
  authorizedStoreIds,
  loginUser,
  revealSidebarLink,
  waitSidebarReady,
  STORE1_ID,
  openLoginForm,
  ifMatch,
} from './store-api';
const { Given, When, Then } = createBdd();
let admin = '';
let operator = '';
let restricted = '';
let email = '';
let limitedEmail = '';
let password = '';
let serviceId = 0;
let serviceName = '';
let roleId = 0;
let serviceRoleId = 0;
const headers = (token: string) => ({ Authorization: `Bearer ${token}` });
type MenuNode = { path: string | null; items: MenuNode[] };
const menuPaths = (menus: MenuNode[]): (string | null)[] => menus.flatMap(menu => [menu.path, ...menuPaths(menu.items)]);

Given('専用の処理実行者とサービスIDが用意されている', async ({ request, $testInfo }) => {
  $testInfo.setTimeout(120000);
  admin = await loginUser(request, 'admin@kizuna.test', 'pass1234');
  expect((await request.get('/api/task-executions', { headers: headers(admin) })).status()).toBe(200);
  expect((await request.get('/api/audit-events', { headers: headers(admin) })).status()).toBe(200);
  const suffix = Date.now().toString();
  password = 'Audit-' + suffix + '-fixture';
  email = 'audit-' + suffix + '@kizuna.test';
  roleId = await createPermissionRole(request, admin, '実行監査-' + suffix, ['TASK_MANAGE', 'AUDIT_VIEW']);
  await createStaffFixture(request, admin, email, password, [roleId], await authorizedStoreIds(request, admin));
  operator = await loginUser(request, email, password);
  limitedEmail = 'audit-limited-' + suffix + '@kizuna.test';
  await createStaffFixture(request, admin, limitedEmail, password, [roleId], [Number(STORE1_ID)]);
  restricted = await loginUser(request, limitedEmail, password);
  serviceRoleId = await createPermissionRole(request, admin, '実行確認-' + suffix, ['TASK_EXECUTE']);
  serviceName = '履歴に残るサービス-' + suffix;
  serviceId = await createServiceIdentity(request, admin, serviceName, [serviceRoleId], await authorizedStoreIds(request, admin));
});

When('処理を再送し主体の権限と対象範囲を検証する', async ({ request, browser }) => {
  // 定期処理の画面と監査の照会は、どちらも権限だけで開く（店舗集合は問わない）。
  for (const token of [operator, restricted, admin]) {
    const menus = await request.get('/api/menus/me', { headers: headers(token) });
    expect(menus.status()).toBe(200);
    const paths = menuPaths(await menus.json());
    expect(paths.includes('/admin/task-executions')).toBe(true);
    expect(paths.includes('/admin/audit-events')).toBe(true);
  }
  const restrictedPage = await browser.newPage();
  try {
    await openLoginForm(restrictedPage);
    await restrictedPage.getByLabel('メールアドレス', { exact: true }).fill(limitedEmail);
    await restrictedPage.getByLabel('パスワード', { exact: true }).fill(password);
    await restrictedPage.getByRole('button', { name: 'ログイン', exact: true }).click();
    await expect(restrictedPage).toHaveURL(/\/admin\/dashboard/, { timeout: 15000 });
    await waitSidebarReady(restrictedPage);
    await expect(await revealSidebarLink(restrictedPage, aside => aside.locator('a[href="/admin/task-executions"]'))).toBeVisible();
    await expect(await revealSidebarLink(restrictedPage, aside => aside.locator('a[href="/admin/audit-events"]'))).toBeVisible();
  } finally {
    await restrictedPage.close();
  }
  const body = { task_name: 'SERVICE_IDENTITY_CHECK', logical_key: crypto.randomUUID(), service_user_id: serviceId, period_start: '2026-10-07', period_end: '2026-10-07' };
  expect((await request.get('/api/task-executions', { headers: headers(restricted) })).status()).toBe(200);
  expect((await request.get('/api/audit-events', { headers: headers(restricted) })).status()).toBe(200);
  const initial = await request.post('/api/task-executions', { headers: headers(operator), data: body });
  expect(initial.status(), await initial.text()).toBe(201);
  const execution = (await initial.json()).execution;
  expect(execution.status).toBe('SUCCEEDED');
  expect(execution.processed_count).toBe(0);
  const replay = await request.post('/api/task-executions', { headers: headers(operator), data: body });
  expect(replay.status()).toBe(200);
  expect((await replay.json()).execution.id).toBe(execution.id);
  expect((await request.post('/api/task-executions', { headers: headers(operator), data: { ...body, period_end: '2026-10-08' } })).status()).toBe(409);
  expect((await request.post(`/api/task-executions/${execution.id}/retries`, { headers: { ...headers(operator), ...ifMatch(execution.version) }, data: { reason: '完了済みの再試行' } })).status()).toBe(409);
  expect((await request.post('/api/task-executions', { headers: headers(operator), data: { ...body, task_name: 'UNREGISTERED' } })).status()).toBe(400);
  expect((await request.post(`/api/service-identities/${serviceId}/suspension`, { headers: { ...headers(admin), ...ifMatch(await serviceIdentityVersion(request, admin, serviceId)) } })).status()).toBe(204);
  const replayAfterSuspension = await request.post('/api/task-executions', { headers: headers(operator), data: body });
  expect(replayAfterSuspension.status(), await replayAfterSuspension.text()).toBe(200);
  expect((await replayAfterSuspension.json()).execution.id).toBe(execution.id);
  expect((await request.post('/api/task-executions', { headers: headers(operator), data: { ...body, period_end: '2026-10-08' } })).status()).toBe(409);
  const adminReplay = await request.post('/api/task-executions', { headers: headers(admin), data: body });
  expect(adminReplay.status()).toBe(200);
  expect((await adminReplay.json()).execution.id).toBe(execution.id);
  const restrictedReplay = await request.post('/api/task-executions', { headers: headers(restricted), data: body });
  expect(restrictedReplay.status()).toBe(200);
  expect((await restrictedReplay.json()).execution.id).toBe(execution.id);
  expect((await request.post('/api/task-executions', { headers: headers(operator), data: { ...body, logical_key: crypto.randomUUID() } })).status()).toBe(403);
  expect((await request.post(`/api/service-identities/${serviceId}/resumption`, { headers: { ...headers(admin), ...ifMatch(await serviceIdentityVersion(request, admin, serviceId)) } })).status()).toBe(204);
  for (const [id, replacement, callerRevoked] of [
    [serviceRoleId, ['AUDIT_VIEW'], false],
    [roleId, ['AUDIT_VIEW'], true],
  ] as const) {
    const current = await request.get(`/api/roles/${id}`, { headers: headers(admin) });
    expect(current.status()).toBe(200);
    const original = await current.json();
    const changed = await request.put(`/api/roles/${id}`, { headers: { ...headers(admin), ...ifMatch(original.version) }, data: { name: original.name, permissions: replacement } });
    expect(changed.status(), await changed.text()).toBe(200);
    if (callerRevoked) {
      // 保持ロールの権限が変わると資格情報の版が進み、変更前のトークンは失効する。
      expect((await request.post('/api/task-executions', { headers: headers(operator), data: body })).status()).toBe(401);
      operator = await loginUser(request, email, password);
    }
    const replayWithRevocation = await request.post('/api/task-executions', { headers: headers(operator), data: body });
    expect(replayWithRevocation.status()).toBe(callerRevoked ? 403 : 200);
    if (!callerRevoked) {
      expect((await replayWithRevocation.json()).execution.id).toBe(execution.id);
      expect((await request.post('/api/task-executions', { headers: headers(operator), data: { ...body, logical_key: crypto.randomUUID() } })).status()).toBe(403);
    }
    const restored = await request.put(`/api/roles/${id}`, { headers: { ...headers(admin), ...ifMatch((await changed.json()).version) }, data: { name: original.name, permissions: original.permissions } });
    expect(restored.status(), await restored.text()).toBe(200);
    if (callerRevoked) operator = await loginUser(request, email, password);
  }
  const audit = await request.get('/api/audit-events', { headers: headers(operator), params: { action: 'SERVICE_ID_SUSPENDED' } });
  expect(audit.status()).toBe(200);
  const event = (await audit.json()).content.find((row: { target_id: string }) => row.target_id === String(serviceId));
  expect(event).toBeTruthy();
  const detail = await request.get(`/api/audit-events/${event.id}`, { headers: headers(operator) });
  const snapshot = await detail.json();
  expect(snapshot.before_values.enabled).toBe('true');
  expect(snapshot.after_values.enabled).toBe('false');
  expect(JSON.stringify(snapshot)).not.toContain(password);
  expect((await request.put(`/api/audit-events/${event.id}`, { headers: headers(operator), data: snapshot })).status()).toBe(405);
  // サービス ID の停止は店舗を持たないグループ級の操作なので、集合 {1} の閲覧権限者にも一覧と単件で見える。
  // 上のロール変更で資格情報の版が進んでいるため、ログインし直す。
  restricted = await loginUser(request, limitedEmail, password);
  const restrictedAudit = await request.get('/api/audit-events', { headers: headers(restricted), params: { action: 'SERVICE_ID_SUSPENDED' } });
  expect(restrictedAudit.status()).toBe(200);
  expect((await restrictedAudit.json()).content.some((row: { id: number }) => row.id === event.id)).toBe(true);
  expect((await request.get(`/api/audit-events/${event.id}`, { headers: headers(restricted) })).status()).toBe(200);
});

Then('実行履歴と変更前後の監査を画面で確認できる', async ({ page, request, $testInfo }) => {
  await openLoginForm(page);
  await page.getByLabel('メールアドレス', { exact: true }).fill(email);
  await page.getByLabel('パスワード', { exact: true }).fill(password);
  await page.getByRole('button', { name: 'ログイン', exact: true }).click();
  await expect(page).toHaveURL(/\/admin\/dashboard/, { timeout: 15000 });
  await expect(await revealSidebarLink(page, aside => aside.locator('a[href="/admin/audit-events"]'))).toBeVisible();
  await (await revealSidebarLink(page, aside => aside.locator('a[href="/admin/task-executions"]'))).click();
  await expect(page.getByRole('heading', { name: '処理の実行履歴' })).toBeVisible();
  await page.getByRole('combobox', { name: '実行主体' }).click();
  await page.getByRole('option', { name: serviceName }).click();
  await page.getByLabel('対象日', { exact: true }).fill('2026-10-07');
  let lostExecutionId: number | undefined;
  let originalRequest: unknown;
  await page.route('**/api/task-executions', async route => {
    if (route.request().method() === 'POST' && lostExecutionId === undefined) {
      originalRequest = route.request().postDataJSON();
      const committed = await route.fetch();
      expect(committed.status()).toBe(201);
      lostExecutionId = (await committed.json()).execution.id;
      await route.abort('failed');
    } else {
      if (route.request().method() === 'POST') expect(route.request().postDataJSON()).toEqual(originalRequest);
      await route.continue();
    }
  });
  await page.getByRole('button', { name: '実行確認を記録', exact: true }).click();
  await expect(page.getByText('実行に失敗しました', { exact: true })).toBeVisible();
  expect(lostExecutionId).toBeDefined();
  expect((await request.post(`/api/service-identities/${serviceId}/suspension`, { headers: { ...headers(admin), ...ifMatch(await serviceIdentityVersion(request, admin, serviceId)) } })).status()).toBe(204);
  const replayResponse = page.waitForResponse(response => response.url().endsWith('/api/task-executions') && response.request().method() === 'POST');
  await page.getByRole('button', { name: '実行確認を記録', exact: true }).click();
  const recovered = await replayResponse;
  expect(recovered.status()).toBe(200);
  expect((await recovered.json()).execution.id).toBe(lostExecutionId);
  await page.unroute('**/api/task-executions');
  const execution = page.getByRole('dialog', { name: '実行の詳細' });
  await expect(execution.getByText('成功', { exact: true })).toBeVisible();
  await execution.press('Escape');
  await expect(execution).not.toBeVisible();
  await page.setViewportSize({ width: 1024, height: 900 });
  await page.screenshot({ path: $testInfo.outputPath('task-executions.png'), fullPage: true, animations: 'disabled' });
  await page.goto(`${APP_URL}/admin/audit-events`);
  await page.getByLabel('操作コード（完全一致）').fill('SERVICE_ID_SUSPENDED');
  await page.getByRole('button', { name: '検索', exact: true }).click();
  await page.getByRole('row').filter({ hasText: String(serviceId) }).first().getByRole('button', { name: '詳細' }).click();
  const audit = page.getByRole('dialog', { name: '監査の詳細' });
  await expect(audit.getByRole('cell', { name: 'false', exact: true })).toBeVisible();
  await page.screenshot({ path: $testInfo.outputPath('audit-event.png'), fullPage: true, animations: 'disabled' });
  await audit.press('Escape');
});
