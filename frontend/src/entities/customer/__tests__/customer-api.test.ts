const mergeInput = {
  merged_customer_id: 'c2',
  preview_token: 'proof',
  preferred_contacts: { phone: null, email: null, line: null },
  warnings_acknowledged: true,
  operation_reason: '重複を確認',
};
import { customerApi } from '@/entities/customer';
import { apiClient } from '@/shared/api';
import { ClientDataError } from '@/shared/lib';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: {
    get: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    post: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    put: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    delete: jest.fn(async () => ({ data: undefined })),
  },
}));

const mockedGet = apiClient.get as jest.Mock;
const mockedPost = apiClient.post as jest.Mock;
const ifMatch5 = { headers: { 'If-Match': '"5"' } };

describe('customerApi', () => {
  it('list は /customers を GET し、Spring Page を PageResult へ正規化する', async () => {
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ id: 'c1' }],
        page: {
          total_pages: 2,
          total_elements: 21,
          size: 20,
          number: 0,
        },
      },
    });

    await expect(customerApi.list({ page: 0, size: 20, search: '山田' })).resolves.toEqual({
      rows: [{ id: 'c1' }],
      page: 0,
      pageCount: 2,
      total: 21,
    });
    expect(mockedGet).toHaveBeenCalledWith('/customers', {
      params: { page: 0, size: 20, search: '山田' },
    });
  });
  it('get は /customers/:id を GET する', async () => {
    expect(await customerApi.get('c1')).toEqual({ ok: true, url: '/customers/c1' });
  });
  it('duplicates は /customers/duplicates を GET し、ページを正規化する', async () => {
    // 字面セグメント。/{id} と同じパス空間に住むので、綴りが変わると詳細取得へ吸われる
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ phone_number: '090-1111-2222', customers: [] }],
        page: {
          number: 1,
          size: 20,
          total_pages: 2,
          total_elements: 21,
        },
      },
    });

    await expect(customerApi.duplicates(1, { type: 'PHONE' })).resolves.toEqual({
      rows: [{ phone_number: '090-1111-2222', customers: [] }],
      page: 1,
      pageCount: 2,
      total: 21,
    });
    expect(mockedGet).toHaveBeenLastCalledWith('/customers/duplicates', {
      params: { page: 1, size: 20, type: 'PHONE' },
    });
  });
  it('mergeComparison は 2 つの ids を同じキーの繰り返しで GET する', async () => {
    // axios の配列 params は既定で `ids[]=` になり、Spring の `ids` に束縛されない。
    // 綴りが変わると読み口は常に 400 を返す
    await customerApi.mergeComparison('c1', 'c2');

    expect(mockedGet).toHaveBeenLastCalledWith('/customers/merge-comparison?ids=c1&ids=c2');
  });
  it('merge は確認済み資料と理由を送信する', async () => {
    await customerApi.merge('c1', mergeInput);
    expect(mockedPost).toHaveBeenLastCalledWith('/customers/c1/merges', mergeInput);
  });
  it('mergeHistory は同じ merges を GET し、ページを正規化する', async () => {
    // 実行（POST）と読み（GET）が同じパスに載る。GET は両方向の統合を返すので、
    // パスの {id} は「存続行」ではなく「この統合に関与した行」を意味する
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ id: 'm1', direction: 'SURVIVING' }],
        page: {
          number: 1,
          size: 20,
          total_pages: 2,
          total_elements: 21,
        },
      },
    });

    await expect(customerApi.mergeHistory('c1', 1)).resolves.toEqual({
      rows: [{ id: 'm1', direction: 'SURVIVING' }],
      page: 1,
      pageCount: 2,
      total: 21,
    });
    expect(mockedGet).toHaveBeenLastCalledWith('/customers/c1/merges', {
      params: { page: 1, size: 20 },
    });
  });
  it('create は /customers を POST する', async () => {
    expect(await customerApi.create({ name: 'A' })).toEqual({
      ok: true,
      url: '/customers',
    });
  });
  it('update は /customers/:id を PUT し、版を本文ではなく If-Match で送る', async () => {
    expect(await customerApi.update('c1', { name: 'A' }, 5)).toEqual({
      ok: true,
      url: '/customers/c1',
    });
    expect(apiClient.put).toHaveBeenLastCalledWith('/customers/c1', { name: 'A' }, ifMatch5);
  });
  it('delete は /customers/:id を DELETE し、版を If-Match で送る', async () => {
    await expect(customerApi.delete('c1', 5)).resolves.toBeUndefined();
    expect(apiClient.delete).toHaveBeenLastCalledWith('/customers/c1', ifMatch5);
  });
  it('連絡先の更新・可否・削除は、版を本文ではなく If-Match で送る', async () => {
    const value = { type: 'PHONE', value: '09011112222' } as const;
    const permission = { status: 'DENIED', source: '電話', reason: '本人' } as const;
    await customerApi.updateContact('c1', 'k1', value, 5);
    expect(apiClient.put).toHaveBeenLastCalledWith('/customers/c1/contacts/k1', value, ifMatch5);
    await customerApi.setContactPermission('c1', 'k1', 'MARKETING', permission, 5);
    expect(apiClient.put).toHaveBeenLastCalledWith(
      '/customers/c1/contacts/k1/permissions/MARKETING',
      permission,
      ifMatch5
    );
    await customerApi.deleteContact('c1', 'k1', 5);
    expect(apiClient.delete).toHaveBeenLastCalledWith('/customers/c1/contacts/k1', ifMatch5);
  });
  it('優先の指定と解除は本文を持たず、連絡先の版を If-Match で送る', async () => {
    await customerApi.preferContact('c1', 'k1', 5);
    expect(apiClient.put).toHaveBeenLastCalledWith(
      '/customers/c1/contacts/k1/preference',
      undefined,
      ifMatch5
    );
    await customerApi.unpreferContact('c1', 'k1', 5);
    expect(apiClient.delete).toHaveBeenLastCalledWith(
      '/customers/c1/contacts/k1/preference',
      ifMatch5
    );
  });
  it('linkMember は member-link を snake_case の本文で POST する', async () => {
    expect(await customerApi.linkMember('c1', { member_code: '123456789012' })).toEqual({
      ok: true,
      url: '/customers/c1/member-link',
    });
    expect(mockedPost).toHaveBeenLastCalledWith('/customers/c1/member-link', {
      member_code: '123456789012',
    });
  });
  it('unlinkMember は名指した紐づけの releases へ理由だけを POST し、版を If-Match で送る', async () => {
    await expect(
      customerApi.unlinkMember('c1', { id: 'l1', version: 5 }, { operation_reason: '本人依頼' })
    ).resolves.toBeUndefined();
    expect(mockedPost).toHaveBeenLastCalledWith(
      '/customers/c1/member-link/l1/releases',
      { operation_reason: '本人依頼' },
      ifMatch5
    );
  });
  it('memberLink は現に有効な紐づけを GET する', async () => {
    mockedGet.mockResolvedValueOnce({ data: { linked: true, member_code: '123456789012' } });

    await expect(customerApi.memberLink('c1')).resolves.toEqual({
      linked: true,
      member_code: '123456789012',
    });
    expect(mockedGet).toHaveBeenLastCalledWith('/customers/c1/member-link');
  });
  it('memberLinkHistory は member-link/history を GET し、ページを正規化する', async () => {
    mockedGet.mockResolvedValueOnce({
      data: {
        content: [{ id: 'l1', status: 'ACTIVE' }],
        page: {
          number: 1,
          size: 20,
          total_pages: 2,
          total_elements: 21,
        },
      },
    });

    await expect(customerApi.memberLinkHistory('c1', 1)).resolves.toEqual({
      rows: [{ id: 'l1', status: 'ACTIVE' }],
      page: 1,
      pageCount: 2,
      total: 21,
    });
    expect(mockedGet).toHaveBeenLastCalledWith('/customers/c1/member-link/history', {
      params: { page: 1, size: 20 },
    });
  });
  it('memberPointBalance は member-point-balance を GET する', async () => {
    mockedGet.mockResolvedValueOnce({ data: { linked: true, balance: 120 } });

    await expect(customerApi.memberPointBalance('c1')).resolves.toEqual({
      linked: true,
      balance: 120,
    });
    expect(mockedGet).toHaveBeenLastCalledWith('/customers/c1/member-point-balance');
  });
  it('adjustPoints は point-adjustments を snake_case の本文で POST する', async () => {
    mockedPost.mockResolvedValueOnce({ data: { linked: true, balance: 220 } });

    await expect(
      customerApi.adjustPoints('c1', {
        delta: 100,
        reason: '手動付与',
        expires_on: '2026-12-31',
        idempotency_key: 'idem-1',
      })
    ).resolves.toEqual({ linked: true, balance: 220 });
    expect(mockedPost).toHaveBeenLastCalledWith('/customers/c1/point-adjustments', {
      delta: 100,
      reason: '手動付与',
      expires_on: '2026-12-31',
      idempotency_key: 'idem-1',
    });
  });
});

