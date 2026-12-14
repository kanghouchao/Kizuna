import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { remunerationApi, type Guarantee, type Statement } from '../../api';
import { LOAD_LATEST_LABEL } from '@/shared/ui';
import { useMe } from '@/entities/user';
import { storeSessionToken } from '@/shared/api';
import { notify } from '@/shared/notify';
import type { PermissionCode } from '@/entities/user';
import { RemunerationStatementPanel } from '../RemunerationStatementPanel';
import { RemunerationEditor } from '../RemunerationEditor';
import { RemunerationManagement } from '../RemunerationManagement';
jest.mock('../../api', () => ({
  remunerationApi: {
    statement: jest.fn(),
    createBonus: jest.fn(),
    correctBonus: jest.fn(),
    cancelBonus: jest.fn(),
    createGuarantee: jest.fn(),
    correctGuarantee: jest.fn(),
    cancelGuarantee: jest.fn(),
    guarantees: jest.fn(),
    bonuses: jest.fn(),
    changes: jest.fn(),
  },
}));
jest.mock('@/entities/user/model/MeContext', () => ({
  ...jest.requireActual('@/entities/user/model/MeContext'),
  useMe: jest.fn(),
}));
jest.mock('@/entities/user/model/StoreContext', () => ({
  ...jest.requireActual('@/entities/user/model/StoreContext'),
  useStoreContext: () => ({ currentStoreId: '1' }),
}));
const mockedUseMe = useMe as jest.MockedFunction<typeof useMe>;
// 画面の /me と、このタブのトークンの利用者を同じ利用者に揃える
const meAs = (userId: number, permissions: PermissionCode[]) => {
  storeSessionToken({ token: 't', expires_at: 1, user_id: userId, refresh_expires_at: 2 });
  mockedUseMe.mockReturnValue({
    me: {
      email: `user${userId}@kizuna.test`,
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
};
const statement = jest.mocked(remunerationApi.statement);
const page = { content: [], page: { number: 0, size: 20, total_elements: 0, total_pages: 0 } };
const data: Statement = {
  store_id: 1,
  store_name: '店舗',
  person_id: 2,
  name: '本人',
  month: '2026-09',
  generated_at: '2026-10-01T00:00:00Z',
  order_total: 7000,
  known_guarantee_total: 0,
  bonus_total: 1000,
  accepted_days: 0,
  acceptable_days: 0,
  days: [
    {
      business_date: '2026-09-30',
      order_amount: 7000,
      closed_duration: 'PT3H',
      attendance_incomplete: true,
      guarantee_status: 'PENDING_ATTENDANCE',
      bonus_amount: 1000,
      acceptance_state: 'NOT_ACCEPTABLE',
      not_acceptable_reason: 'GUARANTEE_UNDETERMINED',
    },
  ],
  orders: page,
  bonus_awards: page,
};
beforeEach(() => {
  jest.clearAllMocks();
  meAs(7, []);
  statement.mockResolvedValue(data);
  jest.mocked(remunerationApi.guarantees).mockResolvedValue({ version: 0, entries: page });
  jest.mocked(remunerationApi.bonuses).mockResolvedValue(page);
});
it('未終了時は既知小計を示し完全合計を捏造しない', async () => {
  render(
    <RemunerationStatementPanel scope={{ scope: 'store', personId: 2 }} month="2026-09" canView />
  );
  fireEvent.click(await screen.findByRole('button', { name: '保証・ボーナスを含む月次明細' }));
  expect(await screen.findByText('退勤記録待ち')).toBeInTheDocument();
  expect(screen.getByText('生成日時：2026/10/1 9:00:00')).toBeInTheDocument();
  expect(screen.getByText(/現在計算できる保証の小計/)).toBeInTheDocument();
  expect(screen.queryByText('¥8,000')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'ボーナスを記録' })).not.toBeInTheDocument();
});
it('停止日の未終了表示はゼロの保証合計と両立する', async () => {
  statement.mockResolvedValue({
    ...data,
    guarantee_total: 0,
    total: 8000,
    days: [{ ...data.days[0], guarantee_status: 'STOPPED', guarantee_amount: 0 }],
  });
  render(
    <RemunerationStatementPanel scope={{ scope: 'store', personId: 2 }} month="2026-09" canView />
  );
  fireEvent.click(await screen.findByRole('button', { name: '保証・ボーナスを含む月次明細' }));
  expect(await screen.findByText('保証停止')).toBeInTheDocument();
  expect(screen.getByText('未終了の記録あり')).toBeInTheDocument();
  expect(screen.getByText('¥8,000')).toBeInTheDocument();
  expect(screen.queryByText(/現在計算できる保証の小計/)).not.toBeInTheDocument();
});
it('参照権限のない店舗利用者に追加金額の導線を出さない', async () => {
  render(
    <RemunerationStatementPanel
      scope={{ scope: 'store', personId: 2 }}
      month="2026-09"
      canView={false}
    />
  );
  expect(screen.queryByRole('button')).not.toBeInTheDocument();
  expect(statement).not.toHaveBeenCalled();
});
it('店舗の明細に保証・ボーナスの管理を出す', async () => {
  meAs(7, ['BONUS_AWARD']);
  render(
    <RemunerationStatementPanel scope={{ scope: 'store', personId: 2 }} month="2026-09" canView />
  );
  fireEvent.click(await screen.findByRole('button', { name: '保証・ボーナスを含む月次明細' }));
  await screen.findByText('退勤記録待ち');
  await waitFor(() => expect(remunerationApi.guarantees).toHaveBeenCalled());
});
it('取得失敗時は旧合計を残さず領域内で再試行する', async () => {
  render(
    <RemunerationStatementPanel scope={{ scope: 'store', personId: 2 }} month="2026-09" canView />
  );
  fireEvent.click(await screen.findByRole('button', { name: '保証・ボーナスを含む月次明細' }));
  await screen.findByText('退勤記録待ち');
  statement.mockRejectedValueOnce(new Error('failed'));
  fireEvent.click(screen.getByRole('button', { name: '内訳を再照会' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('取得できません');
  expect(screen.queryByText('¥7,000')).not.toBeInTheDocument();
});
it('ボーナス保存に帰属日と理由と要求キーを送り、起こした店舗に固定する', async () => {
  jest.mocked(remunerationApi.createBonus).mockResolvedValue();
  const saved = jest.fn();
  render(
    <RemunerationEditor
      open
      personId={2}
      personName="本人"
      storeId="1"
      target={{ kind: 'bonus' }}
      onLatest={jest.fn()}
      onClose={jest.fn()}
      onSaved={saved}
    />
  );
  fillBonus();
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(saved).toHaveBeenCalled());
  expect(remunerationApi.createBonus).toHaveBeenCalledWith(
    2,
    {
      award_date: '2026-09-30',
      amount: 1000,
      reason: '付与理由',
      request_id: expect.stringMatching(/^[0-9a-f-]{36}$/),
    },
    { headers: { 'X-Store-ID': '1' } }
  );
});

it('必須入力の不足をブラウザの吹き出しではなく日本語で示す', async () => {
  render(
    <RemunerationEditor
      open
      personId={2}
      personName="本人"
      storeId="1"
      target={{ kind: 'bonus' }}
      onLatest={jest.fn()}
      onClose={jest.fn()}
      onSaved={jest.fn()}
    />
  );
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  expect(await screen.findByText('日付を入力してください')).toBeInTheDocument();
  expect(screen.getByText('金額を整数の円で入力してください')).toBeInTheDocument();
  expect(screen.getByText('理由を入力してください')).toBeInTheDocument();
  expect(remunerationApi.createBonus).not.toHaveBeenCalled();
});
it('履歴を開き直すと同一記録でも先頭ページへ戻り別記録のページ位置を引き継がない', async () => {
  jest.mocked(remunerationApi.guarantees).mockResolvedValue({ version: 0, entries: page });
  const bonus = (id: string) => ({
    id,
    person_id: 2,
    award_date: '2026-09-30',
    amount: 1000,
    effective_amount: 1000,
    reason: id,
    version: 0,
  });
  jest
    .mocked(remunerationApi.bonuses)
    .mockResolvedValue({ ...page, content: [bonus('a'), bonus('b')] });
  const changes = jest.mocked(remunerationApi.changes);
  changes.mockImplementation(async (_kind, _id, number = 0) => ({
    content: [],
    page: {
      number,
      size: 20,
      total_pages: 2,
      total_elements: 21,
    },
  }));
  render(
    <RemunerationManagement
      personName="本人"
      personId={2}
      month="2026-09"
      refreshKey={0}
      onSaved={jest.fn()}
    />
  );
  fireEvent.click((await screen.findAllByRole('button', { name: 'ボーナスの変更履歴' }))[0]);
  fireEvent.click((await screen.findAllByRole('button', { name: '次へ' }))[0]);
  await waitFor(() => expect(changes).toHaveBeenLastCalledWith('bonus', 'a', 1));
  fireEvent.click(screen.getByRole('button', { name: 'Close' }));
  fireEvent.click(screen.getAllByRole('button', { name: 'ボーナスの変更履歴' })[1]);
  await waitFor(() => expect(changes).toHaveBeenLastCalledWith('bonus', 'b', 0));
  fireEvent.click((await screen.findAllByRole('button', { name: '次へ' }))[0]);
  await waitFor(() => expect(changes).toHaveBeenLastCalledWith('bonus', 'b', 1));
  fireEvent.click(screen.getByRole('button', { name: 'Close' }));
  fireEvent.click(screen.getAllByRole('button', { name: 'ボーナスの変更履歴' })[1]);
  await waitFor(() => expect(changes).toHaveBeenLastCalledWith('bonus', 'b', 0));
});

const fillBonus = () => {
  fireEvent.change(screen.getByLabelText('帰属日'), { target: { value: '2026-09-30' } });
  fireEvent.change(screen.getByLabelText('付与額（円）'), { target: { value: '1000' } });
  fireEvent.change(screen.getByLabelText('理由・説明'), { target: { value: '付与理由' } });
};
const allowBonus = () => {
  meAs(7, ['BONUS_AWARD']);
  jest.mocked(remunerationApi.guarantees).mockResolvedValue({ version: 0, entries: page });
  jest.mocked(remunerationApi.bonuses).mockResolvedValue(page);
};
it('結果不明の間は入力を止め、閉じた後も一覧から元の内容を復元して確認できる', async () => {
  allowBonus();
  const create = jest.mocked(remunerationApi.createBonus);
  create.mockRejectedValueOnce(new Error('応答喪失')).mockResolvedValue();
  const saved = jest.fn();
  const view = render(
    <RemunerationManagement
      key="first"
      personId={2}
      personName="元の本人"
      month="2026-09"
      refreshKey={0}
      onSaved={saved}
    />
  );
  fireEvent.click(screen.getByRole('button', { name: 'ボーナスを記録' }));
  fillBonus();
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await screen.findByRole('button', { name: '元の内容で結果を確認' });
  expect(
    screen.getByText(/送信結果が未確認です。元の本人 の元の内容を保持しています。/)
  ).toBeInTheDocument();
  expect(screen.getByLabelText('付与額（円）')).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: '閉じる' }));
  // 別の本人の画面からも、元の本人の未確認の送信を案内して新しい記録を止める
  view.rerender(
    <RemunerationManagement
      key="other"
      personId={3}
      personName="別の本人"
      month="2026-09"
      refreshKey={0}
      onSaved={saved}
    />
  );
  expect(screen.getByRole('button', { name: 'ボーナスを記録' })).toBeDisabled();
  expect(screen.getByText(/元の本人 の送信結果を確認するまで/)).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '未確認の送信を復元' }));
  expect(screen.getByLabelText('付与額（円）')).toHaveValue(1000);
  expect(screen.getByLabelText('理由・説明')).toHaveValue('付与理由');
  fireEvent.click(screen.getByRole('button', { name: '元の内容で結果を確認' }));
  await waitFor(() => expect(saved).toHaveBeenCalledTimes(1));
  expect(create.mock.calls[1]).toEqual(create.mock.calls[0]);
  expect(screen.getByRole('button', { name: 'ボーナスを記録' })).toBeEnabled();
});
it('送信中は閉じる操作を止める', async () => {
  allowBonus();
  let complete!: () => void;
  jest.mocked(remunerationApi.createBonus).mockImplementationOnce(
    () =>
      new Promise<void>(resolve => {
        complete = resolve;
      })
  );
  const saved = jest.fn();
  render(
    <RemunerationManagement
      personId={2}
      personName="本人"
      month="2026-09"
      refreshKey={0}
      onSaved={saved}
    />
  );
  fireEvent.click(screen.getByRole('button', { name: 'ボーナスを記録' }));
  fillBonus();
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await screen.findByRole('button', { name: '送信中...' });
  expect(screen.getByRole('button', { name: '閉じる' })).toBeDisabled();
  fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });
  expect(screen.getByRole('dialog')).toBeInTheDocument();
  await act(async () => complete());
  expect(saved).toHaveBeenCalledTimes(1);
});

