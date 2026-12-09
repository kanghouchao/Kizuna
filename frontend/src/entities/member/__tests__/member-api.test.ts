import { memberApi } from '@/entities/member';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: {
    get: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    post: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    put: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
  },
}));

describe('member api', () => {
  it('register POSTs /members', async () => {
    const res = await memberApi.register({
      email: 'member@example.com',
      password: 'password1234',
      display_name: '会員花子',
    });
    expect(res).toEqual({ ok: true, url: '/members' });
  });

  it('home GETs /me/member', async () => {
    const res = await memberApi.home();
    expect(res).toEqual({ ok: true, url: '/me/member' });
  });

  it('withdraw POSTs /me/member/withdrawal with the reason and the member version in If-Match', async () => {
    const client = jest.requireMock('@/shared/api/client').default;
    await expect(memberApi.withdraw({ reason: '引っ越し' }, 3)).resolves.toBeUndefined();
    expect(client.post).toHaveBeenCalledWith(
      '/me/member/withdrawal',
      { reason: '引っ越し' },
      { headers: { 'If-Match': '"3"' } }
    );
  });

  it('notificationSettings GETs /me/member/notification-settings', async () => {
    const res = await memberApi.notificationSettings();
    expect(res).toEqual({ ok: true, url: '/me/member/notification-settings' });
  });

  it('chooseNotification PUTs the status to the purpose sub-resource', async () => {
    const client = jest.requireMock('@/shared/api/client').default;
    const res = await memberApi.chooseNotification('BUSINESS', 'ALLOWED');
    expect(client.put).toHaveBeenCalledWith('/me/member/notification-settings/BUSINESS', {
      status: 'ALLOWED',
    });
    expect(res).toEqual({ ok: true, url: '/me/member/notification-settings/BUSINESS' });
  });
});

describe('admin member api', () => {
  const client = () => jest.requireMock('@/shared/api/client').default;

  it('list GETs /members with status, search and paging, and normalizes the page', async () => {
    client().get.mockResolvedValueOnce({
      data: { content: [{ id: 1 }], page: { number: 0, total_pages: 1, total_elements: 1 } },
    });
    const { adminMemberApi } = await import('@/entities/member');
    const page = await adminMemberApi.list({ page: 0, size: 20, status: 'WITHDRAWN', search: 'x' });
    expect(client().get).toHaveBeenLastCalledWith('/members', {
      params: { page: 0, size: 20, status: 'WITHDRAWN', search: 'x' },
    });
    expect(page).toEqual({ rows: [{ id: 1 }], page: 0, pageCount: 1, total: 1 });
  });

  it('pointEntries GETs the paged sub-resource and withdraw POSTs the reason with the member version in If-Match', async () => {
    client().get.mockResolvedValueOnce({
      data: { content: [], page: { number: 1, total_pages: 2, total_elements: 21 } },
    });
    const { adminMemberApi } = await import('@/entities/member');
    const page = await adminMemberApi.pointEntries(7, { page: 1, size: 20 });
    expect(client().get).toHaveBeenLastCalledWith('/members/7/point-entries', {
      params: { page: 1, size: 20 },
    });
    expect(page).toEqual({ rows: [], page: 1, pageCount: 2, total: 21 });
    await adminMemberApi.withdraw(7, { reason: '電話依頼' }, 4);
    expect(client().post).toHaveBeenLastCalledWith(
      '/members/7/withdrawal',
      { reason: '電話依頼' },
      { headers: { 'If-Match': '"4"' } }
    );
  });
});
