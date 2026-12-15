import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { AdminMemberDetail, adminMemberApi } from '@/entities/member';
import { useMe } from '@/entities/user';
import type { PermissionCode } from '@/entities/user';
import { notify } from '@/shared/notify';
import { AdminMemberDetailPage } from '../ui/AdminMemberDetailPage';

jest.mock('next/navigation', () => ({
  useParams: () => ({ id: '7' }),
  useRouter: () => ({ push: jest.fn(), replace: jest.fn() }),
}));
jest.mock('@/entities/member', () => ({
  ...jest.requireActual('@/entities/member'),
  adminMemberApi: { get: jest.fn(), pointEntries: jest.fn(), withdraw: jest.fn() },
}));
jest.mock('@/entities/user/model/MeContext', () => ({
  ...jest.requireActual('@/entities/user/model/MeContext'),
  useMe: jest.fn(),
}));
jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const api = jest.mocked(adminMemberApi);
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

const detail = (override: Partial<AdminMemberDetail>): AdminMemberDetail => ({
  id: 7,
  version: 4,
  member_code: '123456789012',
  display_name: '会員 花子',
  email: 'hanako@example.com',
  line_linked: false,
  rank: 'SILVER',
  registered_at: '2026-10-01T10:00:00+09:00',
  balance: 300,
  balances: [{ expires_on: '2026-12-31', points: 100 }, { points: 200 }],
  rank_history: [
    { previous_rank: 'BRONZE', new_rank: 'SILVER', promoted_at: '2026-10-10T10:00:00+09:00' },
  ],
  links: [
    {
      id: 'L1',
      store_id: 1,
      store_name: '本店',
      customer_id: 'C1',
      customer_name: '山田',
      status: 'ACTIVE',
      reason: 'MEMBER_CODE',
      linked_at: '2026-10-05T10:00:00+09:00',
    },
  ],
  other_store_link_count: 2,
  ...override,
});

beforeEach(() => {
  jest.clearAllMocks();
  meWith([]);
  api.get.mockResolvedValue(detail({}));
  api.pointEntries.mockResolvedValue({
    rows: [
      {
        occurred_at: '2026-10-20T10:00:00+09:00',
        entry_type: 'WITHDRAWAL_CLEAR',
        amount: -300,
        reason: '会員退会',
        actor_name: '職員 太郎',
      },
      {
        occurred_at: '2026-10-11T10:00:00+09:00',
        entry_type: 'ORDER_GRANT',
        amount: 300,
        store_name: '本店',
      },
    ],
    page: 0,
    pageCount: 1,
    total: 2,
  });
});

it('身分・期限別残高・ランク履歴・店舗集合内の関連と集合外の件数・明細を表示する', async () => {
  render(<AdminMemberDetailPage />);
  expect(await screen.findByText('会員 花子')).toBeInTheDocument();

  expect(screen.getByText('300 pt')).toBeInTheDocument();
  expect(screen.getByText('2026-12-31')).toBeInTheDocument();
  expect(screen.getByText('期限なし')).toBeInTheDocument();
  expect(screen.getByText('ブロンズ → シルバー')).toBeInTheDocument();
  expect(screen.getByText('本店')).toBeInTheDocument();
  expect(screen.getByText('山田')).toBeInTheDocument();
  expect(screen.getByText('担当外の 2 店舗に関連があります。')).toBeInTheDocument();
  expect(await screen.findByText('退会消去')).toBeInTheDocument();
  expect(screen.getByText('-300')).toBeInTheDocument();
  expect(screen.getByText('職員 太郎')).toBeInTheDocument();
  expect(screen.getByText('会員退会')).toBeInTheDocument();
  expect(screen.getByText('獲得')).toBeInTheDocument();
});

it('メールアドレスの検証は検証済みなら日時、未検証ならそう名乗る', async () => {
  api.get.mockResolvedValue(detail({ email_verified_at: '2026-10-26T10:00:00+09:00' }));
  const { unmount } = render(<AdminMemberDetailPage />);
  await screen.findByText('会員 花子');
  const verified = screen.getByText('メール検証').closest('div')!;
  expect(verified).toHaveTextContent('2026/10/26 10:00:00');
  expect(verified).not.toHaveTextContent('未検証');
  unmount();

  api.get.mockResolvedValue(detail({}));
  render(<AdminMemberDetailPage />);
  await screen.findByText('会員 花子');
  expect(screen.getByText('メール検証').closest('div')).toHaveTextContent('未検証');
});

