import { castApi, castFieldDefinitionApi } from '@/entities/cast';
import { apiClient } from '@/shared/api';
import { ClientDataError } from '@/shared/lib';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: {
    get: jest.fn(async (_url: string) => ({ data: { ok: true, url: _url } })),
    post: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    put: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    patch: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    delete: jest.fn(async () => ({ data: undefined })),
  },
}));

const mockedGet = apiClient.get as jest.Mock;

describe('castApi', () => {
  it('list は /casts を GET し、Spring Page を PageResult へ正規化する', async () => {
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ id: 'c1' }],
        page: {
          total_pages: 5,
          total_elements: 100,
          size: 20,
          number: 2,
        },
      },
    });

    await expect(castApi.list({ page: 2, size: 20 })).resolves.toEqual({
      rows: [{ id: 'c1' }],
      page: 2,
      pageCount: 5,
      total: 100,
    });
    expect(mockedGet).toHaveBeenCalledWith('/casts', { params: { page: 2, size: 20 } });
  });
  it('get は /casts/:id を GET する', async () => {
    expect(await castApi.get('c1')).toEqual({ ok: true, url: '/casts/c1' });
  });
  it('create は /casts を POST する', async () => {
    expect(await castApi.create({ name: 'A', started_on: '2026-04-01' })).toEqual({
      ok: true,
      url: '/casts',
    });
  });
  it('update は /casts/:id を在籍の版の If-Match 付きで PUT する', async () => {
    expect(await castApi.update('c1', { name: '花' }, 3)).toEqual({ ok: true, url: '/casts/c1' });
    expect(apiClient.put).toHaveBeenLastCalledWith(
      '/casts/c1',
      { name: '花' },
      { headers: { 'If-Match': '"3"' } }
    );
  });
  it('delete は /casts/:id を在籍の版の If-Match 付きで DELETE する', async () => {
    await expect(castApi.delete('c1', 4)).resolves.toBeUndefined();
    expect(apiClient.delete).toHaveBeenLastCalledWith('/casts/c1', {
      headers: { 'If-Match': '"4"' },
    });
  });
  it('changePublication は公開状態を本文に、在籍の版を If-Match に載せて PATCH する', async () => {
    await castApi.changePublication('c1', 'PUBLISHED', 5);
    expect(apiClient.patch).toHaveBeenLastCalledWith(
      '/casts/c1/publication',
      { publication_status: 'PUBLISHED' },
      { headers: { 'If-Match': '"5"' } }
    );
  });
  it('listPublic は /casts/public を GET する', async () => {
    expect(await castApi.listPublic()).toEqual({ ok: true, url: '/casts/public' });
  });
  it('issueInvitation は /casts/:id/invitation を POST する', async () => {
    expect(await castApi.issueInvitation('c1')).toEqual({
      ok: true,
      url: '/casts/c1/invitation',
    });
  });
});

describe('castFieldDefinitionApi', () => {
  it('list は /casts/fields を GET する', async () => {
    expect(await castFieldDefinitionApi.list()).toEqual({
      ok: true,
      url: '/casts/fields',
    });
  });
  it('create は /casts/fields を POST する', async () => {
    expect(await castFieldDefinitionApi.create({ key: 'blood_type', label: '血液型' })).toEqual({
      ok: true,
      url: '/casts/fields',
    });
  });
  it('update は /casts/fields/:id を定義の版の If-Match 付きで PUT する', async () => {
    expect(await castFieldDefinitionApi.update('f1', { label: '血液型' }, 2)).toEqual({
      ok: true,
      url: '/casts/fields/f1',
    });
    expect(apiClient.put).toHaveBeenLastCalledWith(
      '/casts/fields/f1',
      { label: '血液型' },
      { headers: { 'If-Match': '"2"' } }
    );
  });
  it('delete は /casts/fields/:id を定義の版の If-Match 付きで DELETE する', async () => {
    await expect(castFieldDefinitionApi.delete('f1', 6)).resolves.toBeUndefined();
    expect(apiClient.delete).toHaveBeenLastCalledWith('/casts/fields/f1', {
      headers: { 'If-Match': '"6"' },
    });
  });
});

/**
 * 識別子を欠いた呼び出しは要求そのものを組まない。応答 DTO の項目はすべて可選なので、画面側が
 * `?? ''` で素通しすると単数の操作が一覧の URI へ飛び、届いた先の 404/405 が操作の失敗と
 * 見分けられなくなる。守りはアダプタの内側にあり、画面ごとに書かない。
 */
describe('識別子を欠いた castApi / castFieldDefinitionApi', () => {
  const calls: [string, () => Promise<unknown>, string][] = [
    ['castApi.get', () => castApi.get(undefined), 'キャスト'],
    ['castApi.update', () => castApi.update(undefined, {}, 0), 'キャスト'],
    ['castApi.delete', () => castApi.delete(undefined, 0), 'キャスト'],
    ['castApi.issueInvitation', () => castApi.issueInvitation(undefined), 'キャスト'],
    [
      'castFieldDefinitionApi.update',
      () => castFieldDefinitionApi.update(undefined, { label: 'x', display_order: 1 }, 0),
      'フィールド',
    ],
    [
      'castFieldDefinitionApi.delete',
      () => castFieldDefinitionApi.delete(undefined, 0),
      'フィールド',
    ],
  ];

  it.each(calls)('%s は要求を出さず、名乗る失敗を投げる', async (_name, call, label) => {
    jest.clearAllMocks();

    await expect(call()).rejects.toBeInstanceOf(ClientDataError);
    await expect(call()).rejects.toThrow(`${label}の識別子が取得できていません`);
    expect(apiClient.get).not.toHaveBeenCalled();
    expect(apiClient.post).not.toHaveBeenCalled();
    expect(apiClient.put).not.toHaveBeenCalled();
    expect(apiClient.delete).not.toHaveBeenCalled();
  });
});

it.each([
  ['suspend', 'suspension'],
  ['resume', 'resumption'],
  ['withdraw', 'withdrawal'],
] as const)('%s は在籍の版の If-Match 付きで専用状態操作を POST する', async (method, path) => {
  await castApi[method]('c1', 7);
  expect(apiClient.post).toHaveBeenLastCalledWith(`/casts/c1/${path}`, undefined, {
    headers: { 'If-Match': '"7"' },
  });
});

it.each([
  ['statusHistories', 'status-histories'],
  ['snapshots', 'snapshots'],
] as const)('%s は履歴のページ番号を渡し、Spring の Page を正規化する', async (method, path) => {
  mockedGet.mockResolvedValueOnce({
    data: {
      content: [{ id: 'h1' }],
      page: { number: 1, size: 20, total_pages: 2, total_elements: 21 },
    },
  });
  await expect(castApi[method]('c1', 1)).resolves.toEqual({
    rows: [{ id: 'h1' }],
    page: 1,
    pageCount: 2,
    total: 21,
  });
  expect(mockedGet).toHaveBeenLastCalledWith(`/casts/c1/${path}`, {
    params: { page: 1, size: 20 },
  });
});