const stale = { response: { status: 412, data: { error: '他の操作で更新されています' } } };
const term = (version: number, extra: Partial<Guarantee> = {}): Guarantee => ({
  id: 'g',
  person_id: 2,
  effective_from: '2026-09-01',
  state: 'ACTIVE',
  daily_amount: 10000,
  reason: '契約日額',
  version,
  ...extra,
});
const allowGuarantee = (entries: Guarantee[], timeline = 4) => {
  meAs(7, ['GUARANTEE_MANAGE', 'REMUNERATION_CORRECT']);
  jest
    .mocked(remunerationApi.guarantees)
    .mockResolvedValue({ version: timeline, entries: { ...page, content: entries } });
};
const management = () =>
  render(
    <RemunerationManagement
      personId={2}
      personName="本人"
      month="2026-09"
      refreshKey={0}
      onSaved={jest.fn()}
    />
  );
it('保証条件の訂正は条件の行の版を送り、412 の後は入力を残して止め、読み込みで最新の行に置き換える', async () => {
  allowGuarantee([term(3)]);
  const correct = jest.mocked(remunerationApi.correctGuarantee);
  correct.mockRejectedValueOnce(stale).mockResolvedValue();
  const warning = jest.spyOn(notify, 'warning');
  const failed = jest.spyOn(notify, 'error');
  management();
  fireEvent.click(await screen.findByRole('button', { name: '保証条件を訂正' }));
  fireEvent.change(screen.getByLabelText('日額（円）'), { target: { value: '12000' } });
  fireEvent.change(screen.getByLabelText('訂正理由（内部記録）'), { target: { value: '転記' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  expect(await screen.findByRole('button', { name: LOAD_LATEST_LABEL })).toBeEnabled();
  expect(correct).toHaveBeenLastCalledWith(
    'g',
    3,
    expect.objectContaining({ daily_amount: 12000, correction_reason: '転記' }),
    { headers: { 'X-Store-ID': '1' } }
  );
  expect(screen.getByLabelText('日額（円）')).toHaveValue(12000);
  expect(screen.getByRole('button', { name: '保存する' })).toBeDisabled();
  expect(warning).toHaveBeenCalledWith('他の操作で更新されています');
  expect(failed).not.toHaveBeenCalled();

  allowGuarantee([term(5, { daily_amount: 11000, reason: '改定' })], 6);
  fireEvent.click(screen.getByRole('button', { name: LOAD_LATEST_LABEL }));
  await waitFor(() => expect(screen.getByLabelText('日額（円）')).toHaveValue(11000));
  expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('訂正理由（内部記録）'), { target: { value: '再訂正' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(correct).toHaveBeenCalledTimes(2));
  expect(correct.mock.calls[1][1]).toBe(5);
});
it('最新の行が取り消されていたら、読み込んでも送信を止めたまま一覧での確認を促す', async () => {
  allowGuarantee([term(3)]);
  jest.mocked(remunerationApi.cancelGuarantee).mockRejectedValueOnce(stale);
  management();
  fireEvent.click(await screen.findByRole('button', { name: '保証条件を取り消す' }));
  fireEvent.change(screen.getByLabelText('取消理由'), { target: { value: '誤記' } });
  fireEvent.click(screen.getByRole('button', { name: '取消内容を確認' }));
  fireEvent.click(await screen.findByRole('button', { name: '取り消す' }));
  allowGuarantee([term(4, { cancelled_at: '2026-10-01T00:00:00Z' })], 5);
  fireEvent.click(await screen.findByRole('button', { name: LOAD_LATEST_LABEL }));
  expect(await screen.findByText(/取り消されたか一覧に見つかりません/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: '取消内容を確認' })).toBeDisabled();
  expect(remunerationApi.cancelGuarantee).toHaveBeenCalledWith(
    'g',
    3,
    expect.objectContaining({ reason: '誤記' }),
    { headers: { 'X-Store-ID': '1' } }
  );
});
it('保証条件の登録は時間線の版を送り、412 ならすぐ最新の版を読み、入力を残したまま送り直せる', async () => {
  allowGuarantee([], 4);
  const create = jest.mocked(remunerationApi.createGuarantee);
  create.mockRejectedValueOnce(stale).mockResolvedValue();
  management();
  fireEvent.click(await screen.findByRole('button', { name: '保証条件を追加・停止' }));
  fireEvent.change(screen.getByLabelText('適用開始日'), { target: { value: '2026-10-01' } });
  fireEvent.change(screen.getByLabelText('日額（円）'), { target: { value: '9000' } });
  fireEvent.change(screen.getByLabelText('理由・説明'), { target: { value: '新条件' } });
  allowGuarantee([term(0)], 7);
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  expect(await screen.findByText(/最新の保証条件を読み込みました/)).toBeInTheDocument();
  expect(create).toHaveBeenLastCalledWith(2, 4, expect.objectContaining({ daily_amount: 9000 }), {
    headers: { 'X-Store-ID': '1' },
  });
  expect(screen.getByLabelText('日額（円）')).toHaveValue(9000);
  await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(create).toHaveBeenCalledTimes(2));
  expect(create.mock.calls[1][1]).toBe(7);
});
it('登録の 412 の後に最新の版を読めなければ、入力を残して保存を止め、読み直せたら新しい版で送る', async () => {
  allowGuarantee([], 4);
  const create = jest.mocked(remunerationApi.createGuarantee);
  create.mockRejectedValueOnce(stale).mockResolvedValue();
  const failed = jest.spyOn(notify, 'error');
  management();
  fireEvent.click(await screen.findByRole('button', { name: '保証条件を追加・停止' }));
  fireEvent.change(screen.getByLabelText('適用開始日'), { target: { value: '2026-10-01' } });
  fireEvent.change(screen.getByLabelText('日額（円）'), { target: { value: '9000' } });
  fireEvent.change(screen.getByLabelText('理由・説明'), { target: { value: '新条件' } });
  jest.mocked(remunerationApi.guarantees).mockRejectedValueOnce(new Error('boom'));
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));

  const retry = await screen.findByRole('button', { name: '再試行' });
  expect(screen.getByText(/最新の保証条件を読み込めませんでした/)).toBeInTheDocument();
  // 失敗は領域が名乗るので toast は出さない
  expect(failed).not.toHaveBeenCalled();
  expect(screen.getByRole('button', { name: '保存する' })).toBeDisabled();
  expect(screen.getByLabelText('日額（円）')).toHaveValue(9000);
  expect(create).toHaveBeenCalledTimes(1);

  allowGuarantee([term(0)], 7);
  fireEvent.click(retry);
  expect(await screen.findByText(/最新の保証条件を読み込みました/)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '再試行' })).not.toBeInTheDocument();
  expect(screen.getByLabelText('日額（円）')).toHaveValue(9000);
  await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(create).toHaveBeenCalledTimes(2));
  expect(create.mock.calls[1][1]).toBe(7);
});
it('訂正の 412 の後に読み込みが失敗しても、送信は止めたままにする', async () => {
  allowGuarantee([term(3)]);
  const correct = jest.mocked(remunerationApi.correctGuarantee);
  correct.mockRejectedValueOnce(stale);
  management();
  fireEvent.click(await screen.findByRole('button', { name: '保証条件を訂正' }));
  fireEvent.change(screen.getByLabelText('訂正理由（内部記録）'), { target: { value: '転記' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  const load = await screen.findByRole('button', { name: LOAD_LATEST_LABEL });
  jest.mocked(remunerationApi.guarantees).mockRejectedValueOnce(new Error('boom'));
  fireEvent.click(load);
  await waitFor(() => expect(notify.error).toHaveBeenCalled());
  await waitFor(() =>
    expect(screen.getByRole('button', { name: LOAD_LATEST_LABEL })).toBeEnabled()
  );
  expect(screen.getByRole('button', { name: '保存する' })).toBeDisabled();
  expect(correct).toHaveBeenCalledTimes(1);
});
it('ボーナスの訂正はボーナスの版を送り、412 の後は読み込むまで送らない', async () => {
  meAs(7, ['BONUS_AWARD', 'REMUNERATION_CORRECT']);
  const bonus = {
    id: 'b',
    person_id: 2,
    award_date: '2026-09-30',
    amount: 1000,
    effective_amount: 1000,
    reason: '付与',
    version: 2,
  };
  jest.mocked(remunerationApi.bonuses).mockResolvedValue({ ...page, content: [bonus] });
  const correct = jest.mocked(remunerationApi.correctBonus);
  correct.mockRejectedValueOnce(stale);
  management();
  fireEvent.click(await screen.findByRole('button', { name: 'ボーナスを訂正' }));
  fireEvent.change(screen.getByLabelText('訂正理由（内部記録）'), { target: { value: '訂正' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  expect(await screen.findByRole('button', { name: LOAD_LATEST_LABEL })).toBeEnabled();
  expect(correct).toHaveBeenCalledWith('b', 2, expect.anything(), {
    headers: { 'X-Store-ID': '1' },
  });
  expect(screen.getByRole('button', { name: '保存する' })).toBeDisabled();
});
it('ボーナスの取消は取り消す行を示し、読み込んだ後は最新の行の金額を名乗ってその版で送る', async () => {
  meAs(7, ['BONUS_AWARD', 'REMUNERATION_CORRECT']);
  const bonus = {
    id: 'b',
    person_id: 2,
    award_date: '2026-09-30',
    amount: 5000,
    effective_amount: 5000,
    reason: '月間賞',
    version: 2,
  };
  const bonuses = jest.mocked(remunerationApi.bonuses);
  bonuses.mockResolvedValue({ ...page, content: [bonus] });
  const cancel = jest.mocked(remunerationApi.cancelBonus);
  cancel.mockRejectedValueOnce(stale).mockResolvedValue();
  management();
  fireEvent.click(await screen.findByRole('button', { name: 'ボーナスを取り消す' }));
  const dialog = await screen.findByRole('dialog');
  expect(within(dialog).getByText('2026-09-30')).toBeInTheDocument();
  expect(within(dialog).getByText('¥5,000')).toBeInTheDocument();
  expect(within(dialog).getByText('月間賞')).toBeInTheDocument();
  fireEvent.change(within(dialog).getByLabelText('取消理由'), { target: { value: '誤記' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '取消内容を確認' }));
  const first = await screen.findByRole('alertdialog');
  expect(within(first).getByText(/2026-09-30.*¥5,000/)).toBeInTheDocument();
  fireEvent.click(within(first).getByRole('button', { name: '取り消す' }));

  // 他人が ¥5,000 を ¥50,000 へ訂正した行
  bonuses.mockResolvedValue({
    ...page,
    content: [{ ...bonus, amount: 50000, effective_amount: 50000, reason: '訂正後', version: 3 }],
  });
  fireEvent.click(await within(dialog).findByRole('button', { name: LOAD_LATEST_LABEL }));
  await waitFor(() => expect(within(dialog).getByText('¥50,000')).toBeInTheDocument());
  expect(within(dialog).queryByText('¥5,000')).not.toBeInTheDocument();
  expect(within(dialog).getByText('訂正後')).toBeInTheDocument();
  fireEvent.change(within(dialog).getByLabelText('取消理由'), { target: { value: '誤記' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '取消内容を確認' }));
  const second = await screen.findByRole('alertdialog');
  expect(within(second).getByText(/2026-09-30.*¥50,000/)).toBeInTheDocument();
  fireEvent.click(within(second).getByRole('button', { name: '取り消す' }));
  await waitFor(() => expect(cancel).toHaveBeenCalledTimes(2));
  expect(cancel.mock.calls[1][1]).toBe(3);
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});
it('保証条件の取消は取り消す条件を示し、読み込んだ後は最新の条件を名乗ってその版で送る', async () => {
  allowGuarantee([term(3)]);
  const cancel = jest.mocked(remunerationApi.cancelGuarantee);
  cancel.mockRejectedValueOnce(stale).mockResolvedValue();
  management();
  fireEvent.click(await screen.findByRole('button', { name: '保証条件を取り消す' }));
  const dialog = await screen.findByRole('dialog');
  expect(within(dialog).getByText('2026-09-01')).toBeInTheDocument();
  expect(within(dialog).getByText('日額 ¥10,000')).toBeInTheDocument();
  fireEvent.change(within(dialog).getByLabelText('取消理由'), { target: { value: '誤記' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '取消内容を確認' }));
  fireEvent.click(
    within(await screen.findByRole('alertdialog')).getByRole('button', { name: '取り消す' })
  );

  allowGuarantee([term(5, { state: 'STOPPED', daily_amount: undefined, reason: '休業' })], 6);
  fireEvent.click(await within(dialog).findByRole('button', { name: LOAD_LATEST_LABEL }));
  await waitFor(() => expect(within(dialog).getByText('停止')).toBeInTheDocument());
  expect(within(dialog).queryByText('日額 ¥10,000')).not.toBeInTheDocument();
  fireEvent.change(within(dialog).getByLabelText('取消理由'), { target: { value: '誤記' } });
  fireEvent.click(within(dialog).getByRole('button', { name: '取消内容を確認' }));
  const confirm = await screen.findByRole('alertdialog');
  expect(within(confirm).getByText(/2026-09-01.*停止/)).toBeInTheDocument();
  fireEvent.click(within(confirm).getByRole('button', { name: '取り消す' }));
  await waitFor(() => expect(cancel).toHaveBeenCalledTimes(2));
  expect(cancel.mock.calls[1][1]).toBe(5);
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});
