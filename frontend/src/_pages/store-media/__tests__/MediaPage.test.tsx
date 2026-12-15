import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MediaPage } from '..';
import { mediumApi, type MediumSummary } from '@/entities/medium';
import { useMe } from '@/entities/user';
import type { PermissionCode } from '@/entities/user';
import { notify } from '@/shared/notify';

jest.mock('@/widgets/admin-shell', () => ({
  DeniedPage: () => <p role="alert">権限の無い画面</p>,
}));

jest.mock('@/entities/user', () => ({
  ...jest.requireActual('@/entities/user'),
  useCurrentStoreId: () => '1',
}));
jest.mock('@/entities/medium', () => ({
  ...jest.requireActual('@/entities/medium/model/types'),
  mediumApi: {
    list: jest.fn(),
    create: jest.fn(),
    rename: jest.fn(),
    stop: jest.fn(),
    resume: jest.fn(),
    delete: jest.fn(),
  },
}));
jest.mock('@/entities/user/model/MeContext', () => ({
  ...jest.requireActual('@/entities/user/model/MeContext'),
  useMe: jest.fn(),
}));
jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const api = jest.mocked(mediumApi);
const medium: MediumSummary = { id: 'm1', name: '求人誌', status: 'ACTIVE', version: 3 };
const rejected = (status: number, error: string) => ({ response: { status, data: { error } } });
const rejectedOn = (status: number, field: string, error: string) => ({
  response: { status, data: { error, details: { [field]: error } } },
});
const STALE = '媒体が他の操作で更新されています。最新の状態を取得してやり直してください';
const DUPLICATE = '同じ名前の媒体が既に登録されています';
const permission = (...permissions: PermissionCode[]) =>
  jest.mocked(useMe).mockReturnValue({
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
  jest.resetAllMocks();
  permission('ADVERTISING_COST_VIEW', 'ADVERTISING_COST_MANAGE');
  api.list.mockResolvedValue([medium]);
});

const openRename = async () => {
  fireEvent.click(await screen.findByRole('button', { name: '「求人誌」の名前を変更' }));
  return screen.findByRole('dialog');
};

test('閲覧権限が無ければ一覧を取りに行かない', () => {
  permission();
  render(<MediaPage />);
  expect(screen.getByRole('alert')).toHaveTextContent('権限の無い画面');
  expect(api.list).not.toHaveBeenCalled();
});

test('閲覧だけなら操作列を出さない', async () => {
  permission('ADVERTISING_COST_VIEW');
  render(<MediaPage />);
  expect(await screen.findByText('求人誌')).toBeVisible();
  expect(screen.queryByRole('button', { name: '媒体を登録' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /停止/ })).not.toBeInTheDocument();
});

test('停止の応答で行だけを差し替え、次の操作は応答の版を送る', async () => {
  api.stop.mockResolvedValue({ ...medium, status: 'STOPPED', version: 4 });
  api.resume.mockResolvedValue({ ...medium, version: 5 });
  render(<MediaPage />);
  fireEvent.click(await screen.findByRole('button', { name: '「求人誌」を停止' }));
  expect(await screen.findByText('停止中')).toBeVisible();
  expect(api.stop).toHaveBeenCalledWith('m1', 3);
  expect(notify.success).toHaveBeenCalledWith('媒体を停止しました');
  fireEvent.click(screen.getByRole('button', { name: '「求人誌」を再開' }));
  await waitFor(() => expect(api.resume).toHaveBeenCalledWith('m1', 4));
  expect(api.list).toHaveBeenCalledTimes(1);
});

test('処理中の停止ボタンはフォーカスを保ったまま無効を示し、二度目の押下を送らない', async () => {
  let respond: (value: MediumSummary) => void = () => {};
  api.stop.mockReturnValue(new Promise(resolve => (respond = resolve)));
  render(<MediaPage />);
  const stop = await screen.findByRole('button', { name: '「求人誌」を停止' });
  fireEvent.click(stop);
  await waitFor(() => expect(stop).toHaveAttribute('aria-disabled', 'true'));
  expect(stop).not.toBeDisabled();

  fireEvent.click(stop);
  await act(async () => respond({ ...medium, status: 'STOPPED', version: 4 }));
  expect(await screen.findByText('停止中')).toBeVisible();
  expect(api.stop).toHaveBeenCalledTimes(1);
  expect(notify.success).toHaveBeenCalledTimes(1);
});

