import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { mediumApi } from '@/entities/medium';
import { useMe } from '@/entities/user';
import { storeSessionToken } from '@/shared/api';
import { notify } from '@/shared/notify';
import { LOAD_LATEST_LABEL } from '@/shared/ui';
import { advertisingApi, previousMonth, type Cost } from '../api/advertising';
import AdvertisingCostsPage from './AdvertisingCostsPage';

jest.mock('@/widgets/admin-shell', () => ({
  DeniedPage: () => <p role="alert">権限の無い画面</p>,
}));
jest.mock('@/entities/user', () => ({
  ...jest.requireActual('@/entities/user'),
  useCurrentStoreId: () => '1',
}));
jest.mock('@/entities/user/model/MeContext', () => ({
  ...jest.requireActual('@/entities/user/model/MeContext'),
  useMe: jest.fn(),
}));
jest.mock('@/entities/medium', () => ({ mediumApi: { options: jest.fn() } }));
jest.mock('../api/advertising', () => ({
  ...jest.requireActual('../api/advertising'),
  advertisingApi: { list: jest.fn(), month: jest.fn(), mutate: jest.fn(), get: jest.fn() },
}));
jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));
const api = jest.mocked(advertisingApi);
const REPLAY = '同じ要求で結果を確認';
const cost: Cost = {
  id: 'cost-1',
  store_id: 1,
  month: '2026-11',
  category: 'SALES',
  medium: { id: 'medium-a', name: '求人媒体A' },
  agency_name: null,
  plan_name: null,
  inquiry_count: 3,
  amount: 100,
  version: 2,
  updated_at: '2026-11-01T00:00:00Z',
};
const httpError = (code: number) =>
  Object.assign(new Error('rejected'), { response: { status: code } });
