import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { LOAD_LATEST_LABEL } from '@/shared/ui';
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

    // 取り直しが終わるまで削除の口は塞がる
    await waitFor(() => expect(screen.getAllByRole('button', { name: '削除' })[1]).toBeEnabled());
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

  it('編集の 412 は入力を残して止め、読み込みで他人の表示順と新しい版に置き換えて送ること', async () => {
    mockedApi.update
      .mockRejectedValueOnce({ response: { status: 412, data: { error: '更新されています' } } })
      .mockResolvedValueOnce({} as never);
    render(<CastFieldsPage />);
    await screen.findByText('hobby');
    mockedApi.list.mockResolvedValue([
      definitions[0],
      { ...definitions[1], display_order: 8, version: 9 },
    ]);

    fireEvent.click(screen.getAllByRole('button', { name: '編集' })[1]);
    fireEvent.change(await screen.findByLabelText('label'), { target: { value: '休日の趣味' } });
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    const load = await screen.findByRole('button', { name: LOAD_LATEST_LABEL });
    expect(mockedNotify.warning).toHaveBeenCalledWith('更新されています');
    expect(mockedApi.list).toHaveBeenCalledTimes(1);
    expect(screen.getByLabelText('label')).toHaveValue('休日の趣味');
    expect(screen.getByRole('button', { name: '保存する' })).toBeDisabled();
    // 競合は頁の書き込みと共有なので、同じ定義の削除も止まる
    expect(screen.getAllByRole('button', { name: '削除', hidden: true })[1]).toBeDisabled();

    fireEvent.click(load);
    await waitFor(() => expect(screen.getByLabelText('表示順')).toHaveValue(8));
    fireEvent.change(screen.getByLabelText('label'), { target: { value: '休日の趣味' } });
    await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedApi.update).toHaveBeenCalledTimes(2));
    expect(mockedApi.update.mock.calls.map(call => call[2])).toEqual([4, 9]);
    expect(mockedApi.update.mock.calls[1][1]).toEqual({ label: '休日の趣味', display_order: 8 });
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });

  it('競合を残したまま編集を閉じると取り直し、その後の削除は取り直した行の版で送ること', async () => {
    mockedApi.update.mockRejectedValueOnce({
      response: { status: 412, data: { error: '更新されています' } },
    });
    render(<CastFieldsPage />);
    await screen.findByText('hobby');
    mockedApi.list.mockResolvedValue([definitions[0], { ...definitions[1], version: 9 }]);

    fireEvent.click(screen.getAllByRole('button', { name: '編集' })[1]);
    await screen.findByLabelText('label');
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));
    await screen.findByRole('button', { name: LOAD_LATEST_LABEL });
    fireEvent.click(screen.getByRole('button', { name: 'キャンセル' }));

    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.getAllByRole('button', { name: '削除' })[1]).toBeEnabled());
    fireEvent.click(screen.getAllByRole('button', { name: '削除' })[1]);
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
    await waitFor(() => expect(mockedApi.delete).toHaveBeenCalledWith('def-2', 9));
  });

  it('最新を読み込んだ後に閉じて別の定義を開くと、その定義の値と版を送ること', async () => {
    mockedApi.update
      .mockRejectedValueOnce({ response: { status: 412, data: { error: '更新されています' } } })
      .mockResolvedValueOnce({} as never);
    render(<CastFieldsPage />);
    await screen.findByText('hobby');
    mockedApi.list.mockResolvedValue([definitions[0], { ...definitions[1], version: 9 }]);

    fireEvent.click(screen.getAllByRole('button', { name: '編集' })[1]);
    await screen.findByLabelText('label');
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));
    fireEvent.click(await screen.findByRole('button', { name: LOAD_LATEST_LABEL }));
    await waitFor(() =>
      expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument()
    );
    fireEvent.click(screen.getByRole('button', { name: 'キャンセル' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    fireEvent.click(screen.getAllByRole('button', { name: '編集' })[0]);
    expect(await screen.findByLabelText('label')).toHaveValue('血液型');
    expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedApi.update).toHaveBeenCalledTimes(2));
    expect(mockedApi.update.mock.calls[1]).toEqual([
      'def-1',
      { label: '血液型', display_order: 1 },
      3,
    ]);
  });

  it('編集の送信中は削除の口を塞ぎ、閉じさせもしないこと', async () => {
    let finish: () => void = () => {};
    mockedApi.update.mockReturnValueOnce(
      new Promise(resolve => (finish = () => resolve({} as never)))
    );
    render(<CastFieldsPage />);
    await screen.findByText('hobby');

    fireEvent.click(screen.getAllByRole('button', { name: '編集' })[1]);
    await screen.findByLabelText('label');
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));
    await screen.findByRole('button', { name: '保存中...' });

    expect(screen.getAllByRole('button', { name: '削除', hidden: true })[1]).toBeDisabled();
    expect(screen.getByRole('button', { name: 'キャンセル' })).toBeDisabled();
    fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' });
    expect(screen.getByRole('dialog')).toBeInTheDocument();

    await act(async () => finish());
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(mockedApi.delete).not.toHaveBeenCalled();
  });

  it('削除の送信中と、競合の取り直しが終わるまでは編集の口を塞ぐこと', async () => {
    let fail: (reason: unknown) => void = () => {};
    mockedApi.delete.mockReturnValueOnce(new Promise((_, reject) => (fail = reject)));
    render(<CastFieldsPage />);
    await screen.findByText('hobby');

    fireEvent.click(screen.getAllByRole('button', { name: '削除' })[1]);
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
    await waitFor(() => expect(mockedApi.delete).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(screen.getAllByRole('button', { name: '編集' })[1]).toBeDisabled());

    let release: (rows: CastFieldDefinitionResponse[]) => void = () => {};
    mockedApi.list.mockReturnValueOnce(new Promise(resolve => (release = resolve)));
    await act(async () => fail({ response: { status: 412, data: { error: '更新されています' } } }));
    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(2));
    // 取り直しの間は一覧ごと読み込み中の表示に替わり、編集の口は出ない
    expect(screen.queryByRole('button', { name: '編集' })).not.toBeInTheDocument();

    await act(async () => release(definitions));
    await waitFor(() => expect(screen.getAllByRole('button', { name: '編集' })[1]).toBeEnabled());
    expect(mockedApi.update).not.toHaveBeenCalled();
  });

  it('作成の後の取り直しも競合の取り直しとして数え、最後に始めた取り直しで編集の口を開くこと', async () => {
    let fail: (reason: unknown) => void = () => {};
    mockedApi.delete.mockReturnValueOnce(new Promise((_, reject) => (fail = reject)));
    mockedApi.create.mockResolvedValue({} as never);
    render(<CastFieldsPage />);
    await screen.findByText('hobby');

    fireEvent.click(screen.getAllByRole('button', { name: '削除' })[1]);
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
    await waitFor(() => expect(mockedApi.delete).toHaveBeenCalledTimes(1));
    let releaseConflict: (rows: CastFieldDefinitionResponse[]) => void = () => {};
    mockedApi.list.mockReturnValueOnce(new Promise(resolve => (releaseConflict = resolve)));
    await act(async () => fail({ response: { status: 412, data: { error: '更新されています' } } }));
    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(2));

    // 競合の取り直しが届く前に作成し、作成後の取り直しが先に届く
    fireEvent.click(screen.getByRole('button', { name: 'フィールドを追加' }));
    fireEvent.change(await screen.findByLabelText('key'), { target: { value: 'height' } });
    fireEvent.change(screen.getByLabelText('label'), { target: { value: '身長' } });
    fireEvent.click(screen.getByRole('button', { name: '追加する' }));
    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(3));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await waitFor(() => expect(screen.getAllByRole('button', { name: '編集' })[1]).toBeEnabled());

    await act(async () => releaseConflict(definitions));
    expect(screen.getAllByRole('button', { name: '編集' })[1]).toBeEnabled();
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
