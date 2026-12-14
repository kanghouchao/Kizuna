import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { notify } from '@/shared/notify';
import { StoreProfileResponse, storeProfileApi } from '@/entities/store-profile';
import { useStoreContext } from '@/entities/user';
import StoreProfilePage from '../ui/ProfilePage';

jest.mock('@/entities/store-profile', () => ({
  storeProfileApi: { get: jest.fn(), update: jest.fn(), activate: jest.fn() },
}));

jest.mock('@/entities/user', () => ({
  useStoreContext: jest.fn(),
  useSpentStoreVersion: () => ({ spent: false, markVersionSpent: jest.fn() }),
}));

jest.mock('../ui/StoreProfileForm', () => {
  const React = require('react');
  return {
    // 実体は設定を取得できたときだけ描かれる。mock はマーカーと、受け取った値で送る保存ボタンだけ出す。
    StoreProfileForm: ({
      initialData,
      onSubmit,
      busy,
      locked,
    }: {
      initialData: { description?: string };
      onSubmit: (data: { description?: string }) => Promise<void>;
      busy: boolean;
      locked?: boolean;
    }) =>
      React.createElement(
        'div',
        null,
        '店舗情報フォーム',
        React.createElement('p', null, `紹介文:${initialData.description ?? ''}`),
        React.createElement(
          'button',
          {
            type: 'button',
            disabled: busy || locked,
            onClick: () => void onSubmit({ description: '新しい紹介文' }),
          },
          '設定を保存する'
        )
      ),
  };
});

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedApi = storeProfileApi as jest.Mocked<typeof storeProfileApi>;
const mockedUseStoreContext = useStoreContext as jest.MockedFunction<typeof useStoreContext>;
const mockReloadStores = jest.fn();

function withCurrentStatus(status: 'PREPARING' | 'ACTIVE', version = 0) {
  const store = { id: 1, name: '本店', status, version };
  mockedUseStoreContext.mockReturnValue({
    stores: [store],
    currentStoreId: '1',
    currentStore: store,
    loadFailed: false,
    reload: mockReloadStores,
  });
}

beforeEach(() => withCurrentStatus('ACTIVE'));

const profile = { id: '1', template_key: 'default', version: 0 } as StoreProfileResponse;

describe('店舗情報ページの取得失敗', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('取得に失敗したらフォームを描かず、区画が失敗を名乗って再試行できること', async () => {
    mockedApi.get.mockRejectedValueOnce(new Error('boom'));

    render(<StoreProfilePage />);

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('店舗情報の取得に失敗しました')).toBeInTheDocument();
    // 取れなかった設定でフォームを描くと、保存がその古い値を本当にしてしまう
    expect(screen.queryByText('店舗情報フォーム')).not.toBeInTheDocument();
    expect(notify.error).not.toHaveBeenCalled();

    mockedApi.get.mockResolvedValue(profile);
    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));

    expect(await screen.findByText('店舗情報フォーム')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(mockedApi.get).toHaveBeenCalledTimes(2);
  });

  it('応答が空でも白紙にせず、区画が失敗を名乗って再試行できること', async () => {
    // 例外にならない空応答（204 や本文なし）でも描くものは無い。白紙で返すと、失敗の告知も
    // 再試行の導線も同時に消える
    mockedApi.get.mockResolvedValueOnce(undefined as unknown as StoreProfileResponse);

    render(<StoreProfilePage />);

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('店舗情報の取得に失敗しました')).toBeInTheDocument();
    expect(screen.queryByText('店舗情報フォーム')).not.toBeInTheDocument();

    mockedApi.get.mockResolvedValue(profile);
    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));

    expect(await screen.findByText('店舗情報フォーム')).toBeInTheDocument();
  });

  it('二度目の失敗でも読み込み中を経由し、区画が mount し直されること', async () => {
    mockedApi.get.mockRejectedValueOnce(new Error('boom'));

    render(<StoreProfilePage />);
    const region = await screen.findByRole('alert');

    // 2 回目の解決を保留し、押した直後の姿を観測する
    let failSecond = (): void => {};
    mockedApi.get.mockReturnValueOnce(
      new Promise((_, reject) => {
        failSecond = () => reject(new Error('boom again'));
      })
    );
    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));

    // 読み込み中を経由するので、この時点で区画は一度消えている。消えないまま二度目の失敗を
    // 迎えると role="alert" が再発火せず、読み上げ利用者には何も届かない
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();

    await act(async () => {
      failSecond();
    });
    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });
});

