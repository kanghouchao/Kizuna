import { storeProfileApi } from '@/entities/store-profile';
import { apiClient } from '@/shared/api';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: {
    get: jest.fn(async (_url: string) => ({ data: { ok: true, url: _url } })),
    post: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    put: jest.fn(async (url: string) => ({ data: { ok: true, url } })),
    delete: jest.fn(async () => ({ data: undefined })),
  },
}));

describe('storeProfileApi', () => {
  it('get は /config を GET する', async () => {
    expect(await storeProfileApi.get()).toEqual({ ok: true, url: '/config' });
  });
  it('update は /config を店舗設定の版の If-Match と共に PUT する', async () => {
    expect(await storeProfileApi.update({ phone: '03' }, 6)).toEqual({ ok: true, url: '/config' });
    expect(apiClient.put).toHaveBeenCalledWith(
      '/config',
      { phone: '03' },
      { headers: { 'If-Match': '"6"' } }
    );
  });
  it('activate は /config/activation を本文無しで、店舗の版の If-Match と共に POST する', async () => {
    await expect(storeProfileApi.activate(4)).resolves.toBeUndefined();
    expect(apiClient.post).toHaveBeenCalledWith('/config/activation', undefined, {
      headers: { 'If-Match': '"4"' },
    });
  });
});
