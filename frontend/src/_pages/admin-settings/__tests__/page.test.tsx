import React from 'react';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { notify } from '@/shared/notify';
import SystemSettingsPage from '../ui/SettingsPage';

const mockGetAllConfigs = jest.fn();
const mockUpdateConfig = jest.fn();

jest.mock('@/entities/system-config', () => ({
  systemConfigService: {
    getAllConfigs: (...args: unknown[]) => mockGetAllConfigs(...args),
    updateConfig: (...args: unknown[]) => mockUpdateConfig(...args),
  },
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const configs = [
  {
    id: 2,
    config_key: 'smtp_port',
    config_value: '25',
    value_type: 'NUMBER',
    secret: false,
    category: 'SMTP',
    description: 'SMTPサーバーポート',
    created_at: '',
    updated_at: '',
    version: 2,
  },
  {
    id: 3,
    config_key: 'smtp_password',
    value_type: 'STRING',
    secret: true,
    category: 'SMTP',
    description: 'SMTP認証パスワード',
    created_at: '',
    updated_at: '',
    version: 0,
  },
];

describe('SystemSettingsPage', () => {
  beforeEach(() => {
    mockGetAllConfigs.mockResolvedValue(configs);
    mockUpdateConfig.mockResolvedValue({});
  });

  afterEach(() => {
    jest.clearAllMocks();
  });

  it('秘匿設定は値がマスク表示される', async () => {
    render(<SystemSettingsPage />);
    expect(await screen.findByText('(秘匿設定)')).toBeInTheDocument();
  });

  it('数値設定は編集時に数値入力欄になる', async () => {
    render(<SystemSettingsPage />);
    fireEvent.click(await screen.findByText('25'));
    expect(screen.getByRole('spinbutton')).toBeInTheDocument();
  });

  it('編集した値は設定キーを宛先に config_value だけを、その設定の版と共に送って保存される', async () => {
    render(<SystemSettingsPage />);
    fireEvent.click(await screen.findByText('25'));
    fireEvent.change(screen.getByRole('spinbutton'), { target: { value: '587' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));

    await waitFor(() =>
      expect(mockUpdateConfig).toHaveBeenCalledWith('smtp_port', { config_value: '587' }, 2)
    );
  });

  it('保存の応答の版を、同じ設定の次の保存に送る', async () => {
    mockUpdateConfig.mockResolvedValueOnce({ ...configs[0], config_value: '587', version: 3 });
    render(<SystemSettingsPage />);
    fireEvent.click(await screen.findByText('25'));
    fireEvent.change(screen.getByRole('spinbutton'), { target: { value: '587' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));

    fireEvent.click(await screen.findByText('587'));
    fireEvent.change(screen.getByRole('spinbutton'), { target: { value: '465' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));

    await waitFor(() =>
      expect(mockUpdateConfig).toHaveBeenLastCalledWith('smtp_port', { config_value: '465' }, 3)
    );
    expect(mockGetAllConfigs).toHaveBeenCalledTimes(1);
  });

  // 412 で入力を勝手に捨てない。案内の読み込みを押して初めて取り直し、最新の値を見てから編集し直す
  it('保存の 412 は入力を残して案内を出し、読み込みを押すと取り直した版で保存し直せる', async () => {
    mockUpdateConfig.mockRejectedValueOnce({ response: { status: 412, data: {} } });
    render(<SystemSettingsPage />);
    fireEvent.click(await screen.findByText('25'));
    mockGetAllConfigs.mockResolvedValue([{ ...configs[0], config_value: '2525', version: 5 }]);
    fireEvent.change(screen.getByRole('spinbutton'), { target: { value: '587' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));

    const notice = await screen.findByRole('alert');
    expect(screen.getByRole('spinbutton')).toHaveValue(587);
    expect(screen.getByRole('button', { name: '保存' })).toBeDisabled();
    expect(mockGetAllConfigs).toHaveBeenCalledTimes(1);

    fireEvent.click(within(notice).getByRole('button'));

    fireEvent.click(await screen.findByText('2525'));
    expect(mockGetAllConfigs).toHaveBeenCalledTimes(2);
    fireEvent.change(screen.getByRole('spinbutton'), { target: { value: '587' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));

    await waitFor(() => expect(mockUpdateConfig).toHaveBeenCalledTimes(2));
    expect(mockUpdateConfig).toHaveBeenLastCalledWith('smtp_port', { config_value: '587' }, 5);
  });

  // 競合の案内は送った設定のもの。別の設定へ移すと、送っていない行に案内が出て入力も消える
  it('保存の 412 の後は、別の設定の値や編集を押しても入力と案内が元の設定に残る', async () => {
    mockUpdateConfig.mockRejectedValueOnce({ response: { status: 412, data: {} } });
    render(<SystemSettingsPage />);
    fireEvent.click(await screen.findByText('25'));
    fireEvent.change(screen.getByRole('spinbutton'), { target: { value: '587' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await screen.findByRole('alert');

    fireEvent.click(screen.getByText('(秘匿設定)'));
    const otherEdit = screen.getByRole('button', { name: '編集' });
    expect(otherEdit).toBeDisabled();
    fireEvent.click(otherEdit);

    expect(screen.getByRole('spinbutton')).toHaveValue(587);
    expect(screen.queryByPlaceholderText('新しい値を入力')).not.toBeInTheDocument();
    expect(screen.getByRole('alert')).toBeInTheDocument();
    expect(mockUpdateConfig).toHaveBeenCalledTimes(1);
  });

  it('秘匿設定の編集はマスク入力欄が空欄の状態から始まる', async () => {
    render(<SystemSettingsPage />);
    fireEvent.click(await screen.findByText('(秘匿設定)'));

    const input = screen.getByPlaceholderText('新しい値を入力');
    expect(input).toHaveAttribute('type', 'password');
    expect(input).toHaveValue('');
  });

  it('取得に失敗したら「設定項目がありません」ではなく一覧の場所が失敗を名乗り、再試行で回復する', async () => {
    mockGetAllConfigs.mockRejectedValueOnce(new Error('boom'));

    render(<SystemSettingsPage />);

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('設定の取得に失敗しました')).toBeInTheDocument();
    expect(screen.queryByText('設定項目がありません。')).not.toBeInTheDocument();
    expect(notify.error).not.toHaveBeenCalled();

    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));

    expect(await screen.findByText('smtp_port')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('文字列設定は編集時に複数行入力欄になり現在値が初期表示される', async () => {
    mockGetAllConfigs.mockResolvedValue([
      ...configs,
      {
        id: 4,
        config_key: 'site_name',
        config_value: 'キズナ',
        value_type: 'STRING',
        secret: false,
        category: 'SYSTEM',
        description: 'サイト名',
        created_at: '',
        updated_at: '',
        version: 0,
      },
    ]);

    render(<SystemSettingsPage />);
    fireEvent.click(await screen.findByText('キズナ'));

    const textarea = screen.getByRole('textbox');
    expect(textarea.tagName).toBe('TEXTAREA');
    expect(textarea).toHaveValue('キズナ');
  });
});
