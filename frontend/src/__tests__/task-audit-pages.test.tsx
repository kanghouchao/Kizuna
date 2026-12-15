import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import TaskExecutionsPage from '@/_pages/admin-task-executions';
import AuditEventsPage from '@/_pages/admin-audit-events';
import { taskExecutionApi, ExecutionSummary } from '@/entities/task-execution';
import { auditEventApi } from '@/entities/audit-event';
import { notify } from '@/shared/notify';
jest.mock('@/entities/task-execution', () => ({
  taskExecutionApi: {
    taskTypes: jest.fn(),
    uncoveredStores: jest.fn(),
    list: jest.fn(),
    get: jest.fn(),
    candidates: jest.fn(),
    retry: jest.fn(),
    interrupt: jest.fn(),
    create: jest.fn(),
  },
}));
jest.mock('@/entities/audit-event', () => ({ auditEventApi: { list: jest.fn(), get: jest.fn() } }));
jest.mock('@/shared/notify', () => ({ notify: { error: jest.fn(), success: jest.fn() } }));
const tasks = jest.mocked(taskExecutionApi);
const audit = jest.mocked(auditEventApi);
const row: ExecutionSummary = {
  id: 1,
  request_id: 1,
  attempt_number: 1,
  task_name: 'SERVICE_IDENTITY_CHECK',
  service_user_id: 10,
  service_name: '確認処理',
  period_start: '2026-10-07',
  period_end: '2026-10-07',
  origin: 'SCHEDULED',
  status: 'FAILED',
  started_at: '2026-10-07T01:00:00Z',
  finished_at: '2026-10-07T01:00:01Z',
  processed_count: null,
  failure_code: 'EXECUTION_FAILED',
  version: 3,
};
beforeEach(() => {
  jest.resetAllMocks();
  tasks.taskTypes.mockResolvedValue([
    { name: 'SERVICE_IDENTITY_CHECK', manual_allowed: true },
    { name: 'POINT_EXPIRY', manual_allowed: true },
  ]);
  tasks.candidates.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  tasks.uncoveredStores.mockResolvedValue([]);
});
test('どのサービスIDの店舗集合にも入っていない店舗を警告として示す', async () => {
  tasks.list.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  tasks.uncoveredStores.mockResolvedValue([
    { id: 3, name: '新宿店' },
    { id: 5, name: '池袋店' },
  ]);
  render(<TaskExecutionsPage />);
  const notice = await screen.findByRole('region', {
    name: 'どのサービスIDの店舗集合にも入っていない店舗があります',
  });
  expect(
    within(notice)
      .getAllByRole('listitem')
      .map(item => item.textContent)
  ).toEqual(['新宿店', '池袋店']);
});
test('全店舗がどれかのサービスIDの店舗集合に入っていれば警告を出さない', async () => {
  tasks.list.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  render(<TaskExecutionsPage />);
  expect(await screen.findByText('実行履歴がありません')).toBeVisible();
  await waitFor(() => expect(tasks.uncoveredStores).toHaveBeenCalled());
  expect(
    screen.queryByText('どのサービスIDの店舗集合にも入っていない店舗があります')
  ).not.toBeInTheDocument();
});
test('実行要求の応答を受け取れなくても同じ入力の再送には同じ実行キーを使う', async () => {
  tasks.list.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  tasks.candidates.mockResolvedValue({
    rows: [{ id: 10, display_name: '確認処理' }],
    page: 0,
    pageCount: 1,
    total: 1,
  });
  const result = {
    execution: { ...row, status: 'SUCCEEDED' as const, processed_count: 0 },
    logical_key: 'recorded',
    retry_of: null,
    initiated_by: 20,
    reason: '初回実行',
  };
  tasks.create.mockRejectedValueOnce(new Error('network')).mockResolvedValueOnce(result);
  tasks.get.mockResolvedValue(result);
  render(<TaskExecutionsPage />);
  fireEvent.click(await screen.findByRole('combobox', { name: '実行主体' }));
  const option = await screen.findByRole('option', { name: '確認処理' });
  fireEvent.pointerDown(option);
  fireEvent.click(option);
  fireEvent.change(screen.getByLabelText('対象日'), { target: { value: '2026-10-07' } });
  fireEvent.click(screen.getByRole('button', { name: '実行確認を記録' }));
  await waitFor(() => expect(notify.error).toHaveBeenCalledTimes(1));
  const first = tasks.create.mock.calls[0][0];
  expect(first.logical_key).toMatch(
    /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/
  );
  // busy は失敗の案内より後に戻る
  fireEvent.click(await screen.findByRole('button', { name: '実行確認を記録' }));
  const modal = await screen.findByRole('dialog');
  expect(await within(modal).findByText('成功', { exact: true })).toBeVisible();
  expect(tasks.create).toHaveBeenCalledTimes(2);
  expect(tasks.create.mock.calls[1][0]).toEqual(first);
});
test('履歴取得の失敗を空一覧と区別し再取得できる', async () => {
  tasks.list
    .mockRejectedValueOnce(new Error('network'))
    .mockResolvedValueOnce({ rows: [], page: 0, pageCount: 0, total: 0 });
  render(<TaskExecutionsPage />);
  const failure = await screen.findByRole('alert');
  expect(failure).toHaveTextContent('実行履歴を取得できませんでした');
  expect(screen.queryByText('実行履歴がありません')).not.toBeInTheDocument();
  fireEvent.click(within(failure).getByRole('button'));
  expect(await screen.findByText('実行履歴がありません')).toBeVisible();
});
test('再試行の競合では理由を保持し成功するまで履歴を変更しない', async () => {
  tasks.list.mockResolvedValue({ rows: [row], page: 0, pageCount: 1, total: 1 });
  tasks.get.mockResolvedValue({
    execution: row,
    logical_key: 'daily',
    retry_of: null,
    initiated_by: null,
    reason: '初回実行',
  });
  tasks.retry.mockRejectedValueOnce(new Error('conflict')).mockResolvedValueOnce({
    execution: { ...row, id: 2, attempt_number: 2, status: 'SUCCEEDED', processed_count: 0 },
    logical_key: 'daily',
    retry_of: 1,
    initiated_by: 20,
    reason: '修正したため',
  });
  render(<TaskExecutionsPage />);
  fireEvent.click(await screen.findByRole('button', { name: '詳細' }));
  const modal = screen.getByRole('dialog');
  const reason = await within(modal).findByLabelText('操作の理由');
  fireEvent.change(reason, { target: { value: '修正したため' } });
  fireEvent.click(within(modal).getByRole('button', { name: '再試行する' }));
  await waitFor(() => expect(notify.error).toHaveBeenCalled());
  expect(reason).toHaveValue('修正したため');
  expect(within(modal).getByText('失敗', { exact: true })).toBeVisible();
  tasks.get.mockResolvedValue({
    execution: { ...row, id: 2, attempt_number: 2, status: 'SUCCEEDED', processed_count: 0 },
    logical_key: 'daily',
    retry_of: 1,
    initiated_by: 20,
    reason: '修正したため',
  });
  fireEvent.click(await within(modal).findByRole('button', { name: '再試行する' }));
  expect(await within(modal).findByText('成功', { exact: true })).toBeVisible();
  expect(within(modal).queryByRole('button', { name: '再試行する' })).not.toBeInTheDocument();
  expect(tasks.retry).toHaveBeenLastCalledWith(1, 3, '修正したため');
  const beforeRefresh = tasks.get.mock.calls.length;
  fireEvent.click(within(modal).getByRole('button', { name: '最新の状態を取得' }));
  await waitFor(() => expect(tasks.get).toHaveBeenCalledTimes(beforeRefresh + 1));
  expect(tasks.get).toHaveBeenLastCalledWith(2);
});
test('再試行の 412 は詳細を取り直し、入力した理由のまま取り直した版で送り直せること', async () => {
  tasks.list.mockResolvedValue({ rows: [row], page: 0, pageCount: 1, total: 1 });
  const detail = (version: number) => ({
    execution: { ...row, version },
    logical_key: 'daily',
    retry_of: null,
    initiated_by: null,
    reason: '初回実行',
  });
  // 412 の後の取り直しは保留し、取り直しの間も理由の入力が外れないことを確かめる
  let release!: (value: ReturnType<typeof detail>) => void;
  tasks.get
    .mockResolvedValueOnce(detail(3))
    .mockImplementationOnce(() => new Promise(resolve => (release = resolve)))
    .mockResolvedValue(detail(4));
  const retried = {
    execution: { ...row, id: 2, attempt_number: 2, status: 'SUCCEEDED' as const, version: 1 },
    logical_key: 'daily',
    retry_of: 1,
    initiated_by: 20,
    reason: '修正したため',
  };
  tasks.retry
    .mockRejectedValueOnce({
      response: { status: 412, data: { error: '実行履歴が他の操作で更新されています' } },
    })
    .mockResolvedValueOnce(retried);
  render(<TaskExecutionsPage />);
  fireEvent.click(await screen.findByRole('button', { name: '詳細' }));
  const modal = screen.getByRole('dialog');
  const reason = await within(modal).findByLabelText('操作の理由');
  fireEvent.change(reason, { target: { value: '修正したため' } });
  fireEvent.click(within(modal).getByRole('button', { name: '再試行する' }));
  await waitFor(() => expect(tasks.get).toHaveBeenCalledTimes(2));
  expect(tasks.retry).toHaveBeenLastCalledWith(1, 3, '修正したため');
  expect(reason).toBeInTheDocument();
  expect(reason).toHaveValue('修正したため');
  expect(within(modal).queryByText('読み込み中...')).not.toBeInTheDocument();
  await act(async () => release(detail(4)));
  expect(notify.error).toHaveBeenCalled();
  const submit = await within(modal).findByRole('button', { name: '再試行する' });
  await waitFor(() => expect(submit).toBeEnabled());
  expect(within(modal).getByLabelText('操作の理由')).toHaveValue('修正したため');

  tasks.get.mockResolvedValue(retried);
  fireEvent.click(submit);
  await waitFor(() => expect(tasks.retry).toHaveBeenCalledTimes(2));
  expect(tasks.retry).toHaveBeenLastCalledWith(1, 4, '修正したため');
  expect(await within(modal).findByText('成功', { exact: true })).toBeVisible();
});
test('再試行の 409 はサーバの文言を出し、理由を残したまま詳細を取り直すこと', async () => {
  const message = '最新の失敗または中断した実行だけを再試行できます';
  tasks.list.mockResolvedValue({ rows: [row], page: 0, pageCount: 1, total: 1 });
  tasks.get.mockResolvedValue({
    execution: row,
    logical_key: 'daily',
    retry_of: null,
    initiated_by: null,
    reason: '初回実行',
  });
  tasks.retry.mockRejectedValueOnce({ response: { status: 409, data: { error: message } } });
  render(<TaskExecutionsPage />);
  fireEvent.click(await screen.findByRole('button', { name: '詳細' }));
  const modal = screen.getByRole('dialog');
  fireEvent.change(await within(modal).findByLabelText('操作の理由'), {
    target: { value: '修正したため' },
  });
  fireEvent.click(within(modal).getByRole('button', { name: '再試行する' }));
  await waitFor(() => expect(notify.error).toHaveBeenCalledWith(message));
  await waitFor(() => expect(tasks.get).toHaveBeenCalledTimes(2));
  expect(within(modal).getByLabelText('操作の理由')).toHaveValue('修正したため');
  await waitFor(() =>
    expect(within(modal).getByRole('button', { name: '再試行する' })).toBeEnabled()
  );
});
test('監査詳細の取得失敗は一覧の値で埋めず領域内で再取得する', async () => {
  const event = {
    id: 1,
    occurred_at: '2026-10-07T01:00:00Z',
    actor_id: 3,
    actor_type: 'STAFF',
    actor_name: '担当',
    store_id: null,
    action: 'ROLE_CHANGED',
    result: 'SUCCEEDED',
    target_type: 'ROLE',
    target_id: '5',
    source_type: null,
    source_id: null,
  };
  audit.list.mockResolvedValue({ rows: [event], page: 0, pageCount: 1, total: 1 });
  audit.get.mockRejectedValueOnce(new Error('network')).mockResolvedValueOnce({
    event,
    before_values: { role_ids: '1' },
    after_values: { role_ids: '2' },
  });
  render(<AuditEventsPage />);
  fireEvent.click(await screen.findByRole('button', { name: '詳細' }));
  const modal = screen.getByRole('dialog');
  const error = await within(modal).findByRole('alert');
  expect(within(modal).queryByText('変更前')).not.toBeInTheDocument();
  fireEvent.click(within(error).getByRole('button'));
  expect(await within(modal).findByRole('cell', { name: '2' })).toBeVisible();
});

