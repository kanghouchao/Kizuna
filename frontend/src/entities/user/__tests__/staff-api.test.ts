import { roleApi, staffApi } from '@/entities/user';
import { apiClient } from '@/shared/api';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: {
    get: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    post: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    put: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    delete: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
  },
}));

describe('staffApi', () => {
  // 一覧は他一覧と同形の Spring Page 形（0 起点）
  it('list は /staff を page/size/search 付きで GET し正規化ページを返す', async () => {
    (apiClient.get as jest.Mock).mockResolvedValueOnce({
      data: {
        content: [{ id: 1 }],
        page: { total_pages: 3, total_elements: 21, size: 10, number: 1 },
      },
    });

    const res = await staffApi.list({ page: 1, size: 10, search: '山田' });

    expect(res).toEqual({ rows: [{ id: 1 }], page: 1, pageCount: 3, total: 21 });
    expect(apiClient.get).toHaveBeenCalledWith('/staff', {
      params: { page: 1, size: 10, search: '山田', storeId: undefined },
    });
  });
  // 店舗絞り込みはバックエンドの @RequestParam 名に合わせて storeId（クエリはキャメルのまま）
  it('list は storeId をそのままの名前でクエリへ載せる', async () => {
    (apiClient.get as jest.Mock).mockResolvedValueOnce({
      data: { content: [], page: { total_pages: 0, total_elements: 0, size: 10, number: 0 } },
    });

    await staffApi.list({ page: 0, size: 10, storeId: 9 });

    expect(apiClient.get).toHaveBeenCalledWith('/staff', {
      params: { page: 0, size: 10, search: undefined, storeId: 9 },
    });
  });
  it('get は /staff/{id} を GET する', async () => {
    const res = await staffApi.get(7);
    expect(res).toEqual({ ok: true, url: '/staff/7' });
  });
  it('create は /staff を POST する', async () => {
    const res = await staffApi.create({
      email: 'staff@example.com',
      password: 'pass1234',
      display_name: '新規スタッフ',
      role_ids: [2],
      store_ids: [1],
    });
    expect(res).toEqual({ ok: true, url: '/staff' });
    // 授権はロール id の配列で送る（応答側の roles: {id,name}[] とは非対称）
    expect(apiClient.post).toHaveBeenCalledWith(
      '/staff',
      expect.objectContaining({ role_ids: [2] })
    );
  });
  it('update は /staff/:id を PUT し、版を本文ではなく If-Match で送る', async () => {
    const res = await staffApi.update(1, { role_ids: [1, 2], store_ids: [] }, 7);
    expect(res).toEqual({ ok: true, url: '/staff/1' });
    expect(apiClient.put).toHaveBeenLastCalledWith(
      '/staff/1',
      { role_ids: [1, 2], store_ids: [] },
      { headers: { 'If-Match': '"7"' } }
    );
  });
  it('grantableRoles は /staff/grantable-roles を GET する', async () => {
    const res = await staffApi.grantableRoles();
    expect(res).toEqual({ ok: true, url: '/staff/grantable-roles' });
  });
  // 停止・再開は本体を持たない専用端点で、版は If-Match で送る
  it('suspend は /staff/{id}/suspension を本文なしで POST し、版を If-Match で送る', async () => {
    await staffApi.suspend(7, 3);
    expect(apiClient.post).toHaveBeenLastCalledWith('/staff/7/suspension', undefined, {
      headers: { 'If-Match': '"3"' },
    });
  });
  it('resume は /staff/{id}/resumption を本文なしで POST し、版を If-Match で送る', async () => {
    await staffApi.resume(7, 4);
    expect(apiClient.post).toHaveBeenLastCalledWith('/staff/7/resumption', undefined, {
      headers: { 'If-Match': '"4"' },
    });
  });
  // 仮パスワードの生値はこの応答にしか現れないので、本体をそのまま返す
  it('resetPassword は /staff/{id}/password-reset を POST し応答本体を返す', async () => {
    (apiClient.post as jest.Mock).mockResolvedValueOnce({
      data: { temporary_password: 'test-temporary-password' },
    });

    const res = await staffApi.resetPassword(7);

    expect(res).toEqual({ temporary_password: 'test-temporary-password' });
    expect(apiClient.post).toHaveBeenCalledWith('/staff/7/password-reset');
  });
});

describe('roleApi', () => {
  it('list は /roles を GET する', async () => {
    const res = await roleApi.list();
    expect(res).toEqual({ ok: true, url: '/roles' });
  });
  it('get は /roles/{id} を GET する', async () => {
    const res = await roleApi.get(5);
    expect(res).toEqual({ ok: true, url: '/roles/5' });
  });
  it('create は /roles を POST する', async () => {
    const res = await roleApi.create({
      name: '受付担当',
      permissions: ['ORDER_MANAGE'],
    });
    expect(res).toEqual({ ok: true, url: '/roles' });
    // 権限コードは接頭辞なしの素の enum 名で送る（PERM_ は JWT authorities 内部だけの形式）
    expect(apiClient.post).toHaveBeenCalledWith('/roles', {
      name: '受付担当',
      permissions: ['ORDER_MANAGE'],
    });
  });
  it('update は /roles/:id を PUT し、版を本文ではなく If-Match で送る', async () => {
    const res = await roleApi.update(
      5,
      { name: '受付担当', permissions: ['ORDER_MANAGE', 'CUSTOMER_MANAGE'] },
      3
    );
    expect(res).toEqual({ ok: true, url: '/roles/5' });
    expect(apiClient.put).toHaveBeenLastCalledWith(
      '/roles/5',
      { name: '受付担当', permissions: ['ORDER_MANAGE', 'CUSTOMER_MANAGE'] },
      { headers: { 'If-Match': '"3"' } }
    );
  });
  it('remove は /roles/:id を DELETE し、版を If-Match で送る', async () => {
    await roleApi.remove(5, 2);
    expect(apiClient.delete).toHaveBeenLastCalledWith('/roles/5', {
      headers: { 'If-Match': '"2"' },
    });
  });
  it('permissions は /permissions を GET する', async () => {
    const res = await roleApi.permissions();
    expect(res).toEqual({ ok: true, url: '/permissions' });
  });
});
