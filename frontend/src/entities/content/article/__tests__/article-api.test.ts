import { articleApi } from '@/entities/content/article';
import { apiClient } from '@/shared/api';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: {
    get: jest.fn(async () => ({ data: {} })),
    post: jest.fn(async () => ({ data: { id: 'a2' } })),
    put: jest.fn(async (url: string) => ({ data: { url } })),
    delete: jest.fn(async () => ({ data: undefined })),
  },
}));

const ifMatch5 = { headers: { 'If-Match': '"5"' } };
const input = { title: '表題', body: '本文', cover_image_url: null };

describe('articleApi', () => {
  beforeEach(() => jest.clearAllMocks());

  it('create は版を送らない', async () => {
    await articleApi.create(input);
    expect(apiClient.post).toHaveBeenCalledWith('/articles', input);
  });

  it('update は入力だけを本文で送り、版は If-Match で送る', async () => {
    await articleApi.update('a1', input, 5);
    expect(apiClient.put).toHaveBeenCalledWith('/articles/a1', input, ifMatch5);
  });

  it('updatePublication は公開設定だけを本文で送り、版は If-Match で送る', async () => {
    const publication = { published: true, publish_from: null, publish_until: null };
    await articleApi.updatePublication('a1', publication, 5);
    expect(apiClient.put).toHaveBeenCalledWith('/articles/a1/publication', publication, ifMatch5);
  });

  it('remove は版をクエリではなく If-Match で送る', async () => {
    await articleApi.remove('a1', 5);
    expect(apiClient.delete).toHaveBeenCalledWith('/articles/a1', ifMatch5);
  });
});