test('処理を変更すると旧主体を消し、新しい処理の候補だけを使う', async () => {
  tasks.list.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  tasks.candidates.mockImplementation(async (_page, taskName) => ({
    rows: [
      {
        id: taskName === 'POINT_EXPIRY' ? 20 : 10,
        display_name: taskName === 'POINT_EXPIRY' ? '失効サービス' : '確認サービス',
      },
    ],
    page: 0,
    pageCount: 1,
    total: 1,
  }));
  render(<TaskExecutionsPage />);
  fireEvent.click(await screen.findByRole('combobox', { name: '実行主体' }));
  const original = await screen.findByRole('option', { name: '確認サービス' });
  fireEvent.pointerDown(original);
  fireEvent.click(original);
  fireEvent.click(screen.getByRole('combobox', { name: '処理' }));
  const expiry = await screen.findByRole('option', { name: '期限切れポイントの記帳' });
  fireEvent.pointerDown(expiry);
  fireEvent.click(expiry);
  await waitFor(() => expect(tasks.candidates).toHaveBeenLastCalledWith(0, 'POINT_EXPIRY'));
  expect(await screen.findByRole('combobox', { name: '実行主体' })).not.toHaveTextContent(
    '確認サービス'
  );
  fireEvent.change(screen.getByLabelText('対象日'), { target: { value: '2026-10-07' } });
  fireEvent.click(screen.getByRole('button', { name: '期限切れポイントを記帳' }));
  expect(await screen.findByText('実行主体を選択してください')).toBeVisible();
  expect(tasks.create).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('combobox', { name: '実行主体' }));
  const service = await screen.findByRole('option', { name: '失効サービス' });
  fireEvent.pointerDown(service);
  fireEvent.click(service);
  tasks.create.mockRejectedValueOnce(new Error('network'));
  fireEvent.click(screen.getByRole('button', { name: '期限切れポイントを記帳' }));
  await waitFor(() =>
    expect(tasks.create).toHaveBeenCalledWith(
      expect.objectContaining({ task_name: 'POINT_EXPIRY', service_user_id: 20 })
    )
  );
});

