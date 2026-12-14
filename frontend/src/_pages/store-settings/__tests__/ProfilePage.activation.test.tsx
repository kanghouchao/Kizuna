import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { StoreProfileResponse, storeProfileApi } from '@/entities/store-profile';
import { StoreContextProvider } from '@/entities/user';
import { authApi } from '@/entities/user/api/auth';
import type { AuthorizedStore } from '@/entities/user';
import { notify } from '@/shared/notify';
import StoreProfilePage from '../ui/ProfilePage';

// 店舗コンテキストは実物を使う。取り直しの失敗で直前の一覧が残る契約ごと、稼働の止め方を確かめる
jest.mock('@/entities/user/api/auth', () => ({ authApi: { stores: jest.fn() } }));
jest.mock('next/navigation', () => ({ usePathname: () => '/store/1/settings/profile' }));

jest.mock('@/entities/store-profile', () => ({
  storeProfileApi: { get: jest.fn(), update: jest.fn(), activate: jest.fn() },
}));

jest.mock('../ui/StoreProfileForm', () => ({ StoreProfileForm: () => null }));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedStores = authApi.stores as jest.MockedFunction<typeof authApi.stores>;
const mockedApi = storeProfileApi as jest.Mocked<typeof storeProfileApi>;

const store = (status: AuthorizedStore['status'], version: number): AuthorizedStore => ({
  id: 1,
  name: '本店',
  status,
  version,
});

const profile = { id: '1', template_key: 'default', version: 0 } as StoreProfileResponse;

const renderPage = () =>
  render(
    <StoreContextProvider>
      <StoreProfilePage />
    </StoreContextProvider>
  );

const statusRegion = () => screen.findByRole('region', { name: '稼働状態' });

const activateFrom = async (region: HTMLElement) => {
  fireEvent.click(within(region).getByRole('button', { name: '稼働中にする' }));
  fireEvent.click(
    within(await screen.findByRole('alertdialog')).getByRole('button', { name: '稼働中にする' })
  );
};

describe('店舗の稼働と店舗コンテキストの取り直しの失敗', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    jest.spyOn(console, 'error').mockImplementation(() => {});
    mockedApi.get.mockResolvedValue(profile);
  });

  afterEach(() => {
    jest.restoreAllMocks();
  });

  it('412 の後の取り直しが失敗したら稼働を止めたまま再試行を出し、届いた版で送り直す', async () => {
    mockedStores
      .mockResolvedValueOnce([store('PREPARING', 4)])
      .mockRejectedValueOnce(new Error('network'))
      .mockResolvedValueOnce([store('PREPARING', 5)]);
    mockedApi.activate
      .mockRejectedValueOnce({ response: { status: 412, data: {} } })
      .mockResolvedValueOnce(undefined);

    renderPage();
    const region = await statusRegion();
    await activateFrom(region);

    // 取り直しが失敗しても、古い版のまま押し直せる姿へ戻らない
    const failure = await within(region).findByRole('alert');
    expect(within(failure).getByText('店舗の稼働状態の取得に失敗しました')).toBeInTheDocument();
    expect(within(region).getByRole('button', { name: '稼働中にする' })).toBeDisabled();
    expect(mockedStores).toHaveBeenCalledTimes(2);

    fireEvent.click(within(failure).getByRole('button', { name: '再試行' }));

    await waitFor(() =>
      expect(within(region).getByRole('button', { name: '稼働中にする' })).toBeEnabled()
    );
    expect(within(region).queryByRole('alert')).not.toBeInTheDocument();
    await activateFrom(region);

    await waitFor(() => expect(mockedApi.activate).toHaveBeenCalledTimes(2));
    expect(mockedApi.activate).toHaveBeenNthCalledWith(1, 4);
    expect(mockedApi.activate).toHaveBeenNthCalledWith(2, 5);
  });

  it('稼働の後の取り直しが失敗しても、成立した稼働を古い状態のまま送り直させない', async () => {
    mockedStores
      .mockResolvedValueOnce([store('PREPARING', 4)])
      .mockRejectedValueOnce(new Error('network'));
    mockedApi.activate.mockResolvedValue(undefined);

    renderPage();
    const region = await statusRegion();
    await activateFrom(region);

    await waitFor(() => expect(notify.success).toHaveBeenCalledWith('店舗を稼働中にしました'));
    const failure = await within(region).findByRole('alert');
    expect(within(region).getByRole('button', { name: '稼働中にする' })).toBeDisabled();

    // 再試行の取得中も止めたまま。稼働中が届くとボタンは消える
    let arrive!: () => void;
    mockedStores.mockReturnValueOnce(
      new Promise(resolve => (arrive = () => resolve([store('ACTIVE', 5)])))
    );
    fireEvent.click(within(failure).getByRole('button', { name: '再試行' }));
    expect(within(region).getByRole('button', { name: '稼働中にする' })).toBeDisabled();

    await act(async () => arrive());
    await waitFor(() =>
      expect(within(region).queryByRole('button', { name: '稼働中にする' })).not.toBeInTheDocument()
    );
    expect(within(region).getByText('稼働中')).toBeInTheDocument();
    expect(mockedApi.activate).toHaveBeenCalledTimes(1);
  });
});
