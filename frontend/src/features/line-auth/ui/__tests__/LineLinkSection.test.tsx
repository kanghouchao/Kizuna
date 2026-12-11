import type { ReactNode } from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { LineLinkSection } from '../LineLinkSection';
import { authApi, lineApi } from '@/entities/user';
import { AppDomainProvider, startLineAuthorization } from '@/shared/lib';
import type { MeResponse } from '@/entities/user';

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

jest.mock('@/entities/user', () => {
  const actual = jest.requireActual('@/entities/user');
  return {
    ...actual,
    lineApi: { ...actual.lineApi, config: jest.fn() },
    authApi: { ...actual.authApi, me: jest.fn() },
  };
});

jest.mock('@/shared/lib', () => {
  const actual = jest.requireActual('@/shared/lib');
  return { ...actual, startLineAuthorization: jest.fn() };
});

const mockedConfig = lineApi.config as jest.Mock;
const mockedMe = authApi.me as jest.Mock;
const mockedStart = startLineAuthorization as jest.Mock;

function meResponse(lineLinked: boolean): MeResponse {
  return {
    email: 'user@kizuna.test',
    display_name: '本人',
    user_type: 'MEMBER',
    permissions: [],
    line_linked: lineLinked,
    email_verified: false,
    version: 0,
  };
}

// jsdom の location.hostname は localhost。アプリドメインと一致させるとアプリの画面として描く
function onHost(appDomain: string) {
  return function Wrapper({ children }: { children: ReactNode }) {
    return <AppDomainProvider appDomain={appDomain}>{children}</AppDomainProvider>;
  };
}

describe('LineLinkSection', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedConfig.mockResolvedValue({ enabled: true, channel_id: 'channel-1' });
  });

  it('未連携なら連携ボタンを表示する', async () => {
    mockedMe.mockResolvedValue(meResponse(false));

    render(<LineLinkSection />, { wrapper: onHost('localhost') });

    expect(await screen.findByRole('button', { name: 'LINEを連携する' })).toBeInTheDocument();
    expect(screen.queryByText('連携済み')).not.toBeInTheDocument();
  });

  it('連携済みなら状態のみ表示し、解除の導線は出さない', async () => {
    mockedMe.mockResolvedValue(meResponse(true));

    render(<LineLinkSection />, { wrapper: onHost('localhost') });

    expect(await screen.findByText('連携済み')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'LINEを連携する' })).not.toBeInTheDocument();
  });

  it('押下で発起主体つきの連携意図の認可を開始する', async () => {
    mockedMe.mockResolvedValue(meResponse(false));
    mockedStart.mockResolvedValue(undefined);

    render(<LineLinkSection />, { wrapper: onHost('localhost') });
    fireEvent.click(await screen.findByRole('button', { name: 'LINEを連携する' }));

    await waitFor(() =>
      expect(mockedStart).toHaveBeenCalledWith('channel-1', {
        intent: 'link',
        subject: 'user@kizuna.test',
        returnTo: 'account-settings',
      })
    );
  });

  it('店舗ドメイン上（アプリドメインと異なるホスト）ではブロックごと描画しない', async () => {
    render(<LineLinkSection />, { wrapper: onHost('app.example') });

    await waitFor(() => expect(mockedConfig).not.toHaveBeenCalled());
    expect(screen.queryByText('LINE連携')).not.toBeInTheDocument();
  });

  it('公開設定が無効ならブロックごと描画しない', async () => {
    mockedConfig.mockResolvedValue({ enabled: false });
    mockedMe.mockResolvedValue(meResponse(false));

    render(<LineLinkSection />, { wrapper: onHost('localhost') });

    await waitFor(() => expect(mockedConfig).toHaveBeenCalled());
    expect(screen.queryByText('LINE連携')).not.toBeInTheDocument();
  });
});