it('MEMBER_WITHDRAW が無ければ退会操作を出さない', async () => {
  render(<AdminMemberDetailPage />);
  await screen.findByText('会員 花子');

  expect(screen.queryByRole('button', { name: '退会させる' })).not.toBeInTheDocument();
});

it('退会済みは操作の代わりに退会情報（日時・理由・操作者）を読み取り専用で出す', async () => {
  meWith(['MEMBER_WITHDRAW']);
  api.get.mockResolvedValue(
    detail({
      withdrawal: {
        withdrawn_at: '2026-10-20T10:00:00+09:00',
        reason: '本人からの電話依頼',
        by_self: false,
        withdrawn_by_name: '職員 太郎',
      },
      links: [],
      other_store_link_count: 0,
    })
  );
  render(<AdminMemberDetailPage />);
  await screen.findByText('会員 花子');

  expect(screen.getByText('退会情報')).toBeInTheDocument();
  expect(screen.getByText('本人からの電話依頼')).toBeInTheDocument();
  expect(screen.getAllByText('職員 太郎').length).toBeGreaterThan(0);
  expect(screen.queryByRole('button', { name: '退会させる' })).not.toBeInTheDocument();
});

it('MEMBER_WITHDRAW を持つ職員は理由を入力し「退会」と打って初めて実行でき、成功で取り直す', async () => {
  meWith(['MEMBER_WITHDRAW']);
  api.withdraw.mockResolvedValue(undefined);
  render(<AdminMemberDetailPage />);
  await screen.findByText('会員 花子');

  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));
  const execute = await screen.findByRole('button', { name: '退会させる' });
  expect(execute).toBeDisabled();

  fireEvent.change(screen.getByLabelText('退会理由'), { target: { value: '本人からの電話依頼' } });
  fireEvent.change(screen.getByLabelText('確認のため「退会」と入力'), {
    target: { value: '退会' },
  });
  await waitFor(() => expect(screen.getByRole('button', { name: '退会させる' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));

  await waitFor(() =>
    expect(api.withdraw).toHaveBeenCalledWith(7, { reason: '本人からの電話依頼' }, 4)
  );
  await waitFor(() => expect(api.get).toHaveBeenCalledTimes(2));
  expect(notify.success).toHaveBeenCalledWith('会員を退会させました');
});

it('理由が空のまま「退会」と打って押すと入力横に不備を出し、送らない', async () => {
  meWith(['MEMBER_WITHDRAW']);
  render(<AdminMemberDetailPage />);
  await screen.findByText('会員 花子');

  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));
  await screen.findByLabelText('退会理由');
  fireEvent.change(screen.getByLabelText('確認のため「退会」と入力'), {
    target: { value: '退会' },
  });
  await waitFor(() => expect(screen.getByRole('button', { name: '退会させる' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));

  expect(await screen.findByText('退会理由を入力してください')).toBeInTheDocument();
  expect(api.withdraw).not.toHaveBeenCalled();
});

it('退会が成立したら、会員行と一緒に明細も取り直す', async () => {
  meWith(['MEMBER_WITHDRAW']);
  api.withdraw.mockResolvedValue(undefined);
  render(<AdminMemberDetailPage />);
  await screen.findByText('会員 花子');
  await waitFor(() => expect(api.pointEntries).toHaveBeenCalledTimes(1));
  await fillWithdrawal('本人からの電話依頼');

  api.get.mockResolvedValue(
    detail({
      version: 5,
      withdrawal: {
        withdrawn_at: '2026-10-20T10:00:00+09:00',
        reason: '本人からの電話依頼',
        by_self: false,
        withdrawn_by_name: '職員 太郎',
      },
    })
  );
  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));

  await screen.findByText('退会情報');
  await waitFor(() => expect(api.pointEntries).toHaveBeenCalledTimes(2));
});

it('退会の成立ではダイアログを閉じてから詳細を取り直す', async () => {
  meWith(['MEMBER_WITHDRAW']);
  api.withdraw.mockResolvedValue(undefined);
  render(<AdminMemberDetailPage />);
  await screen.findByText('会員 花子');
  await fillWithdrawal('本人からの電話依頼');

  let settle: (value: AdminMemberDetail) => void = () => {};
  api.get.mockReturnValue(new Promise(resolve => (settle = resolve)));
  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));

  try {
    // 取り直しの応答を待たずに閉じる。待つと、送り終えた入力が残って見える
    await waitFor(() => expect(api.get).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.queryByLabelText('退会理由')).not.toBeInTheDocument());
  } finally {
    // 取り直しを残すと、応答が次の試験の途中で届く
    await act(async () => settle(detail({ version: 5 })));
  }
});

