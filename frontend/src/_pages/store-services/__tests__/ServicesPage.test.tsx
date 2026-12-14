import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { notify } from '@/shared/notify';
import ServicesPage from '../ui/ServicesPage';
import { serviceApi } from '@/entities/service';
import { useMe } from '@/entities/user';
import type { PermissionCode } from '@/entities/user';

jest.mock('@/widgets/admin-shell', () => ({
  DeniedPage: () => <p role="alert">権限の無い画面</p>,
}));

jest.mock('@/entities/user/model/MeContext', () => ({
  ...jest.requireActual('@/entities/user/model/MeContext'),
  useMe: jest.fn(),
}));
jest.mock('@/entities/service', () => ({
  serviceApi: {
    list: jest.fn(),
    get: jest.fn(),
    create: jest.fn(),
    update: jest.fn(),
    remove: jest.fn(),
    history: jest.fn(),
  },
  serviceKindLabels: { COURSE: 'コース', SPECIAL_SERVICE: '特殊サービス', SURCHARGE: '加算' },
}));
jest.mock('@/entities/user', () => ({
  ...jest.requireActual('@/entities/user'),
  useCurrentStoreId: () => '1',
  useStoreContext: () => ({
    stores: [{ id: 1, name: 'テスト店舗' }],
    currentStoreId: '1',
    currentStore: { id: 1, name: 'テスト店舗' },
    loadFailed: false,
    reload: jest.fn(),
  }),
}));
jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));
const api = jest.mocked(serviceApi);
const mockedUseMe = useMe as jest.MockedFunction<typeof useMe>;
const meWith = (permissions: PermissionCode[]) =>
  mockedUseMe.mockReturnValue({
    me: {
      email: 'staff@example.com',
      user_type: 'STAFF',
      permissions,
      line_linked: false,
      email_verified: false,
      version: 0,
    },
    isLoading: false,
    failure: null,
    reload: jest.fn(),
    setMe: jest.fn(),
  });
