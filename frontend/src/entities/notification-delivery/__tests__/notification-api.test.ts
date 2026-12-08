import { memberNotificationApi, notificationApi } from '@/entities/notification-delivery';
import { apiClient } from '@/shared/api';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: { post: jest.fn(async () => ({ data: {} })) },
}));

const ifMatch5 = { headers: { 'If-Match': '"5"' } };

describe.each([
  ['notificationApi', notificationApi, '/notification-deliveries'],
  ['memberNotificationApi', memberNotificationApi, '/member-notification-deliveries'],
])('%s', (_, api, base) => {
  beforeEach(() => jest.clearAllMocks());

  it('queue は理由だけを本文で送り、版は If-Match で送る', async () => {
    await api.queue('d1', 5, '確認済み');
    expect(apiClient.post).toHaveBeenCalledWith(
      `${base}/d1/queue`,
      { reason: '確認済み' },
      ifMatch5
    );
  });

  it('retry は理由だけを本文で送り、版は If-Match で送る', async () => {
    await api.retry('d1', 5, '再送');
    expect(apiClient.post).toHaveBeenCalledWith(`${base}/d1/retries`, { reason: '再送' }, ifMatch5);
  });

  it('resolve は判定と理由だけを本文で送り、版は If-Match で送る', async () => {
    await api.resolve('d1', 5, 'FAILED', '未配信を確認');
    expect(apiClient.post).toHaveBeenCalledWith(
      `${base}/d1/resolutions`,
      { outcome: 'FAILED', reason: '未配信を確認' },
      ifMatch5
    );
  });
});
