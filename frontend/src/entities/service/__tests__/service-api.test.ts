import { ownServiceApi, serviceApi } from '@/entities/service';
import { apiClient } from '@/shared/api';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: {
    get: jest.fn(async () => ({ data: {} })),
    post: jest.fn(async () => ({ data: { id: 's2' } })),
    put: jest.fn(async () => ({ data: {} })),
    delete: jest.fn(async () => ({ data: undefined })),
  },
}));

const ifMatch5 = { headers: { 'If-Match': '"5"' } };

describe('serviceApi', () => {
  beforeEach(() => jest.clearAllMocks());

  it('update は条件だけを本文で送り、版は If-Match で送る', async () => {
    await serviceApi.update(
      's1',
      { name: '基本', duration_minutes: 60, price: 12000, remuneration: 7000 },
      5
    );
    expect(apiClient.put).toHaveBeenCalledWith(
      '/services/s1',
      { name: '基本', duration_minutes: 60, price: 12000, remuneration: 7000 },
      ifMatch5
    );
  });

  it('remove はクエリ引数を持たず、版を If-Match で送る', async () => {
    await serviceApi.remove('s1', 5);
    expect(apiClient.delete).toHaveBeenCalledWith('/services/s1', ifMatch5);
  });

  it('create は版を持たない', async () => {
    await serviceApi.create({ kind: 'COURSE', name: '基本', price: 1, remuneration: 0 });
    expect(apiClient.post).toHaveBeenCalledWith('/services', {
      kind: 'COURSE',
      name: '基本',
      price: 1,
      remuneration: 0,
    });
  });
});

describe('ownServiceApi', () => {
  beforeEach(() => jest.clearAllMocks());

  it('decide は条件版を本文、意思版を If-Match で送り、店舗はクエリに残す', async () => {
    await ownServiceApi.decide('7', 's1', { terms_version: 2, decision: 'ACCEPTED' }, 0);
    expect(apiClient.put).toHaveBeenCalledWith(
      '/me/service-conditions/s1/consent',
      { terms_version: 2, decision: 'ACCEPTED' },
      { params: { store_id: '7' }, headers: { 'If-Match': '"0"' } }
    );
  });
});
