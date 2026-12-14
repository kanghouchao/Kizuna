import { expect } from '@playwright/test';
import { createBdd } from 'playwright-bdd';
import { loginViaUiAndEnterStore, sidebarPanel, storeUrl } from './store-api';

const { Given, When, Then } = createBdd();
let dashboard = '';
let release: () => void = () => {};
let sent = 0;

Given('店長が新規顧客登録の画面を開いている', async ({ page }) => {
  const storeId = await loginViaUiAndEnterStore(page);
  dashboard = storeUrl(storeId, '/dashboard');
  await page.goto(storeUrl(storeId, '/customers/create'));
  await expect(page.getByRole('heading', { name: '新規顧客登録' })).toBeVisible();
});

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
