import { mediumApi } from '@/entities/medium';
import { apiClient } from '@/shared/api';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: {
    get: jest.fn(async () => ({ data: { items: [] } })),
    post: jest.fn(async (url: string) => ({ data: { id: 'm2', url } })),
    put: jest.fn(async (url: string) => ({ data: { url } })),
    delete: jest.fn(async () => ({ data: undefined })),
  },
}));

const ifMatch5 = { headers: { 'If-Match': '"5"' } };

describe('mediumApi', () => {
  beforeEach(() => jest.clearAllMocks());

  it('rename は名前だけを本文で送り、版は If-Match で送る', async () => {
    await mediumApi.rename('m1', '求人サイト', 5);
    expect(apiClient.put).toHaveBeenCalledWith('/media/m1', { name: '求人サイト' }, ifMatch5);
  });

  it.each([
    ['stop', mediumApi.stop],
    ['resume', mediumApi.resume],
  ] as const)('%s は本文を持たず、版を If-Match で送る', async (action, send) => {
    await send('m1', 5);
    expect(apiClient.post).toHaveBeenCalledWith(`/media/m1/${action}`, undefined, ifMatch5);
  });

  it('delete はクエリ引数を持たず、版を If-Match で送る', async () => {
    await mediumApi.delete('m1', 5);
    expect(apiClient.delete).toHaveBeenCalledWith('/media/m1', ifMatch5);
  });

  it('create は版を持たない', async () => {
    expect(await mediumApi.create('紹介')).toBe('m2');
    expect(apiClient.post).toHaveBeenCalledWith('/media', { name: '紹介' });
  });
});