test('処理を切り替えるとその処理の候補を取得し、店舗を指定せずに実行を送る', async () => {
  tasks.taskTypes.mockResolvedValue([
    { name: 'SERVICE_IDENTITY_CHECK', manual_allowed: true },
    { name: 'NOTIFICATION_DELIVER', manual_allowed: true },
  ]);
  tasks.list.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  tasks.candidates.mockImplementation(async (_page, name) => ({
    rows: name === 'NOTIFICATION_DELIVER' ? [{ id: 10, display_name: '通知主体' }] : [],
    page: 0,
    pageCount: 1,
    total: name === 'NOTIFICATION_DELIVER' ? 1 : 0,
  }));
  render(<TaskExecutionsPage />);
  const selector = await screen.findByRole('combobox', { name: '処理' });
  await waitFor(() => expect(selector).not.toBeDisabled());
  fireEvent.click(selector);
  const type = await screen.findByRole('option', { name: '業務通知の送信' });
  fireEvent.pointerDown(type);
  fireEvent.click(type);
  await waitFor(() => expect(tasks.candidates).toHaveBeenLastCalledWith(0, 'NOTIFICATION_DELIVER'));
  expect(screen.queryByRole('combobox', { name: '対象店舗' })).not.toBeInTheDocument();
  fireEvent.click(await screen.findByRole('combobox', { name: '実行主体' }));
  const service = await screen.findByRole('option', { name: '通知主体' });
  fireEvent.pointerDown(service);
  fireEvent.click(service);
  fireEvent.change(screen.getByLabelText('対象日'), { target: { value: '2026-10-07' } });
  tasks.create.mockRejectedValue(new Error('network'));
  fireEvent.click(screen.getByRole('button', { name: '通知を送信器へ引き渡す' }));
  await waitFor(() => expect(tasks.create).toHaveBeenCalled());
  expect(tasks.create.mock.calls[0][0]).toEqual({
    task_name: 'NOTIFICATION_DELIVER',
    logical_key: expect.any(String),
    service_user_id: 10,
    period_start: '2026-10-07',
    period_end: '2026-10-07',
  });
});