/**
 * 識別子を欠いた呼び出しは要求そのものを組まない。応答 DTO の項目はすべて可選なので、画面側が
 * `?? ''` で素通しすると単数の操作が一覧の URI へ飛び、届いた先の 404/405 が操作の失敗と
 * 見分けられなくなる。守りはアダプタの内側にあり、画面ごとに書かない。
 */
describe('識別子を欠いた customerApi', () => {
  const calls: [string, () => Promise<unknown>, string][] = [
    ['mergeComparison', () => customerApi.mergeComparison(undefined, 'c2'), '顧客'],
    ['get', () => customerApi.get(undefined), '顧客'],
    ['update', () => customerApi.update(undefined, {}, 0), '顧客'],
    ['delete', () => customerApi.delete(undefined, 0), '顧客'],
    ['merge（存続行）', () => customerApi.merge(undefined, mergeInput), '顧客'],
    [
      'merge（被統合行）',
      () => customerApi.merge('c1', { ...mergeInput, merged_customer_id: '' }),
      '顧客',
    ],
    ['mergeHistory', () => customerApi.mergeHistory(undefined), '顧客'],
    ['linkMember', () => customerApi.linkMember(undefined, { member_code: 'm1' }), '顧客'],
    [
      'unlinkMember',
      () =>
        customerApi.unlinkMember(
          undefined,
          { id: 'l1', version: 0 },
          { operation_reason: '本人依頼' }
        ),
      '顧客',
    ],
    ['memberLink', () => customerApi.memberLink(undefined), '顧客'],
    ['memberLinkHistory', () => customerApi.memberLinkHistory(undefined), '顧客'],
    ['memberPointBalance', () => customerApi.memberPointBalance(undefined), '顧客'],
    [
      'adjustPoints',
      () => customerApi.adjustPoints(undefined, { delta: 1, reason: 'r', idempotency_key: 'k' }),
      '顧客',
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