describe('店舗の稼働状態', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedApi.get.mockResolvedValue(profile);
  });

  const statusRegion = async () => screen.findByRole('region', { name: '稼働状態' });

  it('稼働中の店舗は稼働中と出し、状態を変える操作を持たない', async () => {
    withCurrentStatus('ACTIVE');

    render(<StoreProfilePage />);
    const region = await statusRegion();

    expect(within(region).getByText('稼働中')).toBeInTheDocument();
    expect(within(region).queryByRole('button')).not.toBeInTheDocument();
  });

  it('準備中の店舗は確認を経て、現在店舗の版で稼働中にし、店舗コンテキストを取り直す', async () => {
    withCurrentStatus('PREPARING', 4);
    mockedApi.activate.mockResolvedValue(undefined);
    mockReloadStores.mockResolvedValue(undefined);

    render(<StoreProfilePage />);
    const region = await statusRegion();
    expect(within(region).getByText('準備中')).toBeInTheDocument();

    fireEvent.click(within(region).getByRole('button', { name: '稼働中にする' }));
    // 確認前には送らない
    expect(mockedApi.activate).not.toHaveBeenCalled();
    const dialog = await screen.findByRole('alertdialog');
    fireEvent.click(within(dialog).getByRole('button', { name: '稼働中にする' }));

    await waitFor(() => expect(notify.success).toHaveBeenCalledWith('店舗を稼働中にしました'));
    expect(mockedApi.activate).toHaveBeenCalledWith(4);
    expect(mockReloadStores).toHaveBeenCalledTimes(1);
  });

  it('店舗コンテキストに稼働中が届くまで、成立した稼働を送り直させない', async () => {
    withCurrentStatus('PREPARING', 4);
    mockedApi.activate.mockResolvedValue(undefined);
    let arrive!: () => void;
    mockReloadStores.mockReturnValue(new Promise<void>(resolve => (arrive = resolve)));

    render(<StoreProfilePage />);
    const region = await statusRegion();
    fireEvent.click(within(region).getByRole('button', { name: '稼働中にする' }));
    const dialog = await screen.findByRole('alertdialog');
    fireEvent.click(within(dialog).getByRole('button', { name: '稼働中にする' }));

    await waitFor(() => expect(mockReloadStores).toHaveBeenCalledTimes(1));
    expect(within(region).getByRole('button', { name: '稼働中にする' })).toBeDisabled();
    expect(notify.success).not.toHaveBeenCalled();

    await act(async () => arrive());
    await waitFor(() => expect(notify.success).toHaveBeenCalledWith('店舗を稼働中にしました'));
  });

  // 412 は表示中の店舗の版が古い合図。取り直しが新しい版を届けてから押し直せ、同じ 412 を繰り返さない
  it('稼働の 412 は店舗コンテキストを取り直し、取り直した版で稼働し直せる', async () => {
    withCurrentStatus('PREPARING', 4);
    mockedApi.activate
      .mockRejectedValueOnce({ response: { status: 412, data: {} } })
      .mockResolvedValueOnce(undefined);
    mockReloadStores.mockImplementation(async () => {
      withCurrentStatus('PREPARING', 5);
    });

    const { rerender } = render(<StoreProfilePage />);
    const region = await statusRegion();
    fireEvent.click(within(region).getByRole('button', { name: '稼働中にする' }));
    fireEvent.click(
      within(await screen.findByRole('alertdialog')).getByRole('button', { name: '稼働中にする' })
    );

    await waitFor(() => expect(mockReloadStores).toHaveBeenCalledTimes(1));
    rerender(<StoreProfilePage />);
    await waitFor(() =>
      expect(within(region).getByRole('button', { name: '稼働中にする' })).toBeEnabled()
    );

    fireEvent.click(within(region).getByRole('button', { name: '稼働中にする' }));
    fireEvent.click(
      within(await screen.findByRole('alertdialog')).getByRole('button', { name: '稼働中にする' })
    );
    await waitFor(() => expect(mockedApi.activate).toHaveBeenCalledTimes(2));
    expect(mockedApi.activate).toHaveBeenNthCalledWith(1, 4);
    expect(mockedApi.activate).toHaveBeenNthCalledWith(2, 5);
  });

  it('応答の前に画面を離れても、稼働中にできたら店舗コンテキストを取り直す', async () => {
    withCurrentStatus('PREPARING');
    let respond!: () => void;
    mockedApi.activate.mockReturnValue(new Promise<void>(resolve => (respond = resolve)));

    const { unmount } = render(<StoreProfilePage />);
    fireEvent.click(within(await statusRegion()).getByRole('button', { name: '稼働中にする' }));
    const dialog = await screen.findByRole('alertdialog');
    fireEvent.click(within(dialog).getByRole('button', { name: '稼働中にする' }));
    await waitFor(() => expect(mockedApi.activate).toHaveBeenCalledTimes(1));

    unmount();
    respond();

    await waitFor(() => expect(mockReloadStores).toHaveBeenCalledTimes(1));
  });

  it('確認を取り消せば送らない', async () => {
    withCurrentStatus('PREPARING');

    render(<StoreProfilePage />);
    fireEvent.click(within(await statusRegion()).getByRole('button', { name: '稼働中にする' }));
    const dialog = await screen.findByRole('alertdialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'キャンセル' }));

    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
    expect(mockedApi.activate).not.toHaveBeenCalled();
  });

  it('失敗したら失敗を告げ、店舗コンテキストは取り直さない', async () => {
    withCurrentStatus('PREPARING');
    mockedApi.activate.mockRejectedValue(new Error('boom'));

    render(<StoreProfilePage />);
    fireEvent.click(within(await statusRegion()).getByRole('button', { name: '稼働中にする' }));
    const dialog = await screen.findByRole('alertdialog');
    fireEvent.click(within(dialog).getByRole('button', { name: '稼働中にする' }));

    await waitFor(() => expect(notify.error).toHaveBeenCalledWith('稼働状態の変更に失敗しました'));
    expect(mockReloadStores).not.toHaveBeenCalled();
    expect(notify.success).not.toHaveBeenCalled();
  });
});

