import { serviceIdentityApi } from '@/entities/user';
import { apiClient } from '@/shared/api';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: {
    get: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    post: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    put: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
  },
}));

describe('serviceIdentityApi', () => {
  it('update は /service-identities/:id を PUT し、版を本文ではなく If-Match で送る', async () => {
    const res = await serviceIdentityApi.update(5, { role_ids: [1], store_ids: [2] }, 3);
    expect(res).toEqual({ ok: true, url: '/service-identities/5' });
    expect(apiClient.put).toHaveBeenLastCalledWith(
      '/service-identities/5',
      { role_ids: [1], store_ids: [2] },
      { headers: { 'If-Match': '"3"' } }
    );
  });
  it('suspend は本文なしで POST し、版を If-Match で送る', async () => {
    await serviceIdentityApi.suspend(5, 4);
    expect(apiClient.post).toHaveBeenLastCalledWith('/service-identities/5/suspension', undefined, {
      headers: { 'If-Match': '"4"' },
    });
  });
  it('resume は本文なしで POST し、版を If-Match で送る', async () => {
    await serviceIdentityApi.resume(5, 5);
    expect(apiClient.post).toHaveBeenLastCalledWith('/service-identities/5/resumption', undefined, {
      headers: { 'If-Match': '"5"' },
    });
  });
});
