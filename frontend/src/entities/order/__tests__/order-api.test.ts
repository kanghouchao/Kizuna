import {
  memberOrderApplicationApi,
  memberReceiptApi,
  memberVisitApi,
  orderApi,
  orderApplicationApi,
} from '@/entities/order';
import { apiClient } from '@/shared/api';
import { ClientDataError } from '@/shared/lib';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: {
    get: jest.fn(async (_url: string) => ({ data: { ok: true, url: _url } })),
    post: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    put: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    delete: jest.fn(async () => ({ data: undefined })),
  },
}));

const mockedGet = apiClient.get as jest.Mock;
const mockedPost = apiClient.post as jest.Mock;
const mockedPut = apiClient.put as jest.Mock;

/**
 * 版を照合する書き込みは、URL が指す資源の版を If-Match で送り、本文には載せない。本文に残すと
 * サーバは未知の項目として 400 を返す。
 */
describe('版を照合する書き込み', () => {
  const versioned: [string, () => Promise<unknown>, jest.Mock, string, unknown][] = [
    ['update', () => orderApi.update('o1', 7, { pax: 3 }), mockedPut, '/orders/o1', { pax: 3 }],
    [
      'previewUpdate',
      () => orderApi.previewUpdate('o1', 7, { pax: 3 }),
      mockedPost,
      '/orders/o1/preview',
      { pax: 3 },
    ],
    [
      'complete',
      () => orderApi.complete('o1', 7, { fee_lines: [] }),
      mockedPost,
      '/orders/o1/completion',
      { fee_lines: [] },
    ],
    [
      'completionPreview',
      () => orderApi.completionPreview('o1', 7, { fee_lines: [] }),
      mockedPost,
      '/orders/o1/completion-preview',
      { fee_lines: [] },
    ],
    [
      'correct',
      () => orderApi.correct('o1', 7, { reason: 'r', fee_lines: [] }),
      mockedPost,
      '/orders/o1/corrections',
      { reason: 'r', fee_lines: [] },
    ],
    [
      'previewCorrection',
      () => orderApi.previewCorrection('o1', 7, { reason: 'r', fee_lines: [] }),
      mockedPost,
      '/orders/o1/correction-preview',
      { reason: 'r', fee_lines: [] },
    ],
    [
      'invalidateCompletion',
      () => orderApi.invalidateCompletion('o1', 7, '未提供'),
      mockedPost,
      '/orders/o1/completion-invalidation',
      { reason: '未提供' },
    ],
    [
      'start',
      () => orderApi.start('o1', 7, '到着'),
      mockedPost,
      '/orders/o1/start',
      { reason: '到着' },
    ],
    [
      'cancel',
      () => orderApi.cancel('o1', 7, { reason: '客都合' }),
      mockedPost,
      '/orders/o1/cancellation',
      { reason: '客都合' },
    ],
    [
      'pointRollback',
      () => orderApi.pointRollback('o1', 7, { reason: '誤付与', expected_offset_amount: 0 }),
      mockedPost,
      '/orders/o1/point-rollback',
      { reason: '誤付与', expected_offset_amount: 0 },
    ],
    [
      'invalidateAttribution',
      () => orderApi.invalidateAttribution('o1', 7, { attribution_id: 501, reason: '取り違え' }),
      mockedPost,
      '/orders/o1/attribution/invalidation',
      { attribution_id: 501, reason: '取り違え' },
    ],
    [
      'orderApplicationApi.previewConfirmation',
      () =>
        orderApplicationApi.previewConfirmation('a1', 7, {
          course_id: 'c1',
          business_date: '2026-08-20',
        }),
      mockedPost,
      '/order-applications/a1/confirmation-preview',
      { course_id: 'c1', business_date: '2026-08-20' },
    ],
    [
      'orderApplicationApi.confirm',
      () => orderApplicationApi.confirm('a1', 7, { course_id: 'c1', business_date: '2026-08-20' }),
      mockedPost,
      '/order-applications/a1/confirmation',
      { course_id: 'c1', business_date: '2026-08-20' },
    ],
    [
      'orderApplicationApi.decline',
      () => orderApplicationApi.decline('a1', 7, { reason: '満席' }),
      mockedPost,
      '/order-applications/a1/refusal',
      { reason: '満席' },
    ],
    [
      'memberOrderApplicationApi.withdraw',
      () => memberOrderApplicationApi.withdraw('a1', 7),
      mockedPost,
      '/me/order-applications/a1/withdrawal',
      undefined,
    ],
  ];

  it.each(versioned)('%s は版を If-Match で送る', async (_name, call, method, url, body) => {
    jest.clearAllMocks();
    await call();
    expect(method).toHaveBeenCalledWith(url, body, { headers: { 'If-Match': '"7"' } });
  });
});

