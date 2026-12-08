import { taskExecutionApi } from '@/entities/task-execution';
import { apiClient } from '@/shared/api';

jest.mock('@/shared/api/client', () => ({
  __esModule: true,
  default: { post: jest.fn(async () => ({ data: {} })) },
}));

const ifMatch5 = { headers: { 'If-Match': '"5"' } };

beforeEach(() => jest.clearAllMocks());

it('retry は理由だけを本文で送り、版は If-Match で送る', async () => {
  await taskExecutionApi.retry(1, 5, '復旧を確認');
  expect(apiClient.post).toHaveBeenCalledWith(
    '/task-executions/1/retries',
    { reason: '復旧を確認' },
    ifMatch5
  );
});

it('interrupt は理由だけを本文で送り、版は If-Match で送る', async () => {
  await taskExecutionApi.interrupt(1, 5, '停止を確認');
  expect(apiClient.post).toHaveBeenCalledWith(
    '/task-executions/1/interruption',
    { reason: '停止を確認' },
    ifMatch5
  );
});