const fillWithdrawal = async (reason: string) => {
  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));
  fireEvent.change(await screen.findByLabelText('退会理由'), { target: { value: reason } });
  fireEvent.change(screen.getByLabelText('確認のため「退会」と入力'), {
    target: { value: '退会' },
  });
  await waitFor(() => expect(screen.getByRole('button', { name: '退会させる' })).toBeEnabled());
};

it('版の競合では入力を残して退会を止め、案内から読み込むと新しい版で送り直せる', async () => {
  meWith(['MEMBER_WITHDRAW']);
  api.withdraw
    .mockRejectedValueOnce({ response: { status: 412, data: {} } })
    .mockResolvedValueOnce(undefined);
  render(<AdminMemberDetailPage />);
  await screen.findByText('会員 花子');
  await fillWithdrawal('本人からの電話依頼');

  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));

  const notice = await screen.findByText(/他の操作で更新されたため、操作を止めています/);
  expect(notify.warning).toHaveBeenCalled();
  expect(notify.error).not.toHaveBeenCalled();
  expect(screen.getByLabelText('退会理由')).toHaveValue('本人からの電話依頼');
  expect(screen.getByRole('button', { name: '退会させる' })).toBeDisabled();

  api.get.mockResolvedValue(detail({ version: 5, rank: 'GOLD' }));
  fireEvent.click(
    within(notice.closest('[role="alert"]') as HTMLElement).getByRole('button', {
      name: '入力を破棄して最新の内容を読み込む',
    })
  );
  await waitFor(() => expect(screen.getByRole('button', { name: '退会させる' })).toBeEnabled());
  expect(screen.queryByText(/他の操作で更新されたため/)).not.toBeInTheDocument();
  expect(screen.getByLabelText('退会理由')).toHaveValue('本人からの電話依頼');

  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));
  await waitFor(() =>
    expect(api.withdraw).toHaveBeenLastCalledWith(7, { reason: '本人からの電話依頼' }, 5)
  );
  await waitFor(() => expect(notify.success).toHaveBeenCalledWith('会員を退会させました'));
});

it('競合の後の読み込みに失敗しても、入力を残したまま失敗を名乗って送らせず、再試行の後に新しい版で送れる', async () => {
  meWith(['MEMBER_WITHDRAW']);
  api.withdraw
    .mockRejectedValueOnce({ response: { status: 412, data: {} } })
    .mockResolvedValueOnce(undefined);
  render(<AdminMemberDetailPage />);
  await screen.findByText('会員 花子');
  await fillWithdrawal('本人からの電話依頼');
  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));
  const notice = await screen.findByText(/他の操作で更新されたため、操作を止めています/);

  api.get.mockRejectedValueOnce({ response: { status: 500 } });
  fireEvent.click(
    within(notice.closest('[role="alert"]') as HTMLElement).getByRole('button', {
      name: '入力を破棄して最新の内容を読み込む',
    })
  );

  const dialog = () => screen.getByRole('dialog');
  const failure = await within(dialog()).findByText(
    '会員情報を取得できません。閲覧権限を確認してください。'
  );
  expect(screen.getByLabelText('退会理由')).toHaveValue('本人からの電話依頼');
  expect(screen.getByLabelText('確認のため「退会」と入力')).toHaveValue('退会');
  expect(within(dialog()).getByRole('button', { name: '退会させる' })).toBeDisabled();
  expect(api.withdraw).toHaveBeenCalledTimes(1);

  api.get.mockResolvedValue(detail({ version: 5 }));
  fireEvent.click(
    within(failure.closest('[role="alert"]') as HTMLElement).getByRole('button', {
      name: '再試行',
    })
  );
  await waitFor(() =>
    expect(within(dialog()).getByRole('button', { name: '退会させる' })).toBeEnabled()
  );
  expect(
    screen.queryByText('会員情報を取得できません。閲覧権限を確認してください。')
  ).not.toBeInTheDocument();
  expect(screen.getByLabelText('退会理由')).toHaveValue('本人からの電話依頼');

  fireEvent.click(within(dialog()).getByRole('button', { name: '退会させる' }));
  await waitFor(() =>
    expect(api.withdraw).toHaveBeenLastCalledWith(7, { reason: '本人からの電話依頼' }, 5)
  );
  await waitFor(() => expect(notify.success).toHaveBeenCalledWith('会員を退会させました'));
  // 成立後の取り直しまで待つ。残すと、取り直しの応答が次の試験の途中で届く
  await waitFor(() => expect(api.get).toHaveBeenCalledTimes(4));
});