describe('orderApi', () => {
  it('list は /orders を GET し、Spring Page を PageResult へ正規化する', async () => {
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ id: 'o1' }],
        page: {
          total_pages: 3,
          total_elements: 25,
          size: 10,
          number: 1,
        },
      },
    });

    await expect(orderApi.list({ page: 1, size: 10 })).resolves.toEqual({
      rows: [{ id: 'o1' }],
      page: 1,
      pageCount: 3,
      total: 25,
    });
    expect(mockedGet).toHaveBeenCalledWith('/orders', { params: { page: 1, size: 10 } });
  });
  it('create は /orders を POST する', async () => {
    expect(await orderApi.create({} as never)).toEqual({ ok: true, url: '/orders' });
  });
  it('listReceptionists は /orders/receptionists を GET する', async () => {
    expect(await orderApi.listReceptionists()).toEqual({
      ok: true,
      url: '/orders/receptionists',
    });
  });
  it('listCastCandidates は受注側の指名候補の読み口を GET する', async () => {
    // キャスト管理一覧（/casts）を流用すると受注権限だけでは 403 になり、在籍停止も混ざる
    expect(await orderApi.listCastCandidates({ search: '花' })).toEqual({
      ok: true,
      url: '/orders/cast-candidates',
    });
    expect(mockedGet).toHaveBeenCalledWith('/orders/cast-candidates', {
      params: { search: '花' },
    });
  });
  it('get は受注 1 件を GET する', async () => {
    expect(await orderApi.get('o1')).toEqual({ ok: true, url: '/orders/o1' });
  });
  it('adminList は全店横断の受注一覧 /orders/cross-store を GET する', async () => {
    mockedGet.mockResolvedValueOnce({
      data: { content: [], page: { total_pages: 0, total_elements: 0, size: 20, number: 0 } },
    });
    await orderApi.adminList(0);
    expect(mockedGet).toHaveBeenCalledWith('/orders/cross-store', {
      params: { page: 0, size: 20, sort: 'createdAt,desc' },
    });
  });
  it('correctionHistory は横断一覧の行の店舗を X-Store-ID で名指す', async () => {
    mockedGet.mockResolvedValueOnce({
      data: { content: [], page: { total_pages: 0, total_elements: 0, size: 20, number: 0 } },
    });
    await orderApi.correctionHistory('o1', 0, 2);
    expect(mockedGet).toHaveBeenCalledWith('/orders/o1/corrections', {
      params: { page: 0, size: 20 },
      headers: { 'X-Store-ID': '2' },
    });
  });
  it('update は受注を PUT し、応答の受注を返す', async () => {
    expect(await orderApi.update('o1', 0, { pax: 3 })).toEqual({
      ok: true,
      url: '/orders/o1',
    });
  });
  it('cancel は取消の子リソースを POST し、本体を返さない', async () => {
    // 応答は 204。呼出側は一覧を取り直すだけで結果を読まない
    await expect(orderApi.cancel('o1', 3, { reason: '客都合' })).resolves.toBeUndefined();
  });
  it('listWorkQueue は群読み口を GET し、ページを正規化する', async () => {
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ id: 'o1' }],
        page: { total_pages: 3, total_elements: 41, size: 20, number: 1 },
      },
    });

    // 絞り込みは専用読み口の責務。受注一覧を取って手元で選り分ける形へは戻さない。
    await expect(
      orderApi.listWorkQueue({
        statuses: ['CONFIRMED', 'COMPLETED'],
        sort_key: 'PAX',
        desc: true,
        page: 1,
        size: 20,
      })
    ).resolves.toEqual({ rows: [{ id: 'o1' }], page: 1, pageCount: 3, total: 41 });
    expect(mockedGet).toHaveBeenCalledWith('/orders/work-queue', {
      params: {
        statuses: 'CONFIRMED,COMPLETED',
        sort_key: 'PAX',
        desc: true,
        page: 1,
        size: 20,
      },
    });
  });
  it('listWorkQueue は空欄の検索条件を要求から落とす', async () => {
    mockedGet.mockResolvedValueOnce({
      data: { content: [], page: { total_pages: 0, total_elements: 0, size: 20, number: 0 } },
    });

    await orderApi.listWorkQueue({
      statuses: ['CONFIRMED'],
      customer_name: '',
      business_date: '',
      size: 20,
    });

    // 空欄を送ると「絞り込んでいない」ことが要求から読めなくなる
    expect(mockedGet).toHaveBeenCalledWith('/orders/work-queue', {
      params: { statuses: 'CONFIRMED', size: 20 },
    });
  });
  it('listArchive はアーカイブを GET し、Spring Page を PageResult へ正規化する', async () => {
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ id: 'o1' }],
        page: { total_pages: 2, total_elements: 7, size: 5, number: 1 },
      },
    });

    await expect(
      orderApi.listArchive({ statuses: ['COMPLETED'], page: 1, size: 5 })
    ).resolves.toEqual({ rows: [{ id: 'o1' }], page: 1, pageCount: 2, total: 7 });
    expect(mockedGet).toHaveBeenCalledWith('/orders/archive', {
      params: { statuses: 'COMPLETED', page: 1, size: 5 },
    });
  });
  it('attribution は受注の帰属の現況を GET する', async () => {
    expect(await orderApi.attribution('o1')).toEqual({
      ok: true,
      url: '/orders/o1/attribution',
    });
  });
  it('invalidateAttribution は無効化の子リソースを POST し、訂正後の現況を返す', async () => {
    expect(
      await orderApi.invalidateAttribution('o1', 2, { attribution_id: 501, reason: '取り違え' })
    ).toEqual({
      ok: true,
      url: '/orders/o1/attribution/invalidation',
    });
  });
  it('reissueReceiptToken は伝票トークンの子リソースを POST する', async () => {
    expect(await orderApi.reissueReceiptToken('o1')).toEqual({
      ok: true,
      url: '/orders/o1/receipt-token',
    });
  });
});