const rowActions = {
  停止: { row: medium, mock: () => api.stop, run: () => {} },
  再開: { row: { ...medium, status: 'STOPPED' as const }, mock: () => api.resume, run: () => {} },
  削除: {
    row: medium,
    mock: () => api.delete,
    run: async () =>
      fireEvent.click(
        within(await screen.findByRole('alertdialog')).getByRole('button', { name: '削除する' })
      ),
  },
};

test.each(Object.keys(rowActions) as (keyof typeof rowActions)[])(
  '%sの 412 は一覧を取り直し、取り直した版で操作させる',
  async label => {
    const { row, mock, run } = rowActions[label];
    api.list.mockResolvedValue([row]);
    mock().mockRejectedValueOnce(rejected(412, STALE));
    render(<MediaPage />);
    fireEvent.click(await screen.findByRole('button', { name: `「求人誌」を${label}` }));
    api.list.mockResolvedValue([{ ...row, version: 7 }]);
    await run();
    await waitFor(() => expect(api.list).toHaveBeenCalledTimes(2));
    expect(mock()).toHaveBeenCalledWith('m1', 3);
    expect(notify.error).toHaveBeenCalledWith(STALE);

    mock().mockResolvedValue({ ...row, version: 8 } as never);
    fireEvent.click(await screen.findByRole('button', { name: `「求人誌」を${label}` }));
    await run();
    await waitFor(() => expect(mock()).toHaveBeenLastCalledWith('m1', 7));
  }
);

test('参照されている媒体の削除（409）はサーバの文言を出し、一覧を取り直さない', async () => {
  api.delete.mockRejectedValue(rejected(409, '記録から参照されている媒体は削除できません'));
  render(<MediaPage />);
  fireEvent.click(await screen.findByRole('button', { name: '「求人誌」を削除' }));
  fireEvent.click(
    within(await screen.findByRole('alertdialog')).getByRole('button', { name: '削除する' })
  );
  await waitFor(() =>
    expect(notify.error).toHaveBeenCalledWith('記録から参照されている媒体は削除できません')
  );
  expect(api.delete).toHaveBeenCalledWith('m1', 3);
  expect(api.list).toHaveBeenCalledTimes(1);
});

