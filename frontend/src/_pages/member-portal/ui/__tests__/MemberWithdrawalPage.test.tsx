import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemberWithdrawalPage } from '../MemberWithdrawalPage';
import { memberApi } from '@/entities/member';
import { notify } from '@/shared/notify';

jest.mock('@/entities/member', () => ({
  memberApi: { withdraw: jest.fn(), home: jest.fn() },
}));

const mockLogout = jest.fn();
jest.mock('@/entities/user', () => ({
  useAuth: () => ({ logout: mockLogout }),
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedWithdraw = memberApi.withdraw as jest.Mock;
const mockedHome = memberApi.home as jest.Mock;
const home = (version: number) => ({
  member_code: '123456789012',
  display_name: '会員 花子',
  version,
});

const submitButton = () => screen.getByRole('button', { name: '退会する' });
const understood = () => screen.getByRole('checkbox', { name: '上記の内容を理解しました' });
const acknowledge = () => fireEvent.click(understood());
const typeReason = (value: string) =>
  fireEvent.change(screen.getByLabelText('退会理由'), { target: { value } });

describe('MemberWithdrawalPage', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedHome.mockResolvedValue(home(3));
  });

  it('開いた時点で本人を取得する（未ログインを 401 でログインへ送る入口）', async () => {
    // 退会の送信（POST）は未ログインだと CSRF の 403 で止まり、401 のログイン導線へ届かない
    render(<MemberWithdrawalPage />);

    expect(memberApi.home).toHaveBeenCalledTimes(1);
    await act(async () => mockedHome.mock.results[0].value);
  });

  it('送る版を読み終えるまで、印を付けても実行ボタンを開かない', async () => {
    let settle: (value: unknown) => void = () => {};
    mockedHome.mockReturnValue(new Promise(resolve => (settle = resolve)));
    render(<MemberWithdrawalPage />);
    acknowledge();

    expect(submitButton()).toBeDisabled();
    await act(async () => settle(home(3)));
    expect(submitButton()).toBeEnabled();
  });

  it('本人を読めなければ手続きの代わりに失敗を名乗り、再試行で読み直す', async () => {
    mockedHome.mockRejectedValueOnce({ response: { status: 500 } });
    render(<MemberWithdrawalPage />);

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('会員情報を取得できませんでした')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '退会する' })).not.toBeInTheDocument();

    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));
    expect(await screen.findByRole('button', { name: '退会する' })).toBeInTheDocument();
    expect(mockedHome).toHaveBeenCalledTimes(2);
  });

  it('退会で起きることを説明し、「理解しました」に印を付けるまで実行ボタンを開かない', async () => {
    render(<MemberWithdrawalPage />);

    expect(screen.getByRole('heading', { name: '退会すると', level: 2 })).toBeInTheDocument();
    expect(screen.getByText(/ポイントはすべて消去され/)).toBeInTheDocument();
    expect(screen.getByText(/新しい会員として始まります/)).toBeInTheDocument();
    await act(async () => mockedHome.mock.results[0].value);
    expect(understood()).not.toBeChecked();
    expect(submitButton()).toBeDisabled();

    acknowledge();
    expect(understood()).toBeChecked();
    expect(submitButton()).toBeEnabled();

    acknowledge();
    expect(submitButton()).toBeDisabled();
  });

  it('理由が空なら送信せず、入力横に文言を出す', async () => {
    render(<MemberWithdrawalPage />);
    acknowledge();
    await waitFor(() => expect(submitButton()).toBeEnabled());

    fireEvent.click(submitButton());

    expect(await screen.findByText('退会理由を入力してください')).toBeInTheDocument();
    expect(mockedWithdraw).not.toHaveBeenCalled();
    expect(mockLogout).not.toHaveBeenCalled();
  });

  it('成功したら理由と読んだ会員行の版を送り、通知は出さずに理由コード付きでログアウトする', async () => {
    mockedWithdraw.mockResolvedValue(undefined);
    let stay: () => void = () => {};
    mockLogout.mockReturnValue(new Promise<boolean>(resolve => (stay = () => resolve(false))));
    render(<MemberWithdrawalPage />);
    typeReason('引っ越しのため');
    acknowledge();
    await waitFor(() => expect(submitButton()).toBeEnabled());

    fireEvent.click(submitButton());

    await waitFor(() => expect(mockLogout).toHaveBeenCalledWith('member-withdrawn'));
    expect(mockedWithdraw).toHaveBeenCalledWith({ reason: '引っ越しのため' }, 3);
    expect(notify.success).not.toHaveBeenCalled();
    // ログアウトの遷移中は再び押せない
    expect(screen.getByRole('button', { name: '手続き中...' })).toBeDisabled();
    // ログアウトに失敗して画面が残っても、成立した退会を送り直させない。書き込みが終わるのを待ってから確かめる
    await act(async () => {
      stay();
      await new Promise(resolve => setTimeout(resolve, 0));
    });
    expect(screen.getByRole('button', { name: '手続き中...' })).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: '手続き中...' }));
    expect(mockedWithdraw).toHaveBeenCalledTimes(1);
  });

  it('応答の前に画面を離れても、退会が成立したらログアウトする', async () => {
    let respond: () => void = () => {};
    mockedWithdraw.mockReturnValue(new Promise<void>(resolve => (respond = resolve)));
    mockLogout.mockResolvedValue(undefined);
    const { unmount } = render(<MemberWithdrawalPage />);
    typeReason('引っ越しのため');
    acknowledge();
    await waitFor(() => expect(submitButton()).toBeEnabled());
    fireEvent.click(submitButton());
    await waitFor(() => expect(mockedWithdraw).toHaveBeenCalledTimes(1));

    unmount();
    await act(async () => respond());

    await waitFor(() => expect(mockLogout).toHaveBeenCalledWith('member-withdrawn'));
  });

  it.each([412, 409])(
    '%i では入力を残して退会を止め、案内から読み込むと新しい版で送り直せる',
    async status => {
      mockedWithdraw
        .mockRejectedValueOnce({ response: { status, data: {} } })
        .mockResolvedValueOnce(undefined);
      mockLogout.mockResolvedValue(undefined);
      render(<MemberWithdrawalPage />);
      typeReason('やめる');
      acknowledge();
      await waitFor(() => expect(submitButton()).toBeEnabled());

      fireEvent.click(submitButton());

      const notice = await screen.findByText(/他の操作で更新されたため、操作を止めています/);
      expect(notify.warning).toHaveBeenCalled();
      expect(mockLogout).not.toHaveBeenCalled();
      expect(screen.getByLabelText('退会理由')).toHaveValue('やめる');
      expect(submitButton()).toBeDisabled();

      mockedHome.mockResolvedValue(home(4));
      fireEvent.click(
        within(notice.closest('[role="alert"]') as HTMLElement).getByRole('button', {
          name: '入力を破棄して最新の内容を読み込む',
        })
      );
      await waitFor(() => expect(submitButton()).toBeEnabled());
      expect(screen.getByLabelText('退会理由')).toHaveValue('やめる');

      fireEvent.click(submitButton());
      await waitFor(() => expect(mockedWithdraw).toHaveBeenLastCalledWith({ reason: 'やめる' }, 4));
      await waitFor(() => expect(mockLogout).toHaveBeenCalledWith('member-withdrawn'));
    }
  );

  it('競合の後の読み込みに失敗しても、入力を見せたまま失敗を名乗り、再試行の後に送り直せる', async () => {
    mockedWithdraw
      .mockRejectedValueOnce({ response: { status: 412, data: {} } })
      .mockResolvedValueOnce(undefined);
    mockLogout.mockResolvedValue(undefined);
    render(<MemberWithdrawalPage />);
    typeReason('やめる');
    acknowledge();
    await waitFor(() => expect(submitButton()).toBeEnabled());
    fireEvent.click(submitButton());
    const notice = await screen.findByText(/他の操作で更新されたため、操作を止めています/);

    mockedHome.mockRejectedValueOnce({ response: { status: 500 } });
    fireEvent.click(
      within(notice.closest('[role="alert"]') as HTMLElement).getByRole('button', {
        name: '入力を破棄して最新の内容を読み込む',
      })
    );

    const region = await screen.findByText('会員情報を取得できませんでした');
    expect(screen.getByLabelText('退会理由')).toHaveValue('やめる');
    expect(understood()).toBeChecked();
    expect(submitButton()).toBeDisabled();

    mockedHome.mockResolvedValue(home(4));
    fireEvent.click(
      within(region.closest('[role="alert"]') as HTMLElement).getByRole('button', {
        name: '再試行',
      })
    );
    await waitFor(() => expect(submitButton()).toBeEnabled());
    expect(screen.queryByText('会員情報を取得できませんでした')).not.toBeInTheDocument();
    expect(screen.getByLabelText('退会理由')).toHaveValue('やめる');
    fireEvent.click(submitButton());
    await waitFor(() => expect(mockedWithdraw).toHaveBeenLastCalledWith({ reason: 'やめる' }, 4));
    await waitFor(() => expect(mockLogout).toHaveBeenCalledWith('member-withdrawn'));
  });

  it.each([[423, '予約申請の確定処理と競合しました。しばらくしてからやり直してください']])(
    '%i で失敗したらサーバの文言で知らせ、ログアウトせず画面に入力を残して、もう一度押せる',
    async (status, message) => {
      mockedWithdraw.mockRejectedValue({ response: { status, data: { error: message } } });
      render(<MemberWithdrawalPage />);
      typeReason('やめる');
      acknowledge();
      await waitFor(() => expect(submitButton()).toBeEnabled());

      fireEvent.click(submitButton());

      await waitFor(() => expect(notify.error).toHaveBeenCalledWith(message));
      expect(mockLogout).not.toHaveBeenCalled();
      expect(screen.getByLabelText('退会理由')).toHaveValue('やめる');
      await waitFor(() => expect(submitButton()).toBeEnabled());
    }
  );
});
