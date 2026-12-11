import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { notify } from '@/shared/notify';
import type { CastFieldDefinitionResponse } from '@/entities/cast';
import { castFieldDefinitionApi } from '@/entities/cast';
import CastFieldsPage from '../ui/CastFieldsPage';
import { ClientDataError } from '@/shared/lib';

jest.mock('@/entities/cast', () => ({
  castFieldDefinitionApi: {
    list: jest.fn(),
    create: jest.fn(),
    update: jest.fn(),
    delete: jest.fn(),
  },
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedApi = castFieldDefinitionApi as jest.Mocked<typeof castFieldDefinitionApi>;
const mockedNotify = notify as jest.Mocked<typeof notify>;

const definitions = [
  {
    id: 'def-1',
    key: 'blood_type',
    label: '血液型',
    display_order: 1,
    is_public: true,
    version: 3,
  },
  {
    id: 'def-2',
    key: 'hobby',
    label: '趣味',
    display_order: 2,
    is_public: false,
    version: 4,
  },
] as CastFieldDefinitionResponse[];

describe('カスタムフィールド定義の管理ページ', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedApi.list.mockResolvedValue(definitions);
    mockedApi.delete.mockResolvedValue(undefined as never);
  });

  it('一覧の key・label・公開設定・表示順を表示する', async () => {
    render(<CastFieldsPage />);

    expect(await screen.findByText('blood_type')).toBeInTheDocument();
    expect(screen.getByText('趣味')).toBeInTheDocument();
    expect(screen.getByText('公開')).toBeInTheDocument();
    expect(screen.getByText('非公開')).toBeInTheDocument();
  });

  it('削除は確認ダイアログを label 付きで出し、キャンセルされたら削除 API を呼ばない', async () => {
    render(<CastFieldsPage />);
    await screen.findByText('blood_type');

    fireEvent.click(screen.getAllByRole('button', { name: '削除' })[0]);

    const dialog = await screen.findByRole('alertdialog');
    expect(dialog).toHaveTextContent('「血液型」を削除しますか？');

    fireEvent.click(screen.getByRole('button', { name: 'キャンセル' }));

    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
    expect(mockedApi.delete).not.toHaveBeenCalled();
  });

  it('削除を承諾すると対象 id を削除し一覧を再取得する', async () => {
    render(<CastFieldsPage />);
    await screen.findByText('blood_type');

    fireEvent.click(screen.getAllByRole('button', { name: '削除' })[1]);
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));

    await waitFor(() => expect(mockedApi.delete).toHaveBeenCalledWith('def-2', 4));
    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(2));
    expect(mockedNotify.success).toHaveBeenCalledWith('フィールドを削除しました');
  });

  it('削除の 412 は一覧を取り直し、取り直した行の版で送り直せること', async () => {
    mockedApi.delete
      .mockRejectedValueOnce({ response: { status: 412, data: { error: '更新されています' } } })
      .mockResolvedValueOnce(undefined);
    render(<CastFieldsPage />);
    await screen.findByText('hobby');
    mockedApi.list.mockResolvedValue([definitions[0], { ...definitions[1], version: 9 }]);

    fireEvent.click(screen.getAllByRole('button', { name: '削除' })[1]);
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(2));

    fireEvent.click(screen.getAllByRole('button', { name: '削除' })[1]);
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
    await waitFor(() => expect(mockedApi.delete).toHaveBeenCalledTimes(2));
    expect(mockedApi.delete.mock.calls).toEqual([
      ['def-2', 4],
      ['def-2', 9],
    ]);
  });

  it('識別子を欠いた失敗は、汎用文言に潰さずそのまま名乗ること', async () => {
    // 識別子を欠いた要求はアダプタが組む前に止める（cast-api.test.ts）。画面が負うのは
    // その失敗を「フィールドの削除に失敗しました」へ潰さないこと
    mockedApi.list.mockResolvedValue([{ ...definitions[0], id: undefined }]);
    mockedApi.delete.mockRejectedValue(
      new ClientDataError('フィールドの識別子が取得できていません。画面を読み直してください')
    );
    render(<CastFieldsPage />);
    await screen.findByText('blood_type');

    fireEvent.click(screen.getByRole('button', { name: '削除' }));
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));

    await waitFor(() =>
      expect(mockedNotify.error).toHaveBeenCalledWith(
        expect.stringContaining('フィールドの識別子が取得できていません')
      )
    );
  });

  it('削除ボタンのクリックは編集モーダルを開かない', async () => {
    render(<CastFieldsPage />);
    await screen.findByText('blood_type');

    fireEvent.click(screen.getAllByRole('button', { name: '削除' })[0]);

    expect(screen.queryByText('フィールドを編集')).not.toBeInTheDocument();
  });

  // 編集の導線は行内のボタンのみ（行クリックは廃止。マウス専用の導線を残さない）
  it('編集ボタンで対象定義の編集モーダルが開く', async () => {
    render(<CastFieldsPage />);
    await screen.findByText('hobby');

    fireEvent.click(screen.getAllByRole('button', { name: '編集' })[1]);

    expect(await screen.findByText('フィールドを編集')).toBeInTheDocument();
    expect(screen.getByLabelText('label')).toHaveValue('趣味');
  });

  it('編集の 412 は入力を残して一覧を取り直し、取り直した行の版で送り直すこと', async () => {
    mockedApi.update
      .mockRejectedValueOnce({ response: { status: 412, data: { error: '更新されています' } } })
      .mockResolvedValueOnce({} as never);
    render(<CastFieldsPage />);
    await screen.findByText('hobby');
    mockedApi.list.mockResolvedValue([definitions[0], { ...definitions[1], version: 9 }]);

    fireEvent.click(screen.getAllByRole('button', { name: '編集' })[1]);
    fireEvent.change(await screen.findByLabelText('label'), { target: { value: '休日の趣味' } });
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(2));
    expect(mockedNotify.warning).toHaveBeenCalledWith('更新されています');
    expect(screen.getByLabelText('label')).toHaveValue('休日の趣味');
    await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedApi.update).toHaveBeenCalledTimes(2));
    expect(mockedApi.update.mock.calls.map(call => call[2])).toEqual([4, 9]);
  });

  it('行そのものをクリックしても編集モーダルは開かないこと', async () => {
    render(<CastFieldsPage />);

    fireEvent.click(await screen.findByText('hobby'));

    expect(screen.queryByText('フィールドを編集')).not.toBeInTheDocument();
  });

  it('フィールドを追加ボタンで作成モーダルが開く', async () => {
    render(<CastFieldsPage />);
    await screen.findByText('blood_type');

    fireEvent.click(screen.getByRole('button', { name: 'フィールドを追加' }));

    expect(await screen.findByText('フィールドを追加', { selector: 'h2' })).toBeInTheDocument();
  });

  it('定義が0件なら未登録メッセージを表示する', async () => {
    mockedApi.list.mockResolvedValue([]);
    render(<CastFieldsPage />);

    expect(await screen.findByText('フィールドが登録されていません')).toBeInTheDocument();
  });
});

describe('カスタムフィールド管理ページ固有の要素', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedApi.list.mockResolvedValue([]);
  });

  it('見出し（h1）・副題を備え、主アクションが button ロールのままであること', async () => {
    render(<CastFieldsPage />);
    await screen.findByText('フィールドが登録されていません');

    expect(
      screen.getByRole('heading', { level: 1, name: 'カスタムフィールド管理' })
    ).toBeInTheDocument();
    expect(
      screen.getByText(
        'キャストの追加プロフィール項目を定義します。公開設定した項目は公開詳細ページに表示されます。'
      )
    ).toBeInTheDocument();
    // e2e（cast-custom-fields）は button ロールで取得するため、リンク化してはならない
    expect(screen.getByRole('button', { name: 'フィールドを追加' })).toBeInTheDocument();
  });
});
