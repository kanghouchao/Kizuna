import { apiClient } from '@/shared/api';
import { advertisingApi, type CostValues } from './advertising';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: { request: jest.fn(async () => ({ data: {} })) },
}));

const values: CostValues = {
  category: 'SALES',
  medium_id: 'm1',
  agency_name: null,
  plan_name: null,
  inquiry_count: null,
  amount: 100,
};
// useOperation は店舗を設定の見出しで渡す。対象の版の見出しはそれを消さずに足す。
const config = { headers: { 'X-Store-ID': '1' } };
const sent = () => jest.mocked(apiClient.request).mock.calls[0][0];

beforeEach(() => jest.clearAllMocks());

it('変更は対象の版を If-Match で送り、本文に版を入れない', async () => {
  await advertisingApi.mutate(
    '2026-11',
    { kind: 'replace', id: 'c1', version: 5, values, reason: '改定' },
    'key',
    config
  );
  expect(sent()).toEqual({
    method: 'PUT',
    url: '/advertising-costs/c1',
    headers: { 'X-Store-ID': '1', 'If-Match': '"5"' },
    data: { ...values, reason: '改定', request_id: 'key' },
  });
});

it('削除は対象の版を If-Match で送り、本文には理由と要求キーだけを入れる', async () => {
  await advertisingApi.mutate(
    '2026-11',
    { kind: 'delete', id: 'c1', version: 6, reason: '誤入力' },
    'key',
    config
  );
  expect(sent()).toEqual({
    method: 'DELETE',
    url: '/advertising-costs/c1',
    headers: { 'X-Store-ID': '1', 'If-Match': '"6"' },
    data: { reason: '誤入力', request_id: 'key' },
  });
});

it('前月コピーは対象月の版を If-Match で、前月の版を本文で送る', async () => {
  await advertisingApi.mutate(
    '2026-11',
    { kind: 'copy', source_version: 3, target_version: 0, reason: '引継ぎ' },
    'key',
    config
  );
  expect(sent()).toEqual({
    method: 'POST',
    url: '/advertising-cost-months/2026-11/copies',
    headers: { 'X-Store-ID': '1', 'If-Match': '"0"' },
    data: { source_version: 3, reason: '引継ぎ', request_id: 'key' },
  });
});

it('登録は If-Match を送らない', async () => {
  await advertisingApi.mutate('2026-11', { kind: 'create', values }, 'key', config);
  expect(sent()).toEqual({
    method: 'POST',
    url: '/advertising-costs',
    headers: { 'X-Store-ID': '1' },
    data: { ...values, month: '2026-11', request_id: 'key' },
  });
});