beforeEach(() => {
  jest.clearAllMocks();
  meWith(['SERVICE_MANAGE']);
  api.list.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  api.create.mockResolvedValue({ id: '10' });
});
it('権限がない利用者には設定値も操作も取得しない', async () => {
  meWith(['ORDER_MANAGE']);
  render(<ServicesPage />);
  expect(await screen.findByRole('alert')).toHaveTextContent('権限の無い画面');
  expect(api.list).not.toHaveBeenCalled();
  expect(screen.queryByRole('button', { name: '新規作成' })).not.toBeInTheDocument();
});
it('コースを入力し整数円で保存できる', async () => {
  render(<ServicesPage />);
  fireEvent.click(await screen.findByRole('button', { name: '新規作成' }));
  fireEvent.change(screen.getByLabelText('名称'), { target: { value: '基本' } });
  fireEvent.change(screen.getByLabelText('所要時間（分）'), { target: { value: '60' } });
  fireEvent.change(screen.getByLabelText('価格（円）'), { target: { value: '12000' } });
  fireEvent.change(screen.getByLabelText('固定報酬（円）'), { target: { value: '7000' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() =>
    expect(api.create).toHaveBeenCalledWith({
      kind: 'COURSE',
      name: '基本',
      duration_minutes: 60,
      charge_type: undefined,
      price: 12000,
      remuneration: 7000,
    })
  );
});

const item = {
  id: '10',
  kind: 'COURSE' as const,
  name: '基本',
  duration_minutes: 60,
  price: 12000,
  remuneration: 7000,
  version: 1,
  deleted: false,
  created_at: '2026-09-14T00:00:00Z',
  updated_at: '2026-09-14T00:00:00Z',
};
function seedItem() {
  api.list.mockResolvedValue({ rows: [item], page: 0, pageCount: 1, total: 1 });
  api.get.mockResolvedValue(item);
}
it('価格より大きい報酬は入力横に示し保存しない', async () => {
  seedItem();
  render(<ServicesPage />);
  fireEvent.click(await screen.findByRole('button', { name: '編集' }));
  fireEvent.change(await screen.findByLabelText('固定報酬（円）'), { target: { value: '12001' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  expect(await screen.findByText('報酬は価格以下で入力してください')).toBeInTheDocument();
  expect(api.update).not.toHaveBeenCalled();
});
it('更新競合では再取得した条件を再確認してから保存する', async () => {
  seedItem();
  api.update
    .mockRejectedValueOnce({ response: { status: 412 } })
    .mockResolvedValue({ ...item, version: 3 });
  render(<ServicesPage />);
  fireEvent.click(await screen.findByRole('button', { name: '編集' }));
  fireEvent.change(await screen.findByLabelText('名称'), { target: { value: '自分の変更' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  const reload = await screen.findByRole('button', {
    name: '入力を破棄して最新の内容を読み込む',
  });
  expect(screen.getByRole('button', { name: '保存する' })).toBeDisabled();
  expect(screen.getByLabelText('名称')).toHaveValue('自分の変更');
  // 保存は操作帯にあるので、案内は本文の末尾（操作帯の直前）に出る
  expect(
    screen.getByLabelText('名称').compareDocumentPosition(reload) & Node.DOCUMENT_POSITION_FOLLOWING
  ).toBeTruthy();
  api.get.mockResolvedValue({ ...item, name: '別担当の変更', version: 2 });
  fireEvent.click(reload);
  await waitFor(() => expect(screen.getByLabelText('名称')).toHaveValue('別担当の変更'));
  expect(api.update).toHaveBeenCalledTimes(1);
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() =>
    expect(api.update).toHaveBeenLastCalledWith(
      '10',
      expect.objectContaining({ name: '別担当の変更' }),
      2
    )
  );
  expect(api.update.mock.lastCall?.[1]).not.toHaveProperty('expected_version');
});
it('削除は確認後にのみ実行し古い版本を送る', async () => {
  seedItem();
  api.remove.mockResolvedValue();
  render(<ServicesPage />);
  fireEvent.click(await screen.findByRole('button', { name: '削除' }));
  expect(api.remove).not.toHaveBeenCalled();
  expect(screen.getByRole('alertdialog')).toHaveTextContent('版本 1');
  fireEvent.click(screen.getByRole('button', { name: 'キャンセル' }));
  expect(api.remove).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: '削除' }));
  fireEvent.click(screen.getByRole('button', { name: '削除する' }));
  await waitFor(() => expect(api.remove).toHaveBeenCalledWith('10', 1));
});
it('削除が競合したら警告を出し、取り直しの間は行を出さず、最新の版で削除し直せる', async () => {
  let finish: (value: {
    rows: (typeof item)[];
    page: number;
    pageCount: number;
    total: number;
  }) => void = () => {};
  api.list
    .mockResolvedValueOnce({ rows: [item], page: 0, pageCount: 1, total: 1 })
    .mockImplementationOnce(() => new Promise(resolve => (finish = resolve)));
  api.remove.mockRejectedValueOnce({ response: { status: 412 } }).mockResolvedValueOnce();
  render(<ServicesPage />);
  fireEvent.click(await screen.findByRole('button', { name: '削除' }));
  fireEvent.click(screen.getByRole('button', { name: '削除する' }));

  expect(await screen.findByText('読み込み中...')).toBeInTheDocument();
  expect(notify.warning).toHaveBeenCalledWith(
    '設定が変更されています。最新の内容を確認してから削除してください'
  );
  expect(screen.queryByRole('button', { name: '削除' })).not.toBeInTheDocument();

  await act(async () =>
    finish({ rows: [{ ...item, version: 2 }], page: 0, pageCount: 1, total: 1 })
  );
  fireEvent.click(await screen.findByRole('button', { name: '削除' }));
  fireEvent.click(screen.getByRole('button', { name: '削除する' }));
  await waitFor(() => expect(api.remove).toHaveBeenLastCalledWith('10', 2));
});
it('取得失敗を空一覧にせず再試行できる', async () => {
  api.list.mockRejectedValueOnce(new Error('offline'));
  render(<ServicesPage />);
  expect(await screen.findByRole('alert')).toHaveTextContent('サービス一覧の取得に失敗しました');
  expect(screen.queryByText('該当するサービスはありません')).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '再試行' }));
  expect(await screen.findByText('該当するサービスはありません')).toBeInTheDocument();
});
it('削除済みの項目は履歴だけを開き前後の金額を照会できる', async () => {
  api.list.mockResolvedValue({
    rows: [{ ...item, deleted: true }],
    page: 0,
    pageCount: 1,
    total: 1,
  });
  api.history.mockResolvedValue({
    rows: [
      {
        id: 'r2',
        version: 2,
        operation: 'DELETED',
        actor_id: '3',
        occurred_at: item.created_at,
        before: item,
        after: { ...item, deleted: true, version: 2 },
      },
    ],
    page: 0,
    pageCount: 1,
    total: 1,
  });
  render(<ServicesPage />);
  fireEvent.click(await screen.findByRole('button', { name: '履歴' }));
  expect(screen.queryByRole('button', { name: '編集' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '削除' })).not.toBeInTheDocument();
  expect(await screen.findByText('版本 2 · 削除')).toBeInTheDocument();
  expect(within(screen.getByRole('dialog')).getAllByText('7,000 円')).toHaveLength(2);
});
it('変更履歴をページ番号で送り、次のページを取り直す', async () => {
  seedItem();
  const revision = (id: string, version: number) => ({
    id,
    version,
    operation: 'UPDATED' as const,
    actor_id: '3',
    occurred_at: item.created_at,
    before: item,
    after: { ...item, version },
  });
  api.history
    .mockResolvedValueOnce({ rows: [revision('r3', 3)], page: 0, pageCount: 2, total: 2 })
    .mockResolvedValueOnce({ rows: [revision('r2', 2)], page: 1, pageCount: 2, total: 2 });
  render(<ServicesPage />);
  fireEvent.click(await screen.findByRole('button', { name: '履歴' }));
  expect(await screen.findByText('版本 3 · 変更')).toBeInTheDocument();
  fireEvent.click(within(screen.getByRole('dialog')).getAllByRole('button', { name: '次へ' })[0]);
  expect(await screen.findByText('版本 2 · 変更')).toBeInTheDocument();
  expect(screen.queryByText('版本 3 · 変更')).not.toBeInTheDocument();
  expect(api.history).toHaveBeenLastCalledWith('10', 1);
});
it.each(['編集', '履歴'])('%s の取得で権限不足になったら設定値を消して案内する', async action => {
  seedItem();
  api.get.mockRejectedValue({ response: { status: 403 } });
  api.history.mockRejectedValue({ response: { status: 403 } });
  render(<ServicesPage />);
  fireEvent.click(await screen.findByRole('button', { name: action }));
  expect(await screen.findByRole('alert')).toHaveTextContent('サービス設定の権限がありません');
  expect(screen.queryByText('12,000 円')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '再試行' })).not.toBeInTheDocument();
});
it('存在しない詳細を Escape で閉じても一覧を再取得する', async () => {
  seedItem();
  api.get.mockRejectedValue({ response: { status: 404 } });
  render(<ServicesPage />);
  fireEvent.click(await screen.findByRole('button', { name: '編集' }));
  expect(await screen.findByRole('alert')).toHaveTextContent(
    'サービスが存在しないか削除されています'
  );
  api.list.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape', code: 'Escape' });
  await waitFor(() => expect(api.list).toHaveBeenCalledTimes(2));
  expect(await screen.findByText('該当するサービスはありません')).toBeInTheDocument();
});