test('ポイント期限前案内は説明と専用の実行ボタンを出し、その処理名で実行を送る', async () => {
  tasks.taskTypes.mockResolvedValue([
    { name: 'SERVICE_IDENTITY_CHECK', manual_allowed: true },
    { name: 'POINT_EXPIRY_NOTICE', manual_allowed: true },
  ]);
  tasks.list.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  tasks.candidates.mockImplementation(async (_page, name) => ({
    rows: name === 'POINT_EXPIRY_NOTICE' ? [{ id: 30, display_name: '案内主体' }] : [],
    page: 0,
    pageCount: 1,
    total: name === 'POINT_EXPIRY_NOTICE' ? 1 : 0,
  }));
  render(<TaskExecutionsPage />);
  const selector = await screen.findByRole('combobox', { name: '処理' });
  await waitFor(() => expect(selector).not.toBeDisabled());
  fireEvent.click(selector);
  const type = await screen.findByRole('option', { name: 'ポイント期限前案内の起票' });
  fireEvent.pointerDown(type);
  fireEvent.click(type);
  await waitFor(() => expect(tasks.candidates).toHaveBeenLastCalledWith(0, 'POINT_EXPIRY_NOTICE'));
  expect(screen.getByText(/業務連絡を許可した会員にだけ届きます/)).toBeVisible();
  fireEvent.click(await screen.findByRole('combobox', { name: '実行主体' }));
  const service = await screen.findByRole('option', { name: '案内主体' });
  fireEvent.pointerDown(service);
  fireEvent.click(service);
  fireEvent.change(screen.getByLabelText('対象日'), { target: { value: '2026-10-07' } });
  tasks.create.mockRejectedValue(new Error('network'));
  fireEvent.click(screen.getByRole('button', { name: '期限前案内を起票' }));
  await waitFor(() => expect(tasks.create).toHaveBeenCalled());
  expect(tasks.create.mock.calls[0][0]).toEqual(
    expect.objectContaining({ task_name: 'POINT_EXPIRY_NOTICE', service_user_id: 30 })
  );
});

