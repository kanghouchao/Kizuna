import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import Cookies from 'js-cookie';
import LineCallbackPage from '../ui/LineCallbackPage';
import { authApi, lineApi } from '@/entities/user';
import { completeLogin } from '@/features/login';
import { endSession, getSessionUserId } from '@/shared/api';
import { notify } from '@/shared/notify';

const mockPush = jest.fn();
const mockReplace = jest.fn();
jest.mock('next/navigation', () => ({
  useRouter: () => ({ push: mockPush, replace: mockReplace }),
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

jest.mock('@/entities/user', () => {
  const actual = jest.requireActual('@/entities/user');
  return {
    ...actual,
    authApi: { ...actual.authApi, me: jest.fn() },
    lineApi: {
      config: jest.fn(),
      login: jest.fn(),
      register: jest.fn(),
      link: jest.fn(),
    },
  };
});

jest.mock('@/features/login', () => ({
  completeLogin: jest.fn(),
}));

const mockedLineApi = lineApi as jest.Mocked<typeof lineApi>;
const mockedMe = authApi.me as jest.Mock;
const mockedComplete = completeLogin as jest.MockedFunction<typeof completeLogin>;

const STORAGE_KEY = 'kizuna-line-oauth';
const REDIRECT_URI = 'http://localhost/auth/line/callback';

function arriveAt(
  query: string,
  stored?: {
    state: string;
    verifier: string;
    intent: string;
    subject?: string;
    returnTo?: string;
    next?: string;
  }
) {
  if (stored) {
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify(stored));
  }
  window.history.replaceState({}, '', `/auth/line/callback${query}`);
}

describe('LineCallbackPage', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    sessionStorage.clear();
  });

  afterEach(() => {
    endSession('resume-failed');
    Cookies.remove('session-kind');
  });

  describe('ログイン意図', () => {
    it('登録済みならセッションを確立して着地先へ遷移する', async () => {
      arriveAt('?code=auth-code&state=s1', { state: 's1', verifier: 'v1', intent: 'login' });
      mockedLineApi.login.mockResolvedValue({
        registered: true,
        token: 'jwt-token',
        expires_at: Date.now() + 900_000,
        user_id: 7,
        refresh_expires_at: Date.now() + 1_209_600_000,
      });
      mockedComplete.mockResolvedValue({ status: 'ok', path: '/member/' });

      render(<LineCallbackPage />);

      await waitFor(() =>
        expect(mockedLineApi.login).toHaveBeenCalledWith({
          code: 'auth-code',
          redirect_uri: REDIRECT_URI,
          code_verifier: 'v1',
        })
      );
      // 消費済みのコールバック URL を履歴に残さないため replace で遷移する
      await waitFor(() => expect(mockReplace).toHaveBeenCalledWith('/member/'));
      // 保存値は一度きりの消費
      expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    });

    it('未登録なら会員登録の確認段階を同じ画面に表示する', async () => {
      arriveAt('?code=auth-code&state=s1', { state: 's1', verifier: 'v1', intent: 'login' });
      mockedLineApi.login.mockResolvedValue({
        registered: false,
        registration_ticket: 'ticket-1',
        display_name: 'LINE太郎',
      });

      render(<LineCallbackPage />);

      expect(await screen.findByLabelText('表示名')).toHaveValue('LINE太郎');
      expect(screen.getByLabelText('メールアドレス')).toBeInTheDocument();
      expect(mockPush).not.toHaveBeenCalled();
    });

    it('登録は登録チケットと入力値を送り、会員セッションで会員ポータルへ遷移する', async () => {
      arriveAt('?code=auth-code&state=s1', { state: 's1', verifier: 'v1', intent: 'login' });
      mockedLineApi.login.mockResolvedValue({
        registered: false,
        registration_ticket: 'ticket-1',
        display_name: 'LINE太郎',
      });
      mockedLineApi.register.mockResolvedValue({
        token: 'jwt-token',
        expires_at: Date.now() + 900_000,
        user_id: 7,
        refresh_expires_at: Date.now() + 1_209_600_000,
      });

      render(<LineCallbackPage />);

      fireEvent.change(await screen.findByLabelText('メールアドレス'), {
        target: { value: 'member@kizuna.test' },
      });
      fireEvent.click(screen.getByLabelText('利用規約およびプライバシーポリシーに同意します'));
      fireEvent.click(screen.getByRole('button', { name: '登録する' }));

      await waitFor(() =>
        expect(mockedLineApi.register).toHaveBeenCalledWith({
          registration_ticket: 'ticket-1',
          display_name: 'LINE太郎',
          email: 'member@kizuna.test',
        })
      );
      await waitFor(() => expect(mockReplace).toHaveBeenCalledWith('/member/'));
      expect(getSessionUserId()).toBe(7);
      expect(Cookies.get('session-kind')).toBe('member');
    });

    it('伝票の QR から未登録で来ていた場合、登録後は申領画面へ戻ること', async () => {
      // ログイン画面の next と断片は、LINE の往復の間 state と同じ記録に預けてある
      arriveAt('?code=auth-code&state=s1', {
        state: 's1',
        verifier: 'v1',
        intent: 'login',
        next: '/member/receipts#tok3n',
      });
      mockedLineApi.login.mockResolvedValue({
        registered: false,
        registration_ticket: 'ticket-1',
        display_name: 'LINE太郎',
      });
      mockedLineApi.register.mockResolvedValue({
        token: 'jwt-token',
        expires_at: Date.now() + 900_000,
        user_id: 7,
        refresh_expires_at: Date.now() + 1_209_600_000,
      });

      render(<LineCallbackPage />);

      fireEvent.change(await screen.findByLabelText('メールアドレス'), {
        target: { value: 'member@kizuna.test' },
      });
      fireEvent.click(screen.getByLabelText('利用規約およびプライバシーポリシーに同意します'));
      fireEvent.click(screen.getByRole('button', { name: '登録する' }));

      await waitFor(() => expect(mockReplace).toHaveBeenCalledWith('/member/receipts#tok3n'));
    });

    it('登録済みなら、預けた next を着地へ渡す', async () => {
      arriveAt('?code=auth-code&state=s1', {
        state: 's1',
        verifier: 'v1',
        intent: 'login',
        next: '/member/receipts#tok3n',
      });
      const response = {
        registered: true,
        token: 'jwt-token',
        expires_at: Date.now() + 900_000,
        user_id: 7,
        refresh_expires_at: Date.now() + 1_209_600_000,
      };
      mockedLineApi.login.mockResolvedValue(response);
      mockedComplete.mockResolvedValue({ status: 'ok', path: '/member/receipts#tok3n' });

      render(<LineCallbackPage />);

      await waitFor(() => expect(mockReplace).toHaveBeenCalledWith('/member/receipts#tok3n'));
      expect(mockedComplete).toHaveBeenCalledWith(response, '/member/receipts#tok3n');
    });

    const arriveAtRegistration = async () => {
      arriveAt('?code=auth-code&state=s1', { state: 's1', verifier: 'v1', intent: 'login' });
      mockedLineApi.login.mockResolvedValue({
        registered: false,
        registration_ticket: 'ticket-1',
        display_name: 'LINE太郎',
      });
      render(<LineCallbackPage />);
      const email = await screen.findByLabelText('メールアドレス');
      fireEvent.change(email, { target: { value: 'member@kizuna.test' } });
      fireEvent.click(screen.getByLabelText('利用規約およびプライバシーポリシーに同意します'));
      fireEvent.click(screen.getByRole('button', { name: '登録する' }));
      return email;
    };

    it('メールアドレスの重複（409）はその欄に出し、同じチケットで入力を直して送り直させる', async () => {
      const DUPLICATE = 'このメールアドレスは既に登録されています。ログインしてご利用ください';
      mockedLineApi.register.mockRejectedValueOnce({
        response: { status: 409, data: { error: DUPLICATE, details: { email: DUPLICATE } } },
      });

      const email = await arriveAtRegistration();

      await waitFor(() => expect(email).toHaveAccessibleDescription(DUPLICATE));
      expect(email).toHaveAttribute('aria-invalid', 'true');
      expect(email).toHaveValue('member@kizuna.test');
      expect(screen.getByLabelText('表示名')).toHaveValue('LINE太郎');
      await waitFor(() => expect(screen.getByRole('button', { name: '登録する' })).toBeEnabled());
      expect(notify.error).not.toHaveBeenCalled();

      mockedLineApi.register.mockRejectedValueOnce({ response: { status: 500 } });
      fireEvent.change(email, { target: { value: 'other@kizuna.test' } });
      fireEvent.click(screen.getByRole('button', { name: '登録する' }));
      await waitFor(() =>
        expect(mockedLineApi.register).toHaveBeenLastCalledWith({
          registration_ticket: 'ticket-1',
          display_name: 'LINE太郎',
          email: 'other@kizuna.test',
        })
      );
    });

    it('欄を名指さない 409（LINE アカウントが連携済み）はサーバーの文言を案内に出す', async () => {
      const TAKEN = 'この LINE アカウントは既に別の身分と連携済みです';
      mockedLineApi.register.mockRejectedValueOnce({
        response: { status: 409, data: { error: TAKEN } },
      });

      const email = await arriveAtRegistration();

      await waitFor(() => expect(notify.error).toHaveBeenCalledWith(TAKEN));
      expect(email).not.toHaveAttribute('aria-invalid', 'true');
      expect(email).toHaveValue('member@kizuna.test');
    });

    it('同意チェックが無ければ登録を送らない', async () => {
      arriveAt('?code=auth-code&state=s1', { state: 's1', verifier: 'v1', intent: 'login' });
      mockedLineApi.login.mockResolvedValue({
        registered: false,
        registration_ticket: 'ticket-1',
        display_name: 'LINE太郎',
      });

      render(<LineCallbackPage />);

      fireEvent.change(await screen.findByLabelText('メールアドレス'), {
        target: { value: 'member@kizuna.test' },
      });
      fireEvent.click(screen.getByRole('button', { name: '登録する' }));

      expect(await screen.findByText('同意いただける場合のみ登録できます')).toBeInTheDocument();
      expect(mockedLineApi.register).not.toHaveBeenCalled();
    });

    it('着地先の無い利用者種別はエラー表示にする', async () => {
      arriveAt('?code=auth-code&state=s1', { state: 's1', verifier: 'v1', intent: 'login' });
      mockedLineApi.login.mockResolvedValue({
        registered: true,
        token: 'jwt-token',
        expires_at: Date.now() + 900_000,
        user_id: 7,
        refresh_expires_at: Date.now() + 1_209_600_000,
      });
      mockedComplete.mockResolvedValue({ status: 'unsupported' });

      render(<LineCallbackPage />);

      expect(await screen.findByText('この利用者種別のポータルは準備中です')).toBeInTheDocument();
      expect(mockPush).not.toHaveBeenCalled();
    });
  });

  describe('連携意図', () => {
    it('発起主体と現在のログインが一致すれば連携を要求し、アカウント設定へ戻す', async () => {
      arriveAt('?code=auth-code&state=s2', {
        state: 's2',
        verifier: 'v2',
        intent: 'link',
        subject: 'me@kizuna.test',
        returnTo: 'account-settings',
      });
      mockedMe.mockResolvedValue({ email: 'me@kizuna.test' });
      mockedLineApi.link.mockResolvedValue(undefined);

      render(<LineCallbackPage />);

      await waitFor(() =>
        expect(mockedLineApi.link).toHaveBeenCalledWith({
          code: 'auth-code',
          redirect_uri: REDIRECT_URI,
          code_verifier: 'v2',
        })
      );
      await waitFor(() => expect(mockReplace).toHaveBeenCalledWith('/admin/settings/account'));
      expect(mockedLineApi.login).not.toHaveBeenCalled();
    });

    it('外部認可の往復中に別アカウントへ切り替わっていたら連携を送らない', async () => {
      arriveAt('?code=auth-code&state=s2', {
        state: 's2',
        verifier: 'v2',
        intent: 'link',
        subject: 'me@kizuna.test',
        returnTo: 'account-settings',
      });
      mockedMe.mockResolvedValue({ email: 'other@kizuna.test' });

      render(<LineCallbackPage />);

      expect(
        await screen.findByText(
          'LINE連携を開始したアカウントと現在のログインが一致しません。連携を始めた画面からやり直してください'
        )
      ).toBeInTheDocument();
      expect(mockedLineApi.link).not.toHaveBeenCalled();
    });

    it('409 はサーバーの文言を表示し、アカウント設定への戻り導線を示す', async () => {
      arriveAt('?code=auth-code&state=s2', {
        state: 's2',
        verifier: 'v2',
        intent: 'link',
        subject: 'me@kizuna.test',
        returnTo: 'account-settings',
      });
      mockedMe.mockResolvedValue({ email: 'me@kizuna.test' });
      // 「本人が連携済み」と「他の身分が連携済み」はサーバーが文言で区別する
      mockedLineApi.link.mockRejectedValue({
        response: { status: 409, data: { error: 'このアカウントは既に LINE と連携済みです' } },
      });

      render(<LineCallbackPage />);

      expect(
        await screen.findByText('このアカウントは既に LINE と連携済みです')
      ).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'アカウント設定へ戻る' })).toHaveAttribute(
        'href',
        '/admin/settings/account'
      );
      expect(mockReplace).not.toHaveBeenCalled();
    });

    const PORTAL_RETURNS = [
      ['cast-account', '/cast/account/line'],
      ['member-account', '/member/account/line'],
    ] as const;

    it.each(PORTAL_RETURNS)(
      '本人ポータルのLINE連携（%s）から始めた連携は、完了後に %s へ戻す',
      async (returnTo, path) => {
        arriveAt('?code=auth-code&state=s2', {
          state: 's2',
          verifier: 'v2',
          intent: 'link',
          subject: 'me@kizuna.test',
          returnTo,
        });
        mockedMe.mockResolvedValue({ email: 'me@kizuna.test' });
        mockedLineApi.link.mockResolvedValue(undefined);

        render(<LineCallbackPage />);

        await waitFor(() => expect(mockReplace).toHaveBeenCalledWith(path));
      }
    );

    it.each(PORTAL_RETURNS)(
      '本人ポータルのLINE連携（%s）から始めた連携の失敗は、%s への戻り導線を示す',
      async (returnTo, path) => {
        arriveAt('?error=access_denied&state=s2', {
          state: 's2',
          verifier: 'v2',
          intent: 'link',
          subject: 'me@kizuna.test',
          returnTo,
        });

        render(<LineCallbackPage />);

        expect(await screen.findByRole('link', { name: 'LINE連携へ戻る' })).toHaveAttribute(
          'href',
          path
        );
      }
    );

    it('戻り先の無い連携の保存値は改竄とみなし、連携を送らない', async () => {
      arriveAt('?code=auth-code&state=s2', {
        state: 's2',
        verifier: 'v2',
        intent: 'link',
        subject: 'me@kizuna.test',
        returnTo: 'https://evil.example',
      });

      render(<LineCallbackPage />);

      expect(
        await screen.findByText(
          '認証を確認できませんでした。お手数ですが最初からやり直してください'
        )
      ).toBeInTheDocument();
      expect(mockedLineApi.link).not.toHaveBeenCalled();
      expect(mockReplace).not.toHaveBeenCalled();
    });
  });

  describe('異常系', () => {
    it('state が食い違う場合はエラー表示にし、引き換えを試みない', async () => {
      arriveAt('?code=auth-code&state=別のstate', {
        state: 's1',
        verifier: 'v1',
        intent: 'login',
      });

      render(<LineCallbackPage />);

      expect(
        await screen.findByText(
          '認証を確認できませんでした。お手数ですが最初からやり直してください'
        )
      ).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'ログイン画面へ戻る' })).toHaveAttribute(
        'href',
        '/auth/login'
      );
      expect(mockedLineApi.login).not.toHaveBeenCalled();
    });

    // 伝票の QR から来た利用者が LINE で失敗しても、ログインからやり直せば申領画面へ戻れるようにする
    it('LINE 側で拒否された場合、ログインへ戻るリンクは預けた next と断片を引き継ぐ', async () => {
      arriveAt('?error=access_denied&state=s1', {
        state: 's1',
        verifier: 'v1',
        intent: 'login',
        next: '/member/receipts#tok3n',
      });

      render(<LineCallbackPage />);

      expect(await screen.findByRole('link', { name: 'ログイン画面へ戻る' })).toHaveAttribute(
        'href',
        '/auth/login?next=%2Fmember%2Freceipts#tok3n'
      );
    });

    it('引き換えが失敗した場合も、ログインへ戻るリンクは預けた next と断片を引き継ぐ', async () => {
      arriveAt('?code=auth-code&state=s1', {
        state: 's1',
        verifier: 'v1',
        intent: 'login',
        next: '/member/receipts#tok3n',
      });
      mockedLineApi.login.mockRejectedValue(new Error('network'));

      render(<LineCallbackPage />);

      expect(await screen.findByRole('link', { name: 'ログイン画面へ戻る' })).toHaveAttribute(
        'href',
        '/auth/login?next=%2Fmember%2Freceipts#tok3n'
      );
    });

    it('保存が無い場合（別タブでの開始など）もエラー表示にする', async () => {
      arriveAt('?code=auth-code&state=s1');

      render(<LineCallbackPage />);

      expect(
        await screen.findByText(
          '認証を確認できませんでした。お手数ですが最初からやり直してください'
        )
      ).toBeInTheDocument();
      expect(mockedLineApi.login).not.toHaveBeenCalled();
    });

    it('LINE 側のエラー（利用者による中止）はエラー表示にする', async () => {
      arriveAt('?error=access_denied&error_description=User+denied&state=s1', {
        state: 's1',
        verifier: 'v1',
        intent: 'login',
      });

      render(<LineCallbackPage />);

      expect(await screen.findByText('LINEでの認証が完了しませんでした')).toBeInTheDocument();
      expect(mockedLineApi.login).not.toHaveBeenCalled();
    });

    it('引き換えの失敗はサーバーの文言を表示する', async () => {
      arriveAt('?code=auth-code&state=s1', { state: 's1', verifier: 'v1', intent: 'login' });
      mockedLineApi.login.mockRejectedValue({
        response: { data: { error: '認可コードが無効です' } },
      });

      render(<LineCallbackPage />);

      expect(await screen.findByText('認可コードが無効です')).toBeInTheDocument();
    });
  });
});