describe('orderApplicationApi', () => {
  it('list は受付箱を GET し、状態をカンマ区切りで送ってページを正規化する', async () => {
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ id: 'a1' }],
        page: { total_pages: 3, total_elements: 41, size: 20, number: 1 },
      },
    });

    await expect(
      orderApplicationApi.list({ statuses: ['PENDING'], page: 1, size: 20 })
    ).resolves.toEqual({ rows: [{ id: 'a1' }], page: 1, pageCount: 3, total: 41 });
    expect(mockedGet).toHaveBeenCalledWith('/order-applications', {
      params: { statuses: 'PENDING', page: 1, size: 20 },
    });
  });
  it('confirm は確定の子リソースへ確定内容を POST し、生成された受注を返す', async () => {
    expect(
      await orderApplicationApi.confirm('a1', 4, {
        course_id: 'course-1',
        business_date: '2026-08-20',
        pax: 2,
      })
    ).toEqual({
      ok: true,
      url: '/order-applications/a1/confirmation',
    });
  });
  it('decline は謝絶の子リソースへ理由を POST し、本体を返さない', async () => {
    await expect(orderApplicationApi.decline('a1', 4, { reason: '満席' })).resolves.toBeUndefined();
  });
});

describe('memberOrderApplicationApi', () => {
  it('list は /me/order-applications をページ番号で GET し、ページを正規化する', async () => {
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ id: 'a1' }],
        page: { total_pages: 1, total_elements: 1, size: 20, number: 0 },
      },
    });

    await expect(memberOrderApplicationApi.list(0)).resolves.toEqual({
      rows: [{ id: 'a1' }],
      page: 0,
      pageCount: 1,
      total: 1,
    });
    expect(mockedGet).toHaveBeenCalledWith('/me/order-applications', {
      params: { page: 0, size: 20 },
    });
  });
  it('create は /me/order-applications を POST する', async () => {
    expect(await memberOrderApplicationApi.create({} as never)).toEqual({
      ok: true,
      url: '/me/order-applications',
    });
  });
  it('withdraw は取り下げの子リソースを POST する', async () => {
    expect(await memberOrderApplicationApi.withdraw('a1', 1)).toEqual({
      ok: true,
      url: '/me/order-applications/a1/withdrawal',
    });
  });
});