test('登録処理の手動権限がなければ実行操作を送らない', async () => {
  tasks.taskTypes.mockResolvedValue([{ name: 'SERVICE_IDENTITY_CHECK', manual_allowed: false }]);
  tasks.list.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  tasks.candidates.mockResolvedValue({
    rows: [{ id: 10, display_name: '確認主体' }],
    page: 0,
    pageCount: 1,
    total: 1,
  });
  render(<TaskExecutionsPage />);
  expect(await screen.findByText('この処理の手動実行権限がありません。')).toBeVisible();
  expect(await screen.findByRole('button', { name: '実行確認を記録' })).toBeDisabled();
  expect(tasks.create).not.toHaveBeenCalled();
});

test('監査履歴はページ番号で送り、検索条件を保ったまま次のページを取り直す', async () => {
  const event = (id: number, action: string) => ({
    id,
    occurred_at: '2026-10-07T01:00:00Z',
    actor_id: 1,
    actor_type: 'STAFF',
    actor_name: '担当',
    store_id: null,
    action,
    result: 'SUCCEEDED',
    target_type: 'ROLE',
    target_id: '5',
    source_type: null,
    source_id: null,
  });
  audit.list
    .mockResolvedValueOnce({ rows: [event(1, 'FIRST_PAGE')], page: 0, pageCount: 2, total: 51 })
    .mockResolvedValueOnce({ rows: [event(2, 'SECOND_PAGE')], page: 1, pageCount: 2, total: 51 });
  render(<AuditEventsPage />);
  expect(await screen.findByText('FIRST_PAGE')).toBeInTheDocument();
  fireEvent.click(screen.getAllByRole('button', { name: '次へ' })[0]);
  expect(await screen.findByText('SECOND_PAGE')).toBeInTheDocument();
  expect(audit.list).toHaveBeenLastCalledWith(1, '');
});