test('登録は前後の空白を除いて送り、一覧を取り直して閉じる', async () => {
  api.create.mockResolvedValue('m2');
  render(<MediaPage />);
  fireEvent.click(await screen.findByRole('button', { name: '媒体を登録' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText('媒体名'), { target: { value: '  紹介  ' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(api.create).toHaveBeenCalledWith('紹介'));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(api.list).toHaveBeenCalledTimes(2);
  expect(notify.success).toHaveBeenCalledWith('媒体を登録しました');
});

test('空白だけの名前は送らずに入力横へ示す', async () => {
  render(<MediaPage />);
  fireEvent.click(await screen.findByRole('button', { name: '媒体を登録' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText('媒体名'), { target: { value: '   ' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
  expect(await within(dialog).findByText('媒体名を入力してください')).toBeVisible();
  expect(api.create).not.toHaveBeenCalled();
});

// 欄に出た誤りは案内の toast と重ねず、取り直しもしない。ダイアログを開いたまま、入力を直して送り直せる
const expectErrorOnTheNameInput = async (dialog: HTMLElement, typed: string, message: string) => {
  const input = within(dialog).getByLabelText('媒体名');
  await waitFor(() => expect(input).toHaveAccessibleDescription(message));
  expect(input).toHaveAttribute('aria-invalid', 'true');
  expect(input).toHaveValue(typed);
  expect(input).toHaveFocus();
  expect(screen.getByRole('dialog')).toBe(dialog);
  // 送信中は名前が「保存中...」なので、名前で待って busy が戻った後を見る
  expect(await within(dialog).findByRole('button', { name: '保存する' })).toBeEnabled();
  expect(notify.error).not.toHaveBeenCalled();
  expect(api.list).toHaveBeenCalledTimes(1);
};

test.each([
  ['重複（409）', 409, DUPLICATE],
  ['入力の誤り（400）', 400, '媒体名は100文字以内で入力してください'],
])('登録の%sは媒体名の欄に出し、入力を残して送り直させる', async (_, status, message) => {
  api.create.mockRejectedValueOnce(rejectedOn(status, 'name', message));
  render(<MediaPage />);
  fireEvent.click(await screen.findByRole('button', { name: '媒体を登録' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText('媒体名'), { target: { value: '求人誌' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));

  await expectErrorOnTheNameInput(dialog, '求人誌', message);

  api.create.mockResolvedValue('m2');
  fireEvent.change(within(dialog).getByLabelText('媒体名'), { target: { value: '求人誌２' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(api.create).toHaveBeenLastCalledWith('求人誌２'));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

test('改名の重複（409）は媒体名の欄に出し、取り直さずに入力を残して同じ版で送り直させる', async () => {
  api.rename.mockRejectedValueOnce(rejectedOn(409, 'name', DUPLICATE));
  render(<MediaPage />);
  const dialog = await openRename();
  fireEvent.change(within(dialog).getByLabelText('媒体名'), { target: { value: '使用中' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));

  await expectErrorOnTheNameInput(dialog, '使用中', DUPLICATE);

  api.rename.mockResolvedValue({ ...medium, name: '別名', version: 4 });
  fireEvent.change(within(dialog).getByLabelText('媒体名'), { target: { value: '別名' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(api.rename).toHaveBeenLastCalledWith('m1', '別名', 3));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

// 閉じると欄が外れ、応答の誤りがどこにも見えなくなる。送信中は閉じさせず、応答の誤りを欄に出す
test.each([
  ['キャンセル', () => fireEvent.click(screen.getByRole('button', { name: 'キャンセル' }))],
  ['×', () => fireEvent.click(screen.getByRole('button', { name: 'Close' }))],
  ['Escape', () => fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' })],
])('送信中は%sで閉じず、応答の重複を媒体名の欄に出す', async (_, close) => {
  let fail: (reason: unknown) => void = () => {};
  api.create.mockReturnValueOnce(new Promise((_, reject) => (fail = reject)));
  render(<MediaPage />);
  fireEvent.click(await screen.findByRole('button', { name: '媒体を登録' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText('媒体名'), { target: { value: '求人誌' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
  await within(dialog).findByRole('button', { name: '保存中...' });

  close();
  await act(async () => fail(rejectedOn(409, 'name', DUPLICATE)));

  await expectErrorOnTheNameInput(dialog, '求人誌', DUPLICATE);
});

test('改名の応答で行を差し替えて閉じる', async () => {
  api.rename.mockResolvedValue({ ...medium, name: '求人サイト', version: 4 });
  render(<MediaPage />);
  const dialog = await openRename();
  expect(within(dialog).getByLabelText('媒体名')).toHaveValue('求人誌');
  fireEvent.change(within(dialog).getByLabelText('媒体名'), { target: { value: '求人サイト' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(api.rename).toHaveBeenCalledWith('m1', '求人サイト', 3);
  expect(await screen.findByText('求人サイト')).toBeVisible();
  expect(api.list).toHaveBeenCalledTimes(1);
});

test('改名の項目の無い 409 は案内を出し、一覧を取り直さずに入力を残して同じ版で送り直させる', async () => {
  api.rename.mockRejectedValueOnce(rejected(409, DUPLICATE));
  render(<MediaPage />);
  const dialog = await openRename();
  fireEvent.change(within(dialog).getByLabelText('媒体名'), { target: { value: '求人サイト' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(notify.error).toHaveBeenCalledWith(DUPLICATE));
  expect(api.list).toHaveBeenCalledTimes(1);
  expect(within(screen.getByRole('dialog')).getByLabelText('媒体名')).toHaveValue('求人サイト');

  api.rename.mockResolvedValue({ ...medium, name: '別名', version: 4 });
  fireEvent.change(within(screen.getByRole('dialog')).getByLabelText('媒体名'), {
    target: { value: '別名' },
  });
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(api.rename).toHaveBeenLastCalledWith('m1', '別名', 3));
});

test.each([['版が古い（412）', 412, STALE]])(
  '改名の%sは案内を出し、入力を残したまま一覧を取り直して、取り直した版で送り直させる',
  async (_, status, message) => {
    api.rename.mockRejectedValueOnce(rejected(status, message));
    render(<MediaPage />);
    const dialog = await openRename();
    fireEvent.change(within(dialog).getByLabelText('媒体名'), { target: { value: '求人サイト' } });
    let finishList: (rows: MediumSummary[]) => void = () => {};
    api.list.mockReturnValueOnce(new Promise(resolve => (finishList = resolve)));
    fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
    await waitFor(() => expect(api.list).toHaveBeenCalledTimes(2));
    // 取り直しの応答待ちは古い行が残っているが、その版では送らせない
    await waitFor(() =>
      expect(
        within(screen.getByRole('dialog')).getByRole('button', { name: '保存する' })
      ).toBeDisabled()
    );
    await act(async () => finishList([{ ...medium, version: 6 }]));
    expect(notify.error).toHaveBeenCalledWith(message);
    expect(screen.getByRole('dialog')).toBeVisible();
    expect(within(screen.getByRole('dialog')).getByLabelText('媒体名')).toHaveValue('求人サイト');

    api.rename.mockResolvedValue({ ...medium, name: '別名', version: 7 });
    fireEvent.change(within(screen.getByRole('dialog')).getByLabelText('媒体名'), {
      target: { value: '別名' },
    });
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: '保存する' }));
    await waitFor(() => expect(api.rename).toHaveBeenLastCalledWith('m1', '別名', 6));
  }
);

test('改名の 404 は一覧を取り直し、ダイアログを削除済みの案内に置き換える', async () => {
  api.rename.mockRejectedValue({
    response: { status: 404, data: { error: '媒体が見つかりません' } },
  });
  render(<MediaPage />);
  const dialog = await openRename();
  api.list.mockResolvedValue([]);
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
  expect(await screen.findByText('この媒体は削除されています。')).toBeVisible();
  expect(screen.queryByRole('button', { name: '保存する' })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '閉じる' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

// 削除済みの案内は欄を持たず、閉じても失う誤りが無い。送信中の守りを掛けない
test.each([
  ['閉じる', () => fireEvent.click(screen.getByRole('button', { name: '閉じる' }))],
  ['×', () => fireEvent.click(screen.getByRole('button', { name: 'Close' }))],
  ['Escape', () => fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' })],
])('削除済みの案内は、他の書き込みの送信中でも%sで閉じる', async (_, close) => {
  const other: MediumSummary = { id: 'm2', name: '求人サイト', status: 'ACTIVE', version: 1 };
  api.list.mockResolvedValue([medium, other]);
  let finishDelete: () => void = () => {};
  api.delete.mockReturnValueOnce(new Promise<void>(resolve => (finishDelete = resolve)));
  api.rename.mockRejectedValueOnce({
    response: { status: 404, data: { error: '媒体が見つかりません' } },
  });
  render(<MediaPage />);
  fireEvent.click(await screen.findByRole('button', { name: '「求人サイト」を削除' }));
  fireEvent.click(
    within(await screen.findByRole('alertdialog')).getByRole('button', { name: '削除する' })
  );
  await waitFor(() => expect(api.delete).toHaveBeenCalledTimes(1));
  const dialog = await openRename();
  api.list.mockResolvedValue([other]);
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
  expect(await screen.findByText('この媒体は削除されています。')).toBeVisible();

  close();
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  await act(async () => finishDelete());
});

test('改名後の取り直しが失敗したら、入力を残したままダイアログ内で一覧を再試行させる', async () => {
  api.rename.mockRejectedValue(rejected(412, STALE));
  render(<MediaPage />);
  const dialog = await openRename();
  fireEvent.change(within(dialog).getByLabelText('媒体名'), { target: { value: '重複名' } });
  api.list.mockRejectedValue(new Error('network'));
  fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(api.list).toHaveBeenCalledTimes(2));
  expect(
    await within(screen.getByRole('dialog')).findByText('媒体一覧の取得に失敗しました')
  ).toBeVisible();
  expect(screen.queryByText('この媒体は削除されています。')).not.toBeInTheDocument();
  const dialog2 = screen.getByRole('dialog');
  expect(within(dialog2).getByLabelText('媒体名')).toHaveValue('重複名');
  // 送信中は名前が「保存中...」なので、名前で待って busy が戻った後の無効を見る
  expect(await within(dialog2).findByRole('button', { name: '保存する' })).toBeDisabled();

  api.list.mockResolvedValue([{ ...medium, version: 6 }]);
  fireEvent.click(within(dialog2).getByRole('button', { name: '再試行' }));
  await waitFor(() =>
    expect(within(dialog2).getByRole('button', { name: '保存する' })).toBeEnabled()
  );
  expect(within(dialog2).getByLabelText('媒体名')).toHaveValue('重複名');
  api.rename.mockResolvedValue({ ...medium, name: '重複名', version: 7 });
  fireEvent.click(within(dialog2).getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(api.rename).toHaveBeenLastCalledWith('m1', '重複名', 6));
});