// 未確認の操作は本人ごとにタブへ残るので、テストごとに別の本人で始める
let userId = 100;
beforeEach(() => {
  jest.resetAllMocks();
  storeSessionToken({ token: 't', expires_at: 1, user_id: ++userId, refresh_expires_at: 2 });
  jest.mocked(useMe).mockReturnValue({
    me: {
      email: 'staff@example.com',
      user_type: 'STAFF',
      permissions: ['ADVERTISING_COST_VIEW', 'ADVERTISING_COST_MANAGE'],
      line_linked: false,
      email_verified: false,
      version: 0,
    },
    isLoading: false,
    failure: null,
    reload: jest.fn(),
    setMe: jest.fn(),
  });
  jest.mocked(mediumApi.options).mockResolvedValue([{ id: 'medium-a', name: '求人媒体A' }]);
  api.list.mockResolvedValue({
    content: [cost],
    page: {
      number: 0,
      size: 20,
      total_pages: 1,
      total_elements: 1,
    },
  });
  api.month.mockResolvedValue({
    store_id: 1,
    month: '2026-11',
    version: 1,
    entry_count: 1,
    sales_amount: 100,
    recruitment_amount: 0,
    recorded_total_amount: 100,
    generated_at: '2026-11-01T00:00:00Z',
  });
});
async function submitEdit() {
  render(<AdvertisingCostsPage />);
  fireEvent.click(await screen.findByRole('button', { name: '編集' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText('理由'), { target: { value: '月額改定' } });
  const save = within(dialog).getByRole('button', { name: '保存する' });
  await waitFor(() => expect(save).toBeEnabled());
  fireEvent.click(save);
  await waitFor(() => expect(api.mutate).toHaveBeenCalledTimes(1));
  return dialog;
}
const replayButtons = () => screen.queryAllByRole('button', { name: REPLAY, hidden: true });
// 再確認は、失敗の反映が終わるまで押せない
async function pressReplay(dialog: HTMLElement) {
  const replay = await within(dialog).findByRole('button', { name: REPLAY });
  await waitFor(() => expect(replay).toBeEnabled());
  fireEvent.click(replay);
}

test('結果不明になったら、開いたままのダイアログの中で同じ要求を再確認できること', async () => {
  api.mutate.mockRejectedValueOnce(new Error('network')).mockResolvedValueOnce(undefined as never);
  const dialog = await submitEdit();
  await within(dialog).findByRole('button', { name: REPLAY });
  const notice = within(dialog).getByRole('status');
  expect(notice).toHaveTextContent('操作結果をまだ確認できません');
  expect(jest.mocked(Element.prototype.scrollIntoView).mock.instances).toContain(notice);
  expect(replayButtons()).toHaveLength(1);
  await pressReplay(dialog);
  await waitFor(() => expect(notify.success).toHaveBeenCalledWith('操作結果を確認しました。'));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  const [[, sent, key], [, resent, resentKey]] = api.mutate.mock.calls;
  expect([resent, resentKey]).toEqual([sent, key]);
  expect(replayButtons()).toHaveLength(0);
});

test('結果不明のままダイアログを閉じたら、ページで同じ要求を再確認できること', async () => {
  api.mutate.mockRejectedValueOnce(new Error('network'));
  const dialog = await submitEdit();
  await within(dialog).findByRole('button', { name: REPLAY });
  fireEvent.click(within(dialog).getByRole('button', { name: '閉じる' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  await waitFor(() => expect(screen.getByRole('button', { name: REPLAY })).toBeEnabled());
  expect(screen.getByRole('button', { name: '編集' })).toBeDisabled();
});

test('業務拒否ではダイアログと入力を残し、再確認を出さないこと', async () => {
  api.mutate.mockRejectedValueOnce(httpError(422));
  const dialog = await submitEdit();
  await waitFor(() => expect(notify.error).toHaveBeenCalled());
  await waitFor(() => expect(within(dialog).getByLabelText('理由')).toBeEnabled());
  expect(dialog).toBeInTheDocument();
  expect(within(dialog).getByLabelText('理由')).toHaveValue('月額改定');
  expect(replayButtons()).toHaveLength(0);
});

test('再確認が業務拒否されたら、入力を残したまま編集に戻れること', async () => {
  api.mutate.mockRejectedValueOnce(new Error('network')).mockRejectedValueOnce(httpError(422));
  const dialog = await submitEdit();
  await pressReplay(dialog);
  await waitFor(() => expect(within(dialog).getByLabelText('理由')).toBeEnabled());
  expect(dialog).toBeInTheDocument();
  expect(within(dialog).getByLabelText('理由')).toHaveValue('月額改定');
  expect(replayButtons()).toHaveLength(0);
});

test.each([
  ['最初の送信', [httpError(404)]],
  ['再確認', [new Error('network'), httpError(404)]],
])('%sで対象が無ければ、ダイアログを見つからない案内に置き換えること', async (_, failures) => {
  failures.forEach(failure => api.mutate.mockRejectedValueOnce(failure));
  const dialog = await submitEdit();
  if (failures.length > 1) await pressReplay(dialog);
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('広告費が見つかりません');
  expect(replayButtons()).toHaveLength(0);
});

const STALE = '広告費が他の操作で更新されています。最新の状態を取得してやり直してください';
const stale = () =>
  Object.assign(new Error('rejected'), { response: { status: 412, data: { error: STALE } } });
const conflictNotice = () =>
  screen.queryByText(/他の操作で更新されたため、操作を止めています/, { ignore: 'script' });
const loadLatest = () => screen.getByRole('button', { name: LOAD_LATEST_LABEL });
// 他の担当者が金額を改め、版が進んだ行
const current: Cost = { ...cost, amount: 500, version: 3 };

test('変更が 412 になったら入力を残して送信を止め、一覧は取り直し、案内から最新の行を読み込んでから送り直せること', async () => {
  api.mutate.mockRejectedValueOnce(stale()).mockResolvedValueOnce(undefined as never);
  api.get.mockResolvedValueOnce(current);
  const dialog = await submitEdit();
  await waitFor(() => expect(conflictNotice()).toBeInTheDocument());
  await waitFor(() => expect(notify.error).toHaveBeenCalledWith(STALE));
  await waitFor(() => expect(api.list.mock.calls.length).toBeGreaterThan(1));
  expect(replayButtons()).toHaveLength(0);
  const save = within(dialog).getByRole('button', { name: '保存する' });
  await waitFor(() => expect(loadLatest()).toBeEnabled());
  expect(save).toBeDisabled();
  expect(within(dialog).getByLabelText('理由')).toHaveValue('月額改定');
  expect(within(dialog).getByLabelText('金額（円）')).toHaveValue(100);
  fireEvent.click(save);
  expect(api.mutate).toHaveBeenCalledTimes(1);

  fireEvent.click(loadLatest());
  await waitFor(() => expect(conflictNotice()).not.toBeInTheDocument());
  expect(api.get).toHaveBeenCalledWith('cost-1');
  // 読み込んだ後は他の担当者の変更が見え、入力はその行から始め直す
  expect(within(dialog).getByLabelText('金額（円）')).toHaveValue(500);
  expect(within(dialog).getByLabelText('理由')).toHaveValue('');
  fireEvent.change(within(dialog).getByLabelText('理由'), { target: { value: '再確認' } });
  const again = within(dialog).getByRole('button', { name: '保存する' });
  await waitFor(() => expect(again).toBeEnabled());
  fireEvent.click(again);
  await waitFor(() => expect(api.mutate).toHaveBeenCalledTimes(2));
  expect(api.mutate.mock.calls[1][1]).toMatchObject({
    kind: 'replace',
    id: 'cost-1',
    version: 3,
    reason: '再確認',
    values: expect.objectContaining({ amount: 500 }),
  });
});

test('削除が 412 になったら送信を止め、案内から最新の行を読み込んでから送り直せること', async () => {
  api.mutate.mockRejectedValueOnce(stale()).mockResolvedValueOnce(undefined as never);
  api.get.mockResolvedValueOnce({ ...current, medium: { id: 'medium-a', name: '改名後の媒体' } });
  render(<AdvertisingCostsPage />);
  fireEvent.click(await screen.findByRole('button', { name: '削除' }));
  const dialog = await screen.findByRole('dialog');
  async function confirmDeletion(reason: string) {
    fireEvent.change(within(dialog).getByLabelText('理由'), { target: { value: reason } });
    const review = within(dialog).getByRole('button', { name: '削除内容を確認' });
    await waitFor(() => expect(review).toBeEnabled());
    fireEvent.click(review);
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
  }
  await confirmDeletion('重複登録');
  await waitFor(() => expect(conflictNotice()).toBeInTheDocument());
  const review = within(dialog).getByRole('button', { name: '削除内容を確認' });
  await waitFor(() => expect(loadLatest()).toBeEnabled());
  expect(review).toBeDisabled();
  expect(within(dialog).getByLabelText('理由')).toHaveValue('重複登録');
  fireEvent.click(review);
  expect(screen.queryByRole('button', { name: '削除する' })).not.toBeInTheDocument();
  expect(api.mutate).toHaveBeenCalledTimes(1);

  fireEvent.click(loadLatest());
  await waitFor(() => expect(conflictNotice()).not.toBeInTheDocument());
  expect(within(dialog).getByText(/改名後の媒体/)).toBeInTheDocument();
  await confirmDeletion('重複登録');
  await waitFor(() => expect(api.mutate).toHaveBeenCalledTimes(2));
  expect(api.mutate.mock.calls[1][1]).toEqual({
    kind: 'delete',
    id: 'cost-1',
    version: 3,
    reason: '重複登録',
  });
});

const LOAD_FAILURE = '最新の広告費を読み込めませんでした。';
test('最新の行の読み込みに失敗したら、入力と案内を残したままダイアログの中で失敗を示し、再試行で読み込めること', async () => {
  api.mutate.mockRejectedValueOnce(stale());
  api.get.mockRejectedValueOnce(httpError(500)).mockResolvedValueOnce(current);
  const dialog = await submitEdit();
  await waitFor(() => expect(loadLatest()).toBeEnabled());
  fireEvent.click(loadLatest());
  expect(await within(dialog).findByText(LOAD_FAILURE)).toBeVisible();
  expect(conflictNotice()).toBeInTheDocument();
  expect(within(dialog).getByLabelText('理由')).toHaveValue('月額改定');
  expect(within(dialog).getByLabelText('金額（円）')).toHaveValue(100);
  expect(within(dialog).getByRole('button', { name: '保存する' })).toBeDisabled();

  fireEvent.click(within(dialog).getByRole('button', { name: '再試行' }));
  await waitFor(() => expect(conflictNotice()).not.toBeInTheDocument());
  expect(api.get).toHaveBeenCalledTimes(2);
  expect(within(dialog).queryByText(LOAD_FAILURE)).not.toBeInTheDocument();
  expect(within(dialog).getByLabelText('金額（円）')).toHaveValue(500);
});

test('最新の行が削除されていたら、見つからない案内に替えて一覧と月合計を読み直すこと', async () => {
  api.mutate.mockRejectedValueOnce(stale());
  api.get.mockRejectedValueOnce(httpError(404));
  const dialog = await submitEdit();
  await waitFor(() => expect(loadLatest()).toBeEnabled());
  // 412 の後の読み直しが済んでから数え、案内の押下による読み直しだけを見る
  await waitFor(() => expect(api.list.mock.calls.length).toBeGreaterThan(1));
  const listed = api.list.mock.calls.length;
  const totals = api.month.mock.calls.length;
  fireEvent.click(loadLatest());
  expect(await within(dialog).findByText(/広告費が見つかりません/)).toBeInTheDocument();
  expect(conflictNotice()).not.toBeInTheDocument();
  await waitFor(() => expect(api.list).toHaveBeenCalledTimes(listed + 1));
  await waitFor(() => expect(api.month).toHaveBeenCalledTimes(totals + 1));
});

test('最新の行の応答が届く前にダイアログを閉じたら、開き直した編集の入力をその応答で置き換えないこと', async () => {
  api.mutate.mockRejectedValueOnce(stale());
  let respond!: (value: Cost) => void;
  api.get.mockReturnValueOnce(new Promise(resolve => (respond = resolve)));
  const dialog = await submitEdit();
  await waitFor(() => expect(loadLatest()).toBeEnabled());
  fireEvent.click(loadLatest());
  await waitFor(() => expect(api.get).toHaveBeenCalledTimes(1));
  fireEvent.click(within(dialog).getByRole('button', { name: '閉じる' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  fireEvent.click(await screen.findByRole('button', { name: '編集' }));
  const reopened = await screen.findByRole('dialog');
  fireEvent.change(within(reopened).getByLabelText('理由'), { target: { value: '再入力' } });
  await act(async () => respond(current));
  expect(within(reopened).getByLabelText('金額（円）')).toHaveValue(100);
  expect(within(reopened).getByLabelText('理由')).toHaveValue('再入力');
});

test('412 の案内はダイアログを閉じると消え、開き直した編集は送れること', async () => {
  api.mutate.mockRejectedValueOnce(stale());
  const dialog = await submitEdit();
  await waitFor(() => expect(loadLatest()).toBeEnabled());
  fireEvent.click(within(dialog).getByRole('button', { name: '閉じる' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  fireEvent.click(await screen.findByRole('button', { name: '編集' }));
  const reopened = await screen.findByRole('dialog');
  expect(conflictNotice()).not.toBeInTheDocument();
  fireEvent.change(within(reopened).getByLabelText('理由'), { target: { value: '再入力' } });
  await waitFor(() =>
    expect(within(reopened).getByRole('button', { name: '保存する' })).toBeEnabled()
  );
});

test('変更の業務拒否（409）は版の競合として扱わず、案内を出さないこと', async () => {
  api.mutate.mockRejectedValueOnce(httpError(409));
  const dialog = await submitEdit();
  await waitFor(() => expect(notify.error).toHaveBeenCalled());
  await waitFor(() =>
    expect(within(dialog).getByRole('button', { name: '保存する' })).toBeEnabled()
  );
  expect(conflictNotice()).not.toBeInTheDocument();
  expect(within(dialog).getByLabelText('理由')).toHaveValue('月額改定');
});

test.each([
  ['対象月の更新で 412', 412],
  ['前月の更新で 409', 409],
])(
  '前月コピーが%sになったら、コピー内容を取り直し、理由を残したまま最新の版で送り直せること',
  async (_, code) => {
    // 表示中の月の前月をコピー元とする。月の版は他の操作で進む。
    const versions = { source: 2, target: 0 };
    let source = '';
    api.month.mockImplementation(async m => {
      const isSource = m === source;
      return {
        store_id: 1,
        month: m,
        version: isSource ? versions.source : versions.target,
        entry_count: isSource ? 1 : 0,
        sales_amount: 0,
        recruitment_amount: 0,
        recorded_total_amount: 100,
        generated_at: '2026-11-01T00:00:00Z',
      };
    });
    api.mutate
      .mockImplementationOnce(async () => {
        versions.source = 3;
        versions.target = 1;
        throw Object.assign(new Error('rejected'), { response: { status: code, data: {} } });
      })
      .mockResolvedValueOnce(undefined as never);
    render(<AdvertisingCostsPage />);
    const d = new Date();
    const month = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
    source = previousMonth(month)!;
    fireEvent.click(await screen.findByRole('button', { name: '前月からコピー' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(await within(dialog).findByLabelText('コピー理由'), {
      target: { value: '翌月予定' },
    });
    const copy = () => within(dialog).getByRole('button', { name: '金額を確認してコピー' });
    await waitFor(() => expect(copy()).toBeEnabled());
    fireEvent.click(copy());
    await waitFor(() => expect(api.mutate).toHaveBeenCalledTimes(1));
    expect(api.mutate.mock.calls[0][1]).toEqual({
      kind: 'copy',
      source_version: 2,
      target_version: 0,
      reason: '翌月予定',
    });
    await waitFor(() =>
      expect(api.month.mock.calls.filter(([m]) => m === source).length).toBeGreaterThan(2)
    );
    await waitFor(() => expect(copy()).toBeEnabled());
    expect(within(dialog).getByLabelText('コピー理由')).toHaveValue('翌月予定');
    fireEvent.click(copy());
    await waitFor(() => expect(api.mutate).toHaveBeenCalledTimes(2));
    expect(api.mutate.mock.calls[1][1]).toEqual({
      kind: 'copy',
      source_version: 3,
      target_version: 1,
      reason: '翌月予定',
    });
  }
);