test('実行履歴はページ番号で送り、次のページを取り直す', async () => {
  tasks.list
    .mockResolvedValueOnce({
      rows: [{ ...row, service_name: '一頁目の処理' }],
      page: 0,
      pageCount: 2,
      total: 51,
    })
    .mockResolvedValueOnce({
      rows: [{ ...row, id: 2, service_name: '二頁目の処理' }],
      page: 1,
      pageCount: 2,
      total: 51,
    });
  render(<TaskExecutionsPage />);
  expect(await screen.findByText('一頁目の処理')).toBeInTheDocument();
  fireEvent.click(screen.getAllByRole('button', { name: '次へ' })[0]);
  expect(await screen.findByText('二頁目の処理')).toBeInTheDocument();
  expect(tasks.list).toHaveBeenLastCalledWith(1);
});
test('再試行の応答の前に詳細を閉じても、履歴を取り直すこと', async () => {
  tasks.list.mockResolvedValue({ rows: [row], page: 0, pageCount: 1, total: 1 });
  tasks.get.mockResolvedValue({
    execution: row,
    logical_key: 'daily',
    retry_of: null,
    initiated_by: null,
    reason: '初回実行',
  });
  let respond!: (value: Awaited<ReturnType<typeof taskExecutionApi.retry>>) => void;
  tasks.retry.mockReturnValueOnce(new Promise(resolve => (respond = resolve)));
  render(<TaskExecutionsPage />);
  fireEvent.click(await screen.findByRole('button', { name: '詳細' }));
  const modal = screen.getByRole('dialog');
  fireEvent.change(await within(modal).findByLabelText('操作の理由'), {
    target: { value: '修正したため' },
  });
  fireEvent.click(within(modal).getByRole('button', { name: '再試行する' }));
  await waitFor(() => expect(tasks.retry).toHaveBeenCalled());
  fireEvent.click(within(modal).getByRole('button', { name: 'Close' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  const listed = tasks.list.mock.calls.length;

  await act(async () =>
    respond({
      execution: { ...row, id: 2, attempt_number: 2, status: 'SUCCEEDED', processed_count: 0 },
      logical_key: 'daily',
      retry_of: 1,
      initiated_by: 20,
      reason: '修正したため',
    })
  );

  await waitFor(() => expect(tasks.list).toHaveBeenCalledTimes(listed + 1));
  expect(notify.success).toHaveBeenCalledWith('再試行の結果を記録しました');
});
test('最新の状態の取得中は中断を送れず、取得前の状態で中断の結果を戻さないこと', async () => {
  const running = { ...row, status: 'RUNNING' as const };
  const interrupted = { ...running, status: 'INTERRUPTED' as const, version: 4 };
  const detail = (execution: ExecutionSummary) => ({
    execution,
    logical_key: 'daily',
    retry_of: null,
    initiated_by: null,
    reason: '初回実行',
  });
  tasks.list.mockResolvedValue({ rows: [running], page: 0, pageCount: 1, total: 1 });
  let release!: (value: ReturnType<typeof detail>) => void;
  tasks.get
    .mockResolvedValueOnce(detail(running))
    .mockImplementationOnce(() => new Promise(resolve => (release = resolve)))
    .mockResolvedValue(detail(interrupted));
  tasks.interrupt.mockResolvedValue(detail(interrupted));
  render(<TaskExecutionsPage />);
  fireEvent.click(await screen.findByRole('button', { name: '詳細' }));
  const modal = screen.getByRole('dialog');
  fireEvent.change(await within(modal).findByLabelText('操作の理由'), {
    target: { value: '停止を確認' },
  });
  fireEvent.click(within(modal).getByRole('button', { name: '最新の状態を取得' }));
  await waitFor(() => expect(tasks.get).toHaveBeenCalledTimes(2));
  const submit = within(modal).getByRole('button', { name: '中断を確認して記録' });
  expect(submit).toBeDisabled();
  expect(within(modal).getByLabelText('操作の理由')).toHaveValue('停止を確認');
  fireEvent.click(submit);
  await act(async () => release(detail(running)));
  expect(tasks.interrupt).not.toHaveBeenCalled();

  await waitFor(() => expect(submit).toBeEnabled());
  fireEvent.click(submit);
  expect(await within(modal).findByText('中断確認済み', { exact: true })).toBeVisible();
  expect(tasks.interrupt).toHaveBeenCalledWith(1, 3, '停止を確認');
  expect(within(modal).queryByText('実行中', { exact: true })).not.toBeInTheDocument();
});
