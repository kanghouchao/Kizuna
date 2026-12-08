import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { castInvitationAcceptanceApi } from '@/entities/cast';
import { notify } from '@/shared/notify';
import { RegisterForm } from '../RegisterForm';

jest.mock('@/entities/cast', () => {
  const actual = jest.requireActual('@/entities/cast');
  return {
    ...actual,
    castInvitationAcceptanceApi: {
      ...actual.castInvitationAcceptanceApi,
      acceptAsNewUser: jest.fn(),
    },
  };
});

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedAcceptNew = castInvitationAcceptanceApi.acceptAsNewUser as jest.Mock;

const DUPLICATE =
  'このメールアドレスは既に登録されています。既存アカウントでログインして受諾してください';

describe('招待の新規登録受諾フォーム', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('メールアドレスの重複（409）はその欄に出し、入力を残して送り直させる', async () => {
    mockedAcceptNew.mockRejectedValueOnce({
      response: { status: 409, data: { error: DUPLICATE, details: { email: DUPLICATE } } },
    });
    const onSuccess = jest.fn();
    render(
      <RegisterForm
        token="tok"
        initialDisplayName="花子"
        onSuccess={onSuccess}
        onBack={jest.fn()}
      />
    );
    const email = screen.getByLabelText('メールアドレス');
    fireEvent.change(email, { target: { value: 'cast@kizuna.test' } });
    fireEvent.change(screen.getByLabelText('パスワード'), { target: { value: 'password123' } });
    fireEvent.click(screen.getByRole('button', { name: '登録して受諾する' }));

    await waitFor(() => expect(email).toHaveAccessibleDescription(DUPLICATE));
    expect(email).toHaveAttribute('aria-invalid', 'true');
    expect(email).toHaveValue('cast@kizuna.test');
    expect(screen.getByLabelText('表示名')).toHaveValue('花子');
    await waitFor(() =>
      expect(screen.getByRole('button', { name: '登録して受諾する' })).toBeEnabled()
    );
    expect(notify.error).not.toHaveBeenCalled();

    mockedAcceptNew.mockResolvedValue({ store_name: '銀座店' });
    fireEvent.change(email, { target: { value: 'other@kizuna.test' } });
    fireEvent.click(screen.getByRole('button', { name: '登録して受諾する' }));
    await waitFor(() => expect(onSuccess).toHaveBeenCalledWith({ store_name: '銀座店' }));
    expect(mockedAcceptNew).toHaveBeenLastCalledWith(
      'tok',
      expect.objectContaining({ email: 'other@kizuna.test' })
    );
  });
});
