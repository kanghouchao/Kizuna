import { reviewApi, type ReviewCommand } from '@/entities/content/review';
import { apiClient } from '@/shared/api';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: {
    post: jest.fn(async () => ({ data: {} })),
    put: jest.fn(async () => ({ data: {} })),
  },
}));

// useOperation は店舗を設定の見出しで渡す。対象の版の見出しはそれを消さずに足す。
const config = { headers: { 'X-Store-ID': '1' } };
const withVersion = { headers: { 'X-Store-ID': '1', 'If-Match': '"5"' } };
const intake = {
  body: '本文',
  display_name: null,
  received_via: 'PAPER' as const,
  received_at: '2026-01-01T00:00:00Z',
  origin_order_id: null,
};

beforeEach(() => jest.clearAllMocks());

it.each([
  [
    'DECIDE',
    { kind: 'DECIDE', id: 'r1', input: { version: 5, reason: '確認', decision: 'APPROVE' } },
    '/reviews/r1/decisions',
    { reason: '確認', decision: 'APPROVE' },
  ],
  [
    'WITHDRAW',
    { kind: 'WITHDRAW', id: 'r1', input: { version: 5, reason: '取下げ' } },
    '/reviews/r1/withdrawals',
    { reason: '取下げ' },
  ],
  [
    'GRANT',
    {
      kind: 'GRANT',
      id: 'r1',
      input: {
        version: 5,
        basis_type: 'WRITTEN',
        granted_at: '2026-01-01T00:00:00Z',
        evidence_note: '書面',
      },
    },
    '/reviews/r1/permissions',
    { basis_type: 'WRITTEN', granted_at: '2026-01-01T00:00:00Z', evidence_note: '書面' },
  ],
  [
    'REVOKE',
    {
      kind: 'REVOKE',
      id: 'r1',
      input: { version: 5, reason: '撤回', withdrawal_received_at: '2026-01-02T00:00:00Z' },
    },
    '/reviews/r1/permission-revocations',
    { reason: '撤回', withdrawal_received_at: '2026-01-02T00:00:00Z' },
  ],
  [
    'CORRECT',
    { kind: 'CORRECT', id: 'r1', input: { ...intake, version: 5, reason: '訂正' } },
    '/reviews/r1/corrections',
    { ...intake, reason: '訂正' },
  ],
] as [string, ReviewCommand, string, object][])(
  '%s は口コミの版を If-Match で送り、本文に版を入れない',
  async (_, command, path, body) => {
    await reviewApi.write(command, 'key', config);
    expect(apiClient.post).toHaveBeenCalledWith(path, { ...body, dedupe_key: 'key' }, withVersion);
  }
);

it('公開設定は口コミの版を If-Match で送り、本文に版を入れない', async () => {
  const publication = {
    published: true,
    publish_from: null,
    publish_until: null,
    display_order: null,
  };
  await reviewApi.write(
    { kind: 'PUBLISH', id: 'r1', input: { ...publication, version: 5 } },
    'key',
    config
  );
  expect(apiClient.put).toHaveBeenCalledWith(
    '/reviews/r1/publication',
    { ...publication, dedupe_key: 'key' },
    withVersion
  );
});

it('受付は If-Match を送らない', async () => {
  await reviewApi.write({ kind: 'CREATE', input: intake }, 'key', config);
  expect(apiClient.post).toHaveBeenCalledWith('/reviews', { ...intake, dedupe_key: 'key' }, config);
});