describe('店舗情報の保存', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    withCurrentStatus('ACTIVE');
  });

  it('保存は取得した版で送り、次の保存は応答の版で送る', async () => {
    mockedApi.get.mockResolvedValue({ ...profile, version: 2 });
    mockedApi.update
      .mockResolvedValueOnce({ ...profile, description: '新しい紹介文', version: 3 })
      .mockResolvedValueOnce({ ...profile, description: '新しい紹介文', version: 3 });

    render(<StoreProfilePage />);
    fireEvent.click(await screen.findByRole('button', { name: '設定を保存する' }));
    expect(await screen.findByText('紹介文:新しい紹介文')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '設定を保存する' }));

    await waitFor(() => expect(mockedApi.update).toHaveBeenCalledTimes(2));
    expect(mockedApi.update).toHaveBeenNthCalledWith(1, { description: '新しい紹介文' }, 2);
    expect(mockedApi.update).toHaveBeenNthCalledWith(2, { description: '新しい紹介文' }, 3);
    expect(mockedApi.get).toHaveBeenCalledTimes(1);
  });

  it('保存の 412 は止めて案内を出し、読み込み後は取り直した版で保存する', async () => {
    mockedApi.get.mockResolvedValue({ ...profile, version: 2 });
    mockedApi.update
      .mockRejectedValueOnce({ response: { status: 412, data: {} } })
      .mockResolvedValueOnce({ ...profile, version: 6 });

    render(<StoreProfilePage />);
    fireEvent.click(await screen.findByRole('button', { name: '設定を保存する' }));

    const banner = await screen.findByRole('alert');
    expect(notify.warning).toHaveBeenCalled();
    expect(screen.getByRole('button', { name: '設定を保存する' })).toBeDisabled();
    expect(mockedApi.get).toHaveBeenCalledTimes(1);

    mockedApi.get.mockResolvedValue({ ...profile, description: '他人の変更', version: 5 });
    fireEvent.click(
      within(banner).getByRole('button', { name: '入力を破棄して最新の内容を読み込む' })
    );
    expect(await screen.findByText('紹介文:他人の変更')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '設定を保存する' }));
    await waitFor(() => expect(mockedApi.update).toHaveBeenCalledTimes(2));
    expect(mockedApi.update).toHaveBeenLastCalledWith({ description: '新しい紹介文' }, 5);
  });
});