describe('memberVisitApi', () => {
  it('list は来店履歴をページ番号で GET し、ページを正規化する', async () => {
    // 申請の追跡（/me/order-applications）とは別の読み口で、確定した来店だけを返す
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ granted_points: 120 }],
        page: {
          total_pages: 3,
          total_elements: 41,
          size: 20,
          number: 1,
        },
      },
    });

    await expect(memberVisitApi.list(1)).resolves.toEqual({
      rows: [{ granted_points: 120 }],
      page: 1,
      pageCount: 3,
      total: 41,
    });
    expect(mockedGet).toHaveBeenCalledWith('/me/visits', {
      params: { page: 1, size: 20 },
    });
  });
});

describe('memberReceiptApi', () => {
  it('claim は /me/receipts を POST し、トークンを本体で送る', async () => {
    // パスや問い合わせ文字列に載せると、90 日有効の生値がアクセスログに残る
    const mockedPost = apiClient.post as jest.Mock;
    mockedPost.mockResolvedValueOnce({ data: { granted_points: 120 } });

    await expect(memberReceiptApi.claim('tok3n')).resolves.toEqual({ granted_points: 120 });
    expect(mockedPost).toHaveBeenCalledWith('/me/receipts', { token: 'tok3n' });
  });
});

/**
 * 識別子を欠いた呼び出しは要求そのものを組まない。応答 DTO の項目はすべて可選なので、画面側が
 * `?? ''` で素通しすると単数の操作が一覧の URI へ飛び、届いた先の 404/405 が操作の失敗と
 * 見分けられなくなる。守りはアダプタの内側にあり、画面ごとに書かない。
 */
describe('識別子を欠いた orderApi / orderApplicationApi / memberOrderApplicationApi', () => {
  const calls: [string, () => Promise<unknown>, string][] = [
    ['get', () => orderApi.get(undefined), '受注'],
    ['update', () => orderApi.update(undefined, 0, {}), '受注'],
    ['cancel', () => orderApi.cancel(undefined, 0, { reason: 'r' }), '受注'],
    [
      'orderApplicationApi.confirm',
      () =>
        orderApplicationApi.confirm(undefined, 0, {
          course_id: 'course-1',
          business_date: '2026-08-20',
        }),
      '予約申請',
    ],
    [
      'orderApplicationApi.decline',
      () => orderApplicationApi.decline(undefined, 0, { reason: 'r' }),
      '予約申請',
    ],
    ['complete', () => orderApi.complete(undefined, 1, { fee_lines: [] }), '受注'],
    [
      'completionPreview',
      () => orderApi.completionPreview(undefined, 0, { fee_lines: [] }),
      '受注',
    ],
    ['attribution', () => orderApi.attribution(undefined), '受注'],
    [
      'invalidateAttribution',
      () => orderApi.invalidateAttribution(undefined, 0, { attribution_id: 1, reason: 'r' }),
      '受注',
    ],
    ['reissueReceiptToken', () => orderApi.reissueReceiptToken(undefined), '受注'],
    ['attributionCorrection', () => orderApi.attributionCorrection(undefined, 1), '受注'],
    [
      'correctAttributionPoints',
      () =>
        orderApi.correctAttributionPoints(undefined, {
          attribution_id: 1,
          points: 1,
          reason: 'r',
          idempotency_key: 'k',
        }),
      '受注',
    ],
    [
      'memberOrderApplicationApi.withdraw',
      () => memberOrderApplicationApi.withdraw(undefined, 0),
      '予約申請',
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
