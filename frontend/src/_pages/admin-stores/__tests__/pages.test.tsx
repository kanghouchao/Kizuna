import { startTransition } from 'react';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { PageResult } from '@/shared/api';
import { Store, adminStoreApi } from '@/entities/store';
import { notify } from '@/shared/notify';
import StoresPage from '../ui/StoresPage';
import StoreCreatePage from '../ui/StoreCreatePage';
import StoreEditPage from '../ui/StoreEditPage';

const mockPush = jest.fn();
const mockReloadStores = jest.fn();

jest.mock('@/entities/store', () => ({
  // ドメイン形式の判定は本物を使う（リンク化の可否そのものを検証したいため）
  ...jest.requireActual('@/entities/store'),
  adminStoreApi: {
    getList: jest.fn(),
    getById: jest.fn(),
    create: jest.fn(),
    update: jest.fn(),
    delete: jest.fn(),
  },
}));

jest.mock('next/navigation', () => ({
  useRouter: () => ({ push: mockPush }),
  useParams: () => ({ id: '1' }),
}));

// 店舗切替と従業員の店舗選択は StoreContext の一覧を共有する。店舗を作成・編集・削除したら取り直させる
jest.mock('@/entities/user', () => ({
  ...jest.requireActual('@/entities/user'),
  useStoreContext: () => ({ reload: mockReloadStores }),
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedApi = adminStoreApi as jest.Mocked<typeof adminStoreApi>;

// router.push と同じく何も返さず、自分の transition の中で画面を進める。返り値で遷移を終わらせる
const holdNavigation = () => {
  let arrive: () => void = () => {};
  const navigating = new Promise<void>(resolve => (arrive = resolve));
  mockPush.mockImplementationOnce(() => {
    startTransition(async () => {
      await navigating;
    });
  });
  return () => arrive();
};

const store = (override: Partial<Store>): Store => ({
  id: '1',
  name: 'アルファ店',
  short_name: 'ア',
  domain: 'alpha.example.com',
  status: 'PREPARING',
  created_at: '2026-01-01T00:00:00Z',
  version: 0,
  ...override,
});

const paginated = (
  rows: Store[],
  override: Partial<PageResult<Store>> = {}
): PageResult<Store> => ({
  rows,
  page: 0,
  pageCount: 1,
  total: rows.length,
  ...override,
});

describe('店舗管理 3 画面の挙動', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedApi.getList.mockResolvedValue(paginated([]));
  });

  it('一覧は店舗名を表示すること', async () => {
    mockedApi.getList.mockResolvedValue(
      paginated([store({ id: '1', name: 'アルファ店' }), store({ id: '2', name: 'ベータ店' })])
    );

    render(<StoresPage />);

    expect(await screen.findByText('アルファ店')).toBeInTheDocument();
    expect(screen.getByText('ベータ店')).toBeInTheDocument();
  });

  // ドメインは店舗サイトへの導線。別ホストのため管理コンソールを閉じずに別タブで開く。
  it('一覧はドメインを別タブで開く店舗サイトのリンクとして表示すること', async () => {
    mockedApi.getList.mockResolvedValue(
      paginated([store({ id: '1', domain: 'alpha.example.com' })])
    );

    render(<StoresPage />);

    const link = await screen.findByRole('link', { name: /alpha\.example\.com/ });
    // プロトコル相対 URL。開発は http、本番は https と、現在のスキームを引き継ぐ
    expect(link).toHaveAttribute('href', '//alpha.example.com');
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
  });

  // 保存の手前でも形を検査しているが、それ以前に入った行は検査を経ていない。
  // `正規.example@攻撃者.example` は前半が userinfo と解釈され別ホストへ飛ぶ。
  it('ホスト名の形でないドメインはリンクにしないこと', async () => {
    mockedApi.getList.mockResolvedValue(
      paginated([store({ id: '1', domain: 'alpha.example.com@evil.example' })])
    );

    render(<StoresPage />);

    expect(await screen.findByText('alpha.example.com@evil.example')).toBeInTheDocument();
    expect(screen.queryByRole('link')).not.toBeInTheDocument();
  });

  // DNS のラベル上限は 63 文字。64 文字以上のラベルは名前解決できず到達不能になるため、
  // 有効なリンクとして描画してはならない。
  it('ラベルが 64 文字以上のドメインはリンクにしないこと', async () => {
    const overlongLabel = 'a'.repeat(64);
    mockedApi.getList.mockResolvedValue(
      paginated([store({ id: '1', domain: `${overlongLabel}.example.com` })])
    );

    render(<StoresPage />);

    expect(await screen.findByText(`${overlongLabel}.example.com`)).toBeInTheDocument();
    expect(screen.queryByRole('link')).not.toBeInTheDocument();
  });

  // 上の境界の反対側: 63 文字ちょうどのラベルは解決可能なので、正しくリンク化されること
  // （正規表現が過度に厳しくなっていないことの確認）。
  it('ラベルが 63 文字ちょうどのドメインはリンクにすること', async () => {
    const maxLabel = 'a'.repeat(63);
    mockedApi.getList.mockResolvedValue(
      paginated([store({ id: '1', domain: `${maxLabel}.example.com` })])
    );

    render(<StoresPage />);

    const link = await screen.findByRole('link', {
      name: new RegExp(`${maxLabel}\\.example\\.com`),
    });
    expect(link).toHaveAttribute('href', `//${maxLabel}.example.com`);
  });

  it('検索は 0 起点の page/size/search のペイロードで再取得すること', async () => {
    render(<StoresPage />);
    await waitFor(() => expect(mockedApi.getList).toHaveBeenCalled());

    fireEvent.change(screen.getByLabelText('店舗を検索'), { target: { value: 'アルファ' } });
    fireEvent.click(screen.getByRole('button', { name: '検索' }));

    await waitFor(() =>
      expect(mockedApi.getList).toHaveBeenLastCalledWith({
        page: 0,
        size: 10,
        search: 'アルファ',
      })
    );
  });

  it('ページ番号のクリックで該当ページを取得し、両端で前後ボタンが無効になること', async () => {
    // 応答の page は要求されたページを返す（外殻は応答の page を現在位置として描く）
    mockedApi.getList.mockImplementation(({ page }) =>
      Promise.resolve(
        paginated([store({ id: '1', name: 'アルファ店' })], { page, pageCount: 3, total: 25 })
      )
    );

    render(<StoresPage />);
    await screen.findByText('アルファ店');

    // 前後ボタンはモバイル用と nav 内アイコン用の 2 つがあるため nav 内に限定する
    const nav = () => screen.getByRole('navigation', { name: 'ページネーション' });
    // 1 ページ目では「前へ」が押せない
    expect(within(nav()).getAllByRole('button', { name: '前へ' })[0]).toBeDisabled();
    expect(within(nav()).getAllByRole('button', { name: '次へ' })[0]).toBeEnabled();

    fireEvent.click(screen.getByRole('button', { name: '2' }));

    await waitFor(() =>
      expect(mockedApi.getList).toHaveBeenLastCalledWith({
        page: 1,
        size: 10,
        search: undefined,
      })
    );

    fireEvent.click(screen.getByRole('button', { name: '3' }));

    // 最終ページでは「次へ」が押せない
    await waitFor(() =>
      expect(within(nav()).getAllByRole('button', { name: '次へ' })[0]).toBeDisabled()
    );
    expect(within(nav()).getAllByRole('button', { name: '前へ' })[0]).toBeEnabled();
  });

  it('一覧は稼働状態をバッジで表示すること', async () => {
    mockedApi.getList.mockResolvedValue(
      paginated([
        store({ id: '1', name: 'アルファ店', status: 'PREPARING' }),
        store({ id: '2', name: 'ベータ店', status: 'ACTIVE' }),
      ])
    );

    render(<StoresPage />);

    expect(await screen.findByText('準備中')).toBeInTheDocument();
    expect(screen.getByText('稼働中')).toBeInTheDocument();
  });

  // 稼働を始めた店舗は消せない。押せば必ず断られる導線を出すと、断りの文言でしか理由を伝えられない。
  it('削除ボタンは準備中の行にだけ出ること', async () => {
    mockedApi.getList.mockResolvedValue(
      paginated([
        store({ id: '1', name: 'アルファ店', status: 'PREPARING' }),
        store({ id: '2', name: 'ベータ店', status: 'ACTIVE' }),
      ])
    );

    render(<StoresPage />);
    await screen.findByText('アルファ店');

    // 準備中の行にだけ削除ボタンがあり、稼働中の行には無い（編集はどちらの行にも残る）
    expect(screen.getAllByRole('button', { name: '削除' })).toHaveLength(1);
    expect(screen.getAllByRole('button', { name: '編集' })).toHaveLength(2);
  });

  it('稼働中の店舗だけの一覧には削除ボタンが出ないこと', async () => {
    mockedApi.getList.mockResolvedValue(
      paginated([store({ id: '2', name: 'ベータ店', status: 'ACTIVE' })])
    );

    render(<StoresPage />);
    await screen.findByText('ベータ店');

    expect(screen.queryByRole('button', { name: '削除' })).not.toBeInTheDocument();
  });

  it('削除は確認ダイアログで承諾されたときだけ実行されること', async () => {
    mockedApi.getList.mockResolvedValue(
      paginated([store({ id: '7', name: 'アルファ店', version: 3 })])
    );
    mockedApi.delete.mockResolvedValue(undefined);

    render(<StoresPage />);
    fireEvent.click(await screen.findByRole('button', { name: '削除' }));

    const dialog = await screen.findByRole('alertdialog');
    expect(dialog).toHaveTextContent('店舗「アルファ店」を削除しますか？');
    expect(dialog).toHaveTextContent('この操作は取り消せません。');

    fireEvent.click(screen.getByRole('button', { name: 'キャンセル' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
    expect(mockedApi.delete).not.toHaveBeenCalled();
    expect(mockReloadStores).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: '削除' }));
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));

    await waitFor(() => expect(mockedApi.delete).toHaveBeenCalledWith('7', 3));
    await waitFor(() => expect(mockReloadStores).toHaveBeenCalledTimes(1));
  });

  it('削除は応答の前に画面を離れても、共有の店舗一覧を取り直すこと', async () => {
    mockedApi.getList.mockResolvedValue(
      paginated([store({ id: '7', name: 'アルファ店', version: 3 })])
    );
    let respond: () => void = () => {};
    mockedApi.delete.mockImplementationOnce(
      () => new Promise<void>(resolve => (respond = resolve))
    );

    const { unmount } = render(<StoresPage />);
    fireEvent.click(await screen.findByRole('button', { name: '削除' }));
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
    await waitFor(() => expect(mockedApi.delete).toHaveBeenCalledTimes(1));

    unmount();
    await act(async () => respond());

    await waitFor(() => expect(mockReloadStores).toHaveBeenCalledTimes(1));
  });

  // 412 は一覧の版が古い合図。行には失われる入力が無いので、その場で取り直して最新の版で送り直せる
  it('削除の 412 は一覧を取り直し、取り直した版で削除し直せること', async () => {
    mockedApi.getList.mockResolvedValue(
      paginated([store({ id: '7', name: 'アルファ店', version: 3 })])
    );
    mockedApi.delete.mockRejectedValueOnce({ response: { status: 412, data: {} } });
    render(<StoresPage />);
    await screen.findByText('アルファ店');
    mockedApi.getList.mockResolvedValue(
      paginated([store({ id: '7', name: 'アルファ店（改）', version: 4 })])
    );

    fireEvent.click(screen.getByRole('button', { name: '削除' }));
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
    expect(await screen.findByText('アルファ店（改）')).toBeInTheDocument();

    mockedApi.delete.mockResolvedValue(undefined);
    fireEvent.click(screen.getByRole('button', { name: '削除' }));
    fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
    await waitFor(() => expect(mockedApi.delete).toHaveBeenLastCalledWith('7', 4));
    expect(mockedApi.delete).toHaveBeenCalledTimes(2);
  });

  it('新規作成は name/short_name/domain だけを送信し一覧へ遷移すること', async () => {
    mockedApi.create.mockResolvedValue({ id: 1 });

    render(<StoreCreatePage />);
    fireEvent.change(screen.getByLabelText(/店舗名/), { target: { value: 'ガンマ店' } });
    fireEvent.change(screen.getByLabelText(/略称/), { target: { value: ' 新宿西 ' } });
    fireEvent.change(screen.getByLabelText(/ドメイン/), { target: { value: 'Gamma.example.com' } });
    fireEvent.click(screen.getByRole('button', { name: '店舗を作成' }));

    await waitFor(() => expect(mockedApi.create).toHaveBeenCalledTimes(1));
    expect(mockedApi.create).toHaveBeenCalledWith({
      name: 'ガンマ店',
      // 全角 3 文字は上限内で、前後の空白は送る前に除く
      short_name: '新宿西',
      // 入力時に小文字化される
      domain: 'gamma.example.com',
    });
    await waitFor(() => expect(mockPush).toHaveBeenCalledWith('/admin/stores'));
    expect(mockReloadStores).toHaveBeenCalledTimes(1);
  });

  it('新規作成は応答が返ってから一覧への遷移が終わるまで、作成ボタンを押せないままにすること', async () => {
    mockedApi.create.mockResolvedValue({ id: 1 });
    const arrive = holdNavigation();

    render(<StoreCreatePage />);
    fireEvent.change(screen.getByLabelText(/店舗名/), { target: { value: 'ガンマ店' } });
    fireEvent.change(screen.getByLabelText(/略称/), { target: { value: '新宿' } });
    fireEvent.change(screen.getByLabelText(/ドメイン/), { target: { value: 'gamma.example.com' } });
    fireEvent.click(screen.getByRole('button', { name: '店舗を作成' }));

    await waitFor(() => expect(mockPush).toHaveBeenCalledWith('/admin/stores'));
    const creating = screen.getByRole('button', { name: '作成中...' });
    expect(creating).toBeDisabled();
    fireEvent.click(creating);
    expect(mockedApi.create).toHaveBeenCalledTimes(1);

    await act(async () => arrive());
    expect(await screen.findByRole('button', { name: '店舗を作成' })).toBeEnabled();
  });

  it('新規作成は応答の前に画面を離れても、共有の店舗一覧を取り直し、遷移はしないこと', async () => {
    let respond: (value: { id: number }) => void = () => {};
    mockedApi.create.mockImplementationOnce(() => new Promise(resolve => (respond = resolve)));

    const { unmount } = render(<StoreCreatePage />);
    fireEvent.change(screen.getByLabelText(/店舗名/), { target: { value: 'ガンマ店' } });
    fireEvent.change(screen.getByLabelText(/略称/), { target: { value: '新宿' } });
    fireEvent.change(screen.getByLabelText(/ドメイン/), { target: { value: 'gamma.example.com' } });
    fireEvent.click(screen.getByRole('button', { name: '店舗を作成' }));
    await waitFor(() => expect(mockedApi.create).toHaveBeenCalledTimes(1));

    unmount();
    await act(async () => respond({ id: 1 }));

    await waitFor(() => expect(mockReloadStores).toHaveBeenCalledTimes(1));
    expect(mockPush).not.toHaveBeenCalled();
  });

  it('新規作成はドメイン形式が不正なら送信せずエラーを表示すること', async () => {
    render(<StoreCreatePage />);
    fireEvent.change(screen.getByLabelText(/店舗名/), { target: { value: 'ガンマ店' } });
    fireEvent.change(screen.getByLabelText(/略称/), { target: { value: 'ガ' } });
    fireEvent.change(screen.getByLabelText(/ドメイン/), { target: { value: '不正 ドメイン' } });
    fireEvent.click(screen.getByRole('button', { name: '店舗を作成' }));

    expect(await screen.findByText('ドメイン形式が正しくありません')).toBeInTheDocument();
    expect(mockedApi.create).not.toHaveBeenCalled();
  });

  it.each([
    ['', '略称は必須です'],
    ['   ', '略称は必須です'],
    ['ABCD', '略称は 3 文字以内で入力してください'],
  ])('新規作成は略称 %j が不正なら送信せずエラーを表示すること', async (value, message) => {
    render(<StoreCreatePage />);
    fireEvent.change(screen.getByLabelText(/店舗名/), { target: { value: 'ガンマ店' } });
    fireEvent.change(screen.getByLabelText(/略称/), { target: { value } });
    fireEvent.change(screen.getByLabelText(/ドメイン/), { target: { value: 'gamma.example.com' } });
    fireEvent.click(screen.getByRole('button', { name: '店舗を作成' }));

    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(mockedApi.create).not.toHaveBeenCalled();
  });

  it('編集は取得値を初期表示し name と short_name を送信して一覧へ遷移すること', async () => {
    mockedApi.getById.mockResolvedValue(
      store({
        id: '1',
        name: 'デルタ店',
        short_name: 'デ',
        domain: 'delta.example.com',
        version: 2,
      })
    );
    mockedApi.update.mockResolvedValue(undefined);

    render(<StoreEditPage />);

    const nameInput = (await screen.findByLabelText(/店舗名/)) as HTMLInputElement;
    await waitFor(() => expect(nameInput.value).toBe('デルタ店'));
    expect(screen.getByText('delta.example.com')).toBeInTheDocument();

    const shortNameInput = screen.getByLabelText(/略称/) as HTMLInputElement;
    expect(shortNameInput.value).toBe('デ');

    fireEvent.change(nameInput, { target: { value: 'デルタ本店' } });
    fireEvent.change(shortNameInput, { target: { value: '本店' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));

    await waitFor(() =>
      expect(mockedApi.update).toHaveBeenCalledWith(
        '1',
        { name: 'デルタ本店', short_name: '本店' },
        2
      )
    );
    await waitFor(() => expect(mockPush).toHaveBeenCalledWith('/admin/stores'));
    expect(mockReloadStores).toHaveBeenCalledTimes(1);
  });

  it('作成・編集の必須の欄は required を名乗ること', async () => {
    const { unmount } = render(<StoreCreatePage />);
    for (const label of [/店舗名/, /略称/, /ドメイン/]) {
      expect(screen.getByLabelText(label)).toBeRequired();
    }
    unmount();

    mockedApi.getById.mockResolvedValue(store({ id: '1' }));
    render(<StoreEditPage />);
    expect(await screen.findByLabelText(/店舗名/)).toBeRequired();
    expect(screen.getByLabelText(/略称/)).toBeRequired();
  });

  it('作成・編集のどちらの画面にもメール欄が無いこと', async () => {
    const { unmount } = render(<StoreCreatePage />);
    expect(screen.queryByLabelText(/メール/)).not.toBeInTheDocument();
    unmount();

    mockedApi.getById.mockResolvedValue(store({ id: '1' }));
    render(<StoreEditPage />);
    await screen.findByLabelText(/店舗名/);
    expect(screen.queryByLabelText(/メール/)).not.toBeInTheDocument();
  });

  it('編集は取得に失敗しても一覧へ離脱せず、頁自身が失敗を名乗って再試行できること', async () => {
    mockedApi.getById.mockRejectedValueOnce({ response: { status: 500 } });

    render(<StoreEditPage />);

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('店舗情報の取得に失敗しました')).toBeInTheDocument();
    // 空欄のフォームを残すと、保存で店舗名が空文字に化ける
    expect(screen.queryByLabelText(/店舗名/)).not.toBeInTheDocument();
    // 離脱すると説明責任が着地先へ移り、開いていた頁で再試行できなくなる
    expect(mockPush).not.toHaveBeenCalled();

    mockedApi.getById.mockResolvedValue(store({ id: '1', name: 'デルタ店' }));
    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));

    expect(await screen.findByLabelText(/店舗名/)).toHaveValue('デルタ店');
  });

  it('編集は 404 では再試行を出さず、一覧への導線だけを出すこと', async () => {
    mockedApi.getById.mockRejectedValueOnce({ response: { status: 404 } });

    render(<StoreEditPage />);

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('この店舗は見つかりませんでした')).toBeInTheDocument();
    // 何度押しても取れないものを押させない
    expect(within(region).queryByRole('button', { name: '再試行' })).not.toBeInTheDocument();
    expect(within(region).getByRole('link', { name: '店舗一覧へ' })).toHaveAttribute(
      'href',
      '/admin/stores'
    );
  });

  it.each([
    ['domain', /ドメイン/, 'このドメインは既に登録されています'],
    ['short_name', /略称/, 'この略称は既に使われています'],
  ])(
    '新規作成の %s の重複（409）はその欄に出し、入力を残して送り直させること',
    async (field, label, message) => {
      mockedApi.create
        .mockRejectedValueOnce({
          response: { status: 409, data: { error: message, details: { [field]: message } } },
        })
        .mockResolvedValueOnce({ id: 1 });

      render(<StoreCreatePage />);
      fireEvent.change(screen.getByLabelText(/店舗名/), { target: { value: 'ガンマ店' } });
      fireEvent.change(screen.getByLabelText(/略称/), { target: { value: '新宿' } });
      fireEvent.change(screen.getByLabelText(/ドメイン/), {
        target: { value: 'gamma.example.com' },
      });
      fireEvent.click(screen.getByRole('button', { name: '店舗を作成' }));

      const input = screen.getByLabelText(label);
      await waitFor(() =>
        expect(input).toHaveAccessibleDescription(expect.stringContaining(message))
      );
      expect(input).toHaveAttribute('aria-invalid', 'true');
      expect(screen.getByLabelText(/店舗名/)).toHaveValue('ガンマ店');
      expect(screen.getByLabelText(/略称/)).toHaveValue('新宿');
      expect(screen.getByLabelText(/ドメイン/)).toHaveValue('gamma.example.com');
      expect(notify.error).not.toHaveBeenCalled();
      expect(mockPush).not.toHaveBeenCalled();

      fireEvent.click(await screen.findByRole('button', { name: '店舗を作成' }));
      await waitFor(() => expect(mockedApi.create).toHaveBeenCalledTimes(2));
      await waitFor(() => expect(mockPush).toHaveBeenCalledWith('/admin/stores'));
    }
  );

  it('編集の略称の重複（409）は略称の欄に出し、入力を残して送り直させること', async () => {
    const message = 'この略称は既に使われています';
    mockedApi.getById.mockResolvedValue(store({ id: '1', name: 'デルタ店', short_name: 'デ' }));
    mockedApi.update
      .mockRejectedValueOnce({
        response: { status: 409, data: { error: message, details: { short_name: message } } },
      })
      .mockResolvedValueOnce(undefined);

    render(<StoreEditPage />);
    const shortNameInput = await screen.findByLabelText(/略称/);
    fireEvent.change(shortNameInput, { target: { value: '本店' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));

    await waitFor(() =>
      expect(shortNameInput).toHaveAccessibleDescription(expect.stringContaining(message))
    );
    expect(shortNameInput).toHaveAttribute('aria-invalid', 'true');
    expect(shortNameInput).toHaveValue('本店');
    expect(screen.getByLabelText(/店舗名/)).toHaveValue('デルタ店');
    expect(notify.error).not.toHaveBeenCalled();
    expect(mockPush).not.toHaveBeenCalled();

    fireEvent.click(await screen.findByRole('button', { name: '保存' }));
    await waitFor(() => expect(mockedApi.update).toHaveBeenCalledTimes(2));
    expect(mockedApi.update).toHaveBeenLastCalledWith(
      '1',
      { name: 'デルタ店', short_name: '本店' },
      0
    );
  });

  // 412 は入力を残して止め、読み込みを押すと最新の内容と版で立て直す。自動では取り直さない
  it('編集の 412 は保存を止めて案内を出し、読み込み後は取り直した版で保存すること', async () => {
    mockedApi.getById.mockResolvedValue(store({ id: '1', name: 'デルタ店', version: 2 }));
    mockedApi.update
      .mockRejectedValueOnce({ response: { status: 412, data: {} } })
      .mockResolvedValueOnce(undefined);

    render(<StoreEditPage />);
    fireEvent.change(await screen.findByLabelText(/店舗名/), { target: { value: '自分の変更' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));

    const banner = await screen.findByRole('alert');
    expect(screen.getByLabelText(/店舗名/)).toHaveValue('自分の変更');
    expect(screen.getByRole('button', { name: '保存' })).toBeDisabled();
    expect(mockedApi.getById).toHaveBeenCalledTimes(1);
    expect(mockPush).not.toHaveBeenCalled();

    mockedApi.getById.mockResolvedValue(store({ id: '1', name: '他人の変更', version: 3 }));
    fireEvent.click(
      within(banner).getByRole('button', { name: '入力を破棄して最新の内容を読み込む' })
    );
    const nameInput = await screen.findByLabelText(/店舗名/);
    await waitFor(() => expect(nameInput).toHaveValue('他人の変更'));
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await waitFor(() => expect(mockedApi.update).toHaveBeenCalledTimes(2));
    expect(mockedApi.update).toHaveBeenLastCalledWith(
      '1',
      { name: '他人の変更', short_name: 'ア' },
      3
    );
    await waitFor(() => expect(mockPush).toHaveBeenCalledWith('/admin/stores'));
  });
});