it.each([400, 404])(
  '編集中に削除された項目は %s 応答後に入力を閉じて一覧を更新する',
  async status => {
    seedItem();
    api.update.mockRejectedValueOnce({ response: { status } });
    render(<ServicesPage />);
    fireEvent.click(await screen.findByRole('button', { name: '編集' }));
    await screen.findByLabelText('名称');
    api.get.mockResolvedValue({ ...item, deleted: true, version: 2 });
    api.list.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'サービスが存在しないか削除されています'
    );
    expect(screen.queryByRole('button', { name: '保存する' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '閉じる' }));
    expect(await screen.findByText('該当するサービスはありません')).toBeInTheDocument();
    expect(api.update).toHaveBeenCalledTimes(1);
  }
);

it('編集の 400 で項目が残っていれば、取り直しの間も入力を外さない', async () => {
  seedItem();
  api.update.mockRejectedValueOnce({
    response: { status: 400, data: { error: '名称が不正です' } },
  });
  render(<ServicesPage />);
  fireEvent.click(await screen.findByRole('button', { name: '編集' }));
  fireEvent.change(await screen.findByLabelText('名称'), { target: { value: '書き換えた名称' } });
  let arrive: (value: typeof item) => void = () => {};
  api.get.mockImplementationOnce(() => new Promise(resolve => (arrive = resolve)));
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));

  await waitFor(() => expect(api.get).toHaveBeenCalledTimes(2));
  expect(screen.getByLabelText('名称')).toHaveValue('書き換えた名称');
  await act(async () => arrive(item));
  await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
  expect(screen.getByLabelText('名称')).toHaveValue('書き換えた名称');
});

it.each([400, 404, 412])('削除の %s 応答後は一覧を更新し古い項目を除く', async status => {
  seedItem();
  api.remove.mockRejectedValueOnce({ response: { status } });
  render(<ServicesPage />);
  fireEvent.click(await screen.findByRole('button', { name: '削除' }));
  api.list.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  fireEvent.click(
    within(screen.getByRole('alertdialog')).getByRole('button', { name: '削除する' })
  );
  expect(await screen.findByText('該当するサービスはありません')).toBeInTheDocument();
  expect(api.remove).toHaveBeenCalledTimes(1);
  expect(api.list).toHaveBeenCalledTimes(2);
});
