import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import Cookies from 'js-cookie';
import { notify } from '@/shared/notify';
import { MemberRegisterForm } from '../MemberRegisterForm';
import { memberApi } from '@/entities/member';
import { authApi } from '@/entities/user';
import { endSession, getSessionUserId } from '@/shared/api';

const mockPush = jest.fn();
jest.mock('next/navigation', () => ({ useRouter: () => ({ push: mockPush }) }));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

jest.mock('@/entities/member', () => ({
  memberApi: { register: jest.fn() },
}));

jest.mock('@/entities/user', () => {
  const actual = jest.requireActual('@/entities/user');
  return {
    ...actual,
    authApi: {
      ...actual.authApi,
      login: jest.fn(),
    },
  };
});

const mockedRegister = memberApi.register as jest.Mock;
const mockedLogin = authApi.login as jest.Mock;
const mockedNotifyError = notify.error as jest.Mock;
const mockedNotifySuccess = notify.success as jest.Mock;

async function submitForm() {
  render(<MemberRegisterForm />);
  fireEvent.change(screen.getByLabelText('メールアドレス'), {
    target: { value: 'member@example.com' },
  });
  fireEvent.change(screen.getByLabelText('パスワード'), { target: { value: 'password1234' } });
  fireEvent.change(screen.getByLabelText('表示名'), { target: { value: '会員花子' } });
  fireEvent.click(screen.getByRole('button', { name: '登録する' }));
}

describe('MemberRegisterForm', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  afterEach(() => {
    endSession('resume-failed');
    Cookies.remove('session-kind');
    window.history.pushState({}, '', '/');
  });

  it('登録成功後にそのままログインし、member セッションで /member/ へ遷移する', async () => {
    mockedRegister.mockResolvedValue({ member_code: '123456789012' });
    mockedLogin.mockResolvedValue({
      token: 'jwt-token',
      expires_at: Date.now() + 900_000,
      user_id: 7,
      refresh_expires_at: Date.now() + 1_209_600_000,
    });

    await submitForm();

    await waitFor(() => expect(mockPush).toHaveBeenCalledWith('/member/'));
    expect(mockedRegister).toHaveBeenCalledWith({
      email: 'member@example.com',
      password: 'password1234',
      display_name: '会員花子',
    });
    expect(mockedLogin).toHaveBeenCalledWith({
      email: 'member@example.com',
      password: 'password1234',
    });
    expect(getSessionUserId()).toBe(7);
    expect(Cookies.get('session-kind')).toBe('member');
    expect(mockedNotifyError).not.toHaveBeenCalled();
  });

  it('伝票の QR から未登録で来ていた場合、登録後は申領画面へ戻ること', async () => {
    // 会員ポータルで弾かれた人はログイン画面から next と断片を引き継いでこの登録画面へ来る
    window.history.pushState({}, '', '/auth/register?next=%2Fmember%2Freceipts#tok3n');
    mockedRegister.mockResolvedValue({ member_code: '123456789012' });
    mockedLogin.mockResolvedValue({
      token: 'jwt-token',
      expires_at: Date.now() + 900_000,
      user_id: 7,
      refresh_expires_at: Date.now() + 1_209_600_000,
    });

    await submitForm();

    await waitFor(() => expect(mockPush).toHaveBeenCalledWith('/member/receipts#tok3n'));
  });

  it('登録に失敗したらエラートーストを出し、ログインは試みない', async () => {
    mockedRegister.mockRejectedValue(new Error('duplicate'));

    await submitForm();

    await waitFor(() => expect(mockedNotifyError).toHaveBeenCalled());
    expect(mockedLogin).not.toHaveBeenCalled();
    expect(mockPush).not.toHaveBeenCalled();
  });

  it('メールアドレスの重複（409）はその欄に出し、入力を残して送り直させる', async () => {
    const DUPLICATE = 'このメールアドレスは既に登録されています。ログインしてご利用ください';
    mockedRegister.mockRejectedValueOnce({
      response: { status: 409, data: { error: DUPLICATE, details: { email: DUPLICATE } } },
    });

    await submitForm();

    const email = screen.getByLabelText('メールアドレス');
    await waitFor(() => expect(email).toHaveAccessibleDescription(DUPLICATE));
    expect(email).toHaveAttribute('aria-invalid', 'true');
    expect(email).toHaveValue('member@example.com');
    expect(screen.getByLabelText('表示名')).toHaveValue('会員花子');
    await waitFor(() => expect(screen.getByRole('button', { name: '登録する' })).toBeEnabled());
    expect(mockedNotifyError).not.toHaveBeenCalled();
    expect(mockedLogin).not.toHaveBeenCalled();

    mockedRegister.mockResolvedValue({ member_code: '123456789012' });
    mockedLogin.mockRejectedValue(new Error('login failed'));
    fireEvent.change(email, { target: { value: 'other@example.com' } });
    fireEvent.click(screen.getByRole('button', { name: '登録する' }));
    await waitFor(() =>
      expect(mockedRegister).toHaveBeenLastCalledWith(
        expect.objectContaining({ email: 'other@example.com' })
      )
    );
  });

  it('応答を待つ間に書き換えたメールアドレスには、送った値の重複を出さずトーストで知らせる', async () => {
    const DUPLICATE = 'このメールアドレスは既に登録されています。ログインしてご利用ください';
    let reject: (reason: unknown) => void = () => {};
    mockedRegister.mockReturnValueOnce(new Promise((_, rej) => (reject = rej)));

    await submitForm();
    await waitFor(() => expect(mockedRegister).toHaveBeenCalled());
    const email = screen.getByLabelText('メールアドレス');
    fireEvent.change(email, { target: { value: 'other@example.com' } });
    reject({
      response: { status: 409, data: { error: DUPLICATE, details: { email: DUPLICATE } } },
    });

    await waitFor(() => expect(mockedNotifyError).toHaveBeenCalledWith(DUPLICATE));
    expect(email).not.toHaveAccessibleDescription(DUPLICATE);
    expect(email).not.toHaveAttribute('aria-invalid', 'true');
    expect(email).not.toHaveFocus();
    expect(email).toHaveValue('other@example.com');
  });

  it('登録は成功したが自動ログインに失敗したらログイン画面へ誘導する', async () => {
    mockedRegister.mockResolvedValue({ member_code: '123456789012' });
    mockedLogin.mockRejectedValue(new Error('login failed'));

    await submitForm();

    await waitFor(() => expect(mockPush).toHaveBeenCalledWith('/auth/login'));
    // 登録自体は完了しているので成功の段。行き先は同じ root layout なので通知は生き残る。
    expect(mockedNotifySuccess).toHaveBeenCalledWith('登録が完了しました。ログインしてください');
    expect(mockedNotifyError).not.toHaveBeenCalled();
  });
});
