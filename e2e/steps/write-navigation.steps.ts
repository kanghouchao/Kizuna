import { expect, type Page } from '@playwright/test';
import { createBdd } from 'playwright-bdd';
import {
  addCustomerContact,
  createCustomer,
  loginAsStoreAdmin,
  loginViaUiAndEnterStore,
  sidebarPanel,
  storePath,
  storeUrl,
} from './store-api';

const { Given, When, Then } = createBdd();
let dashboard = '';
let customerList = '';
let release: () => void = () => {};
let releaseDashboard: () => void = () => {};
let sent = 0;
let customerId = '';
let reloads = 0;

async function openCustomerCreate(page: Page, storeId: string) {
  await page.goto(storeUrl(storeId, '/customers/create'));
  await expect(page.getByRole('heading', { name: '新規顧客登録' })).toBeVisible();
}

Given('店長が新規顧客登録の画面を開いている', async ({ page }) => {
  const storeId = await loginViaUiAndEnterStore(page);
  dashboard = storeUrl(storeId, '/dashboard');
  await openCustomerCreate(page, storeId);
});

// 画面を開く前に止める。開いた後の先読みが済むと、押しても取得が起きずに描かれうる
Given(
  '店長が店舗のダッシュボードの読み込みを止めて、新規顧客登録の画面を開いている',
  async ({ page }) => {
    const storeId = await loginViaUiAndEnterStore(page);
    dashboard = storeUrl(storeId, '/dashboard');
    customerList = storeUrl(storeId, '/customers');
    const held = new Promise<void>(resolve => {
      releaseDashboard = resolve;
    });
    const path = storePath(storeId, '/dashboard');
    await page.route(
      url => url.pathname === path || url.pathname.startsWith(`${path}/`),
      async route => {
        await held;
        await route.continue();
      }
    );
    await openCustomerCreate(page, storeId);
  }
);

When('応答を止めたまま顧客を登録し、サイドバーのダッシュボードを押す', async ({ page }) => {
  const held = new Promise<void>(resolve => {
    release = resolve;
  });
  sent = 0;
  await page.route('**/api/customers', async route => {
    if (route.request().method() !== 'POST') return route.continue();
    sent += 1;
    await held;
    await route.continue();
  });
  await page.getByRole('textbox', { name: '名前' }).fill(`遷移検証${Date.now()}`);
  await page.getByRole('button', { name: '保存する', exact: true }).click();
  await expect(page.getByRole('button', { name: '保存中...', exact: true })).toBeDisabled();
  await sidebarPanel(page).getByRole('link', { name: 'ダッシュボード', exact: true }).click();
});

Then('応答が届く前に店舗のダッシュボードが表示される', async ({ page }) => {
  await expect(page).toHaveURL(dashboard);
  await expect(page.getByRole('heading', { name: '新規顧客登録' })).toHaveCount(0);
  expect(sent).toBe(1);
});

When('止めていた登録の応答を通す', async () => {
  release();
});

Then('登録の案内が出て、店舗のダッシュボードに留まり、登録は一度だけ送られている', async ({ page }) => {
  await expect(page.getByText('顧客を登録しました', { exact: true })).toBeVisible();
  await expect(page).toHaveURL(dashboard);
  expect(sent).toBe(1);
});

Given('店長が連絡先を持つ顧客の編集画面を開いている', async ({ page, request }) => {
  const token = await loginAsStoreAdmin(request);
  customerId = await createCustomer(request, token, `遷移検証-${Date.now()}`);
  await addCustomerContact(request, token, customerId, 'PHONE', '090-1111-2222');
  const storeId = await loginViaUiAndEnterStore(page);
  dashboard = storeUrl(storeId, '/dashboard');
  await page.goto(storeUrl(storeId, `/customers/${customerId}/edit`));
  await expect(page.getByRole('button', { name: '優先にする' })).toBeEnabled();
});

When('連絡先の取り直しを止めたまま優先にし、サイドバーのダッシュボードを押す', async ({ page }) => {
  const held = new Promise<void>(resolve => {
    release = resolve;
  });
  reloads = 0;
  await page.route(`**/api/customers/${customerId}/contacts?*`, async route => {
    if (route.request().method() !== 'GET') return route.continue();
    reloads += 1;
    await held;
    await route.continue().catch(() => {});
  });
  const saved = page.waitForResponse(
    response => response.request().method() === 'PUT' && response.url().endsWith('/preference')
  );
  await page.getByRole('button', { name: '優先にする' }).click();
  expect((await saved).status()).toBe(204);
  await expect.poll(() => reloads).toBeGreaterThan(0);
  await sidebarPanel(page).getByRole('link', { name: 'ダッシュボード', exact: true }).click();
});

Then('取り直しが届く前に店舗のダッシュボードが表示される', async ({ page }) => {
  await expect(page).toHaveURL(dashboard);
  await expect(page.getByRole('heading', { name: '顧客編集' })).toHaveCount(0);
  release();
});

When('ダッシュボードの読み込み中に、止めていた登録の応答を通す', async ({ page }) => {
  const responded = page.waitForResponse(
    response =>
      response.request().method() === 'POST' && new URL(response.url()).pathname === '/api/customers'
  );
  release();
  await responded;
});

Then('登録の案内が出ても顧客一覧へは移らず、保存はまだ押せない', async ({ page }) => {
  await expect(page.getByText('顧客を登録しました', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: '保存中...', exact: true })).toBeDisabled();
  expect(page.url()).not.toBe(customerList);
});

When('止めていたダッシュボードの読み込みを通す', async () => {
  releaseDashboard();
});

// フックが遷移を譲らなければ、後から始まった顧客一覧への遷移が勝ち、ダッシュボードは描かれない
Then('店舗のダッシュボードが表示され、登録は一度だけ送られている', async ({ page }) => {
  await expect(page).toHaveURL(dashboard);
  await expect(page.getByRole('heading', { name: '新規顧客登録' })).toHaveCount(0);
  expect(sent).toBe(1);
});