describe('店舗一覧ページ固有の要素', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedApi.getList.mockResolvedValue(paginated([store({ id: '1', name: 'アルファ店' })]));
  });

  it('見出し・副題を備え、主アクションが button ロールのまま作成画面へ遷移すること', async () => {
    render(<StoresPage />);
    await screen.findByText('アルファ店');

    expect(screen.getByRole('heading', { level: 1, name: '店舗一覧' })).toBeInTheDocument();
    expect(screen.getByText('システム内の全ての店舗を管理します')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '店舗を追加' }));
    expect(mockPush).toHaveBeenCalledWith('/admin/stores/create');
  });

  // 検索語の変更だけでは取得は走らないため、送信そのものを捉えるには「現在ページが先頭へ戻る」
  // という送信ハンドラ固有の副作用を見る必要がある（form が無くなるとここだけが赤くなる）。
  it('検索の送信は現在ページを先頭へ戻すこと', async () => {
    mockedApi.getList.mockImplementation(({ page }) =>
      Promise.resolve(
        paginated([store({ id: '1', name: 'アルファ店' })], { page, pageCount: 3, total: 25 })
      )
    );

    render(<StoresPage />);
    await screen.findByText('アルファ店');

    fireEvent.click(screen.getByRole('button', { name: '2' }));
    await waitFor(() =>
      expect(mockedApi.getList).toHaveBeenLastCalledWith({
        page: 1,
        size: 10,
        search: undefined,
      })
    );

    fireEvent.change(screen.getByLabelText('店舗を検索'), { target: { value: 'アルファ' } });
    fireEvent.click(screen.getByRole('button', { name: '検索' }));

    await waitFor(() =>
      expect(mockedApi.getList).toHaveBeenLastCalledWith({
        page: 0,
        size: 10,
        search: 'アルファ',
      })
    );
  });

  // クリアは入力を空にすると同時に取り直す。検索語 state をそのまま読むと更新前の値で
  // 取得してしまうため、適用済み検索語は ref で持っている（その回帰を固定する）。
  it('クリアは検索語を空にして取り直すこと', async () => {
    render(<StoresPage />);
    await screen.findByText('アルファ店');

    fireEvent.change(screen.getByLabelText('店舗を検索'), { target: { value: 'アルファ' } });
    fireEvent.click(screen.getByRole('button', { name: '検索' }));
    await waitFor(() =>
      expect(mockedApi.getList).toHaveBeenLastCalledWith({
        page: 0,
        size: 10,
        search: 'アルファ',
      })
    );

    fireEvent.click(screen.getByRole('button', { name: 'クリア' }));

    await waitFor(() =>
      expect(mockedApi.getList).toHaveBeenLastCalledWith({
        page: 0,
        size: 10,
        search: undefined,
      })
    );
    expect(screen.getByLabelText('店舗を検索')).toHaveValue('');
  });
});
