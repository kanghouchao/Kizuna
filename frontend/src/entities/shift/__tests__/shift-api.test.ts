import { shiftApi } from '@/entities/shift';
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

describe('shiftApi', () => {
  it('list は /shifts を GET する', async () => {
    expect(await shiftApi.list({ from: '2026-07-01', to: '2026-07-31' })).toEqual({
      ok: true,
      url: '/shifts',
    });
  });
  it('create は /shifts を POST する', async () => {
    expect(
      await shiftApi.create({
        cast_id: 'c1',
        work_date: '2026-07-08',
        start_time: '18:00:00',
        end_time: '23:00:00',
      })
    ).toEqual({ ok: true, url: '/shifts' });
  });
  it('update は /shifts/:id へ版を If-Match に載せて PUT する', async () => {
    expect(await shiftApi.update('s1', { status: 'CONFIRMED' }, 3)).toEqual({
      ok: true,
      url: '/shifts/s1',
    });
    expect(apiClient.put).toHaveBeenLastCalledWith(
      '/shifts/s1',
      { status: 'CONFIRMED' },
      { headers: { 'If-Match': '"3"' } }
    );
  });
  it('changePublication は /shifts/:id/publication へ望む状態を明示して PUT する', async () => {
    // 相対的な反転で送ると、逐行の一括操作が取りこぼした行を裏返してしまう
    expect(await shiftApi.changePublication('s1', false, 4)).toEqual({
      ok: true,
      url: '/shifts/s1/publication',
    });
    expect(apiClient.put).toHaveBeenLastCalledWith(
      '/shifts/s1/publication',
      { published: false },
      { headers: { 'If-Match': '"4"' } }
    );
  });
  it('delete は /shifts/:id へ版を If-Match に載せて DELETE する', async () => {
    await expect(shiftApi.delete('s1', 5)).resolves.toBeUndefined();
    expect(apiClient.delete).toHaveBeenLastCalledWith('/shifts/s1', {
      headers: { 'If-Match': '"5"' },
    });
  });
  it('confirmedCasts は /shifts/casts を GET する', async () => {
    expect(await shiftApi.confirmedCasts({ store_id: 1, date: '2026-08-10' })).toEqual({
      ok: true,
      url: '/shifts/casts',
    });
  });
  it('mySchedule は /me/schedule を GET する', async () => {
    expect(await shiftApi.mySchedule({ from: '2026-07-19', to: '2026-07-25' })).toEqual({
      ok: true,
      url: '/me/schedule',
    });
  });
  it('submitShiftRequest は /me/shift-requests を POST する', async () => {
    expect(
      await shiftApi.submitShiftRequest({
        store_id: 1,
        work_date: '2026-07-24',
        start_time: '18:00:00',
        end_time: '23:00:00',
      })
    ).toEqual({ ok: true, url: '/me/shift-requests' });
  });
  it('submitShiftChangeRequest は /me/shift-requests/changes を POST する', async () => {
    expect(
      await shiftApi.submitShiftChangeRequest({
        shift_id: 'sh1',
        work_date: '2026-07-24',
        start_time: '19:00:00',
        end_time: '22:00:00',
      })
    ).toEqual({ ok: true, url: '/me/shift-requests/changes' });
  });
  it('myShiftRequests は /me/shift-requests をページ番号で GET し、Spring の Page を正規化する', async () => {
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ id: 'r1' }],
        page: { number: 1, size: 20, total_pages: 3, total_elements: 41 },
      },
    });

    await expect(shiftApi.myShiftRequests(1)).resolves.toEqual({
      rows: [{ id: 'r1' }],
      page: 1,
      pageCount: 3,
      total: 41,
    });
    expect(mockedGet).toHaveBeenLastCalledWith('/me/shift-requests', {
      params: { page: 1, size: 20 },
    });
  });
  it('myStores は /me/stores を GET する', async () => {
    expect(await shiftApi.myStores()).toEqual({ ok: true, url: '/me/stores' });
  });
  it('listShiftRequests は /shift-requests を GET する', async () => {
    expect(await shiftApi.listShiftRequests({ status: 'PENDING' })).toEqual({
      ok: true,
      url: '/shift-requests',
    });
  });
  it('approveShiftRequest は /shift-requests/:id/approval へ版を If-Match に載せて POST する', async () => {
    expect(await shiftApi.approveShiftRequest('sr1', 2)).toEqual({
      ok: true,
      url: '/shift-requests/sr1/approval',
    });
    // 本体を付けないことが「既定の公開可で生まれる」の表明。空オブジェクトを送ると
    // 変更申請の承認で後端の拒否条件に触れる
    expect(apiClient.post).toHaveBeenLastCalledWith('/shift-requests/sr1/approval', undefined, {
      headers: { 'If-Match': '"2"' },
    });
  });
  it('approveShiftRequest は公開可否を渡すと本体に載せる', async () => {
    await shiftApi.approveShiftRequest('sr1', 2, false);
    expect(apiClient.post).toHaveBeenLastCalledWith(
      '/shift-requests/sr1/approval',
      { published: false },
      { headers: { 'If-Match': '"2"' } }
    );
  });
  it('declineShiftRequest は /shift-requests/:id/rejection へ版を If-Match に載せて POST する', async () => {
    expect(await shiftApi.declineShiftRequest('sr1', 6)).toEqual({
      ok: true,
      url: '/shift-requests/sr1/rejection',
    });
    expect(apiClient.post).toHaveBeenLastCalledWith('/shift-requests/sr1/rejection', undefined, {
      headers: { 'If-Match': '"6"' },
    });
  });
});

/**
 * 識別子を欠いた呼び出しは要求そのものを組まない。応答 DTO の項目はすべて可選なので、画面側が
 * `?? ''` で素通しすると単数の操作が一覧の URI へ飛び、届いた先の 404/405 が操作の失敗と
 * 見分けられなくなる。守りはアダプタの内側にあり、画面ごとに書かない。
 */
describe('識別子を欠いた shiftApi', () => {
  const calls: [string, () => Promise<unknown>, string][] = [
    ['update', () => shiftApi.update(undefined, {}, 0), 'シフト'],
    ['changePublication', () => shiftApi.changePublication(undefined, true, 0), 'シフト'],
    ['delete', () => shiftApi.delete(undefined, 0), 'シフト'],
    ['approveShiftRequest', () => shiftApi.approveShiftRequest(undefined, 0), '出勤希望'],
    ['declineShiftRequest', () => shiftApi.declineShiftRequest(undefined, 0), '出勤希望'],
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