it.each([412, 409])(
  '%i の後に読み込んだ会員が退会済みなら、ダイアログを閉じて退会情報を見せる',
  async status => {
    meWith(['MEMBER_WITHDRAW']);
    api.withdraw.mockRejectedValue({
      response: { status, data: { error: 'この会員は既に退会しています' } },
    });
    render(<AdminMemberDetailPage />);
    await screen.findByText('会員 花子');
    await fillWithdrawal('本人からの電話依頼');

    fireEvent.click(screen.getByRole('button', { name: '退会させる' }));

    await waitFor(() =>
      expect(notify.warning).toHaveBeenCalledWith('この会員は既に退会しています')
    );
    api.get.mockResolvedValue(
      detail({
        version: 5,
        withdrawal: {
          withdrawn_at: '2026-10-20T10:00:00+09:00',
          reason: '別の職員の受付',
          by_self: false,
          withdrawn_by_name: '職員 次郎',
        },
      })
    );
    fireEvent.click(
      await screen.findByRole('button', { name: '入力を破棄して最新の内容を読み込む' })
    );

    await waitFor(() => expect(screen.queryByLabelText('退会理由')).not.toBeInTheDocument());
    expect(screen.getByText('別の職員の受付')).toBeInTheDocument();
    expect(api.withdraw).toHaveBeenCalledTimes(1);
    expect(notify.error).not.toHaveBeenCalled();
  }
);

it('退会の 423 はサーバの文言を出し、ダイアログを閉じず入力を残して、もう一度押せる', async () => {
  meWith(['MEMBER_WITHDRAW']);
  api.withdraw
    .mockRejectedValueOnce({
      response: {
        status: 423,
        data: { error: '予約申請の確定処理と競合しました。しばらくしてからやり直してください' },
      },
    })
    .mockResolvedValueOnce(undefined);
  render(<AdminMemberDetailPage />);
  await screen.findByText('会員 花子');
  await fillWithdrawal('本人からの電話依頼');

  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));

  await waitFor(() =>
    expect(notify.error).toHaveBeenCalledWith(
      '予約申請の確定処理と競合しました。しばらくしてからやり直してください'
    )
  );
  expect(notify.warning).not.toHaveBeenCalled();
  expect(api.get).toHaveBeenCalledTimes(1);
  expect(screen.getByLabelText('退会理由')).toHaveValue('本人からの電話依頼');
  expect(screen.getByLabelText('確認のため「退会」と入力')).toHaveValue('退会');
  await waitFor(() => expect(screen.getByRole('button', { name: '退会させる' })).toBeEnabled());

  fireEvent.click(screen.getByRole('button', { name: '退会させる' }));
  await waitFor(() => expect(api.withdraw).toHaveBeenCalledTimes(2));
  expect(api.withdraw).toHaveBeenLastCalledWith(7, { reason: '本人からの電話依頼' }, 4);
  await waitFor(() => expect(notify.success).toHaveBeenCalledWith('会員を退会させました'));
});

it('存在しない会員は一覧への導線だけを出す', async () => {
  api.get.mockRejectedValue({ response: { status: 404 } });
  render(<AdminMemberDetailPage />);

  expect(await screen.findByText('会員が見つかりません')).toBeInTheDocument();
  expect(screen.getByRole('link', { name: '一覧に戻る' })).toHaveAttribute(
    'href',
    '/admin/members'
  );
});

it('明細はページ番号で送り、次のページを取り直す', async () => {
  api.pointEntries
    .mockResolvedValueOnce({
      rows: [
        {
          occurred_at: '2026-10-20T10:00:00+09:00',
          entry_type: 'USE',
          amount: -10,
          reason: '一頁目',
        },
      ],
      page: 0,
      pageCount: 2,
      total: 21,
    })
    .mockResolvedValueOnce({
      rows: [
        {
          occurred_at: '2026-10-01T10:00:00+09:00',
          entry_type: 'USE',
          amount: -20,
          reason: '二頁目',
        },
      ],
      page: 1,
      pageCount: 2,
      total: 21,
    });
  render(<AdminMemberDetailPage />);
  expect(await screen.findByText('一頁目')).toBeInTheDocument();
  fireEvent.click(screen.getAllByRole('button', { name: '次へ' })[0]);
  expect(await screen.findByText('二頁目')).toBeInTheDocument();
  expect(api.pointEntries).toHaveBeenLastCalledWith(7, { page: 1, size: 20 });
});
