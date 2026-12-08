import { surveyApi, type SurveyCommand } from '@/entities/survey';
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
const definition = { title: '題名', questions: [] };
const answers = {
  received_via: 'PAPER' as const,
  received_at: '2026-01-01T00:00:00Z',
  answers: [],
};

beforeEach(() => jest.clearAllMocks());

it('下書きの差し替えは設問版の版を If-Match で送り、本文に版を入れない', async () => {
  await surveyApi.write(
    { kind: 'REPLACE', sid: 's1', rid: 'r1', input: { ...definition, version: 5 } },
    'key',
    config
  );
  expect(apiClient.put).toHaveBeenCalledWith(
    '/surveys/s1/revisions/r1',
    { ...definition, dedupe_key: 'key' },
    withVersion
  );
});

it.each([
  [
    'OPEN',
    { kind: 'OPEN', sid: 's1', rid: 'r1', input: { version: 5, reason: '理由' } },
    '/surveys/s1/revisions/r1/openings',
    { reason: '理由' },
  ],
  [
    'CLOSE',
    { kind: 'CLOSE', sid: 's1', rid: 'r1', input: { version: 5, reason: '理由' } },
    '/surveys/s1/revisions/r1/closures',
    { reason: '理由' },
  ],
  [
    'WITHDRAW',
    { kind: 'WITHDRAW', aid: 'a1', input: { version: 5, reason: '理由' } },
    '/survey-responses/a1/withdrawals',
    { reason: '理由' },
  ],
  [
    'CORRECT',
    { kind: 'CORRECT', aid: 'a1', input: { ...answers, version: 5, reason: '理由' } },
    '/survey-responses/a1/corrections',
    { ...answers, reason: '理由' },
  ],
] as [string, SurveyCommand, string, object][])(
  '%s は対象の版を If-Match で送り、本文に版を入れない',
  async (_, command, path, body) => {
    await surveyApi.write(command, 'key', config);
    expect(apiClient.post).toHaveBeenCalledWith(path, { ...body, dedupe_key: 'key' }, withVersion);
  }
);

it('回答の受付は If-Match を送らず、前提の設問版の版を本文に残す', async () => {
  await surveyApi.write(
    { kind: 'RECEIVE', sid: 's1', rid: 'r1', input: { ...answers, revision_version: 4 } },
    'key',
    config
  );
  expect(apiClient.post).toHaveBeenCalledWith(
    '/surveys/s1/revisions/r1/responses',
    { ...answers, revision_version: 4, dedupe_key: 'key' },
    config
  );
});

it('作成と改版は If-Match を送らない', async () => {
  await surveyApi.write({ kind: 'CREATE', input: definition }, 'key', config);
  await surveyApi.write(
    { kind: 'REVISE', sid: 's1', input: { ...definition, based_on_revision_id: 'r1' } },
    'key',
    config
  );
  expect(jest.mocked(apiClient.post).mock.calls).toEqual([
    ['/surveys', { ...definition, dedupe_key: 'key' }, config],
    [
      '/surveys/s1/revisions',
      { ...definition, based_on_revision_id: 'r1', dedupe_key: 'key' },
      config,
    ],
  ]);
});
