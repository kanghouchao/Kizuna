import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { PageResult } from '@/shared/api';
import { ServiceIdentitySummaryResponse, serviceIdentityApi } from '@/entities/user';
import { notify } from '@/shared/notify';
import ServiceIdentitiesPage from '../ui/ServiceIdentitiesPage';

jest.mock('@/entities/user', () => ({
  serviceIdentityApi: {
    list: jest.fn(),
    suspend: jest.fn(),
    resume: jest.fn(),
  },
  useStoreContext: () => ({ stores: [{ id: 10, name: '本店' }] }),
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedApi = serviceIdentityApi as jest.Mocked<typeof serviceIdentityApi>;

const identity = (
  override: Partial<ServiceIdentitySummaryResponse>
): ServiceIdentitySummaryResponse => ({
  id: 1,
  display_name: '夜間バッチ',
  enabled: true,
  roles: [{ id: 3, name: 'バッチ実行' }],
  store_ids: [10],
  version: 0,
  ...override,
});

const paginated = (
  rows: ServiceIdentitySummaryResponse[]
): PageResult<ServiceIdentitySummaryResponse> => ({
  rows,
  page: 0,
  pageCount: 1,
  total: rows.length,
});

describe('サービスID管理ページ', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedApi.suspend.mockResolvedValue(undefined);
    mockedApi.resume.mockResolvedValue(undefined);
    mockedApi.list.mockResolvedValue(
      paginated([
        identity({ id: 1, display_name: '夜間バッチ', enabled: true, version: 3 }),
        identity({
          id: 2,
          display_name: '外部連携',
          enabled: false,
          version: 5,
          roles: [{ id: 4, name: '連携用' }],
          store_ids: [],
        }),
      ])
    );
  });

  it('用途名・ロール・対象店舗・状態を一覧表示すること', async () => {
    render(<ServiceIdentitiesPage />);

    expect(await screen.findByText('夜間バッチ')).toBeInTheDocument();
    expect(screen.getByText('外部連携')).toBeInTheDocument();
    expect(screen.getByText('バッチ実行')).toBeInTheDocument();
    expect(screen.getByText('連携用')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByText('本店')).toBeInTheDocument());
    expect(screen.getByText('担当店舗なし')).toBeInTheDocument();
    expect(screen.getByText('有効')).toBeInTheDocument();
    expect(screen.getByText('停止中')).toBeInTheDocument();
  });

  it('有効な行には停止だけ、停止中の行には再開だけを置くこと', async () => {
    render(<ServiceIdentitiesPage />);
    await screen.findByText('夜間バッチ');

    expect(screen.getAllByRole('button', { name: '停止' })).toHaveLength(1);
    expect(screen.getAllByRole('button', { name: '再開' })).toHaveLength(1);
  });

  // 停止は定期処理を止める操作のため、確認を経てからでないと実行しない
  it('停止は確認してから実行し、成功後に一覧を取り直すこと', async () => {
    render(<ServiceIdentitiesPage />);
    fireEvent.click(await screen.findByRole('button', { name: '停止' }));

    expect(await screen.findByText('サービスIDを停止しますか？')).toBeInTheDocument();
    expect(mockedApi.suspend).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: '停止する' }));

    await waitFor(() => expect(mockedApi.suspend).toHaveBeenCalledWith(1, 3));
    expect(notify.success).toHaveBeenCalledWith('サービスIDを停止しました');
    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(2));
  });

  it('再開は確認なしで実行し、成功後に一覧を取り直すこと', async () => {
    render(<ServiceIdentitiesPage />);
    fireEvent.click(await screen.findByRole('button', { name: '再開' }));

    await waitFor(() => expect(mockedApi.resume).toHaveBeenCalledWith(2, 5));
    expect(notify.success).toHaveBeenCalledWith('サービスIDを再開しました');
    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(2));
  });

  // 412 は一覧の版が古い合図。行には失われる入力が無いので、その場で取り直して最新の版で送り直せる
  it('停止の 412 は一覧を取り直し、取り直した版で停止し直せること', async () => {
    mockedApi.suspend.mockRejectedValueOnce({ response: { status: 412, data: {} } });
    render(<ServiceIdentitiesPage />);
    await screen.findByText('夜間バッチ');
    mockedApi.list.mockResolvedValue(
      paginated([identity({ id: 1, display_name: '夜間バッチ', enabled: true, version: 4 })])
    );

    fireEvent.click(screen.getByRole('button', { name: '停止' }));
    fireEvent.click(await screen.findByRole('button', { name: '停止する' }));
    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.queryByText('外部連携')).not.toBeInTheDocument());
    // 競合の標識が畳まれるまで停止は押せない
    await waitFor(() => expect(screen.getByRole('button', { name: '停止' })).toBeEnabled());

    fireEvent.click(screen.getByRole('button', { name: '停止' }));
    fireEvent.click(await screen.findByRole('button', { name: '停止する' }));
    await waitFor(() => expect(mockedApi.suspend).toHaveBeenLastCalledWith(1, 4));
    expect(mockedApi.suspend).toHaveBeenCalledTimes(2);
  });

  it('再開の 412 は一覧を取り直し、取り直した版で再開し直せること', async () => {
    mockedApi.resume.mockRejectedValueOnce({ response: { status: 412, data: {} } });
    render(<ServiceIdentitiesPage />);
    await screen.findByText('外部連携');
    mockedApi.list.mockResolvedValue(
      paginated([identity({ id: 2, display_name: '外部連携', enabled: false, version: 6 })])
    );

    fireEvent.click(screen.getByRole('button', { name: '再開' }));
    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.queryByText('夜間バッチ')).not.toBeInTheDocument());
    expect(notify.success).not.toHaveBeenCalled();
    // 競合の標識が畳まれるまで再開は押せない
    await waitFor(() => expect(screen.getByRole('button', { name: '再開' })).toBeEnabled());

    fireEvent.click(screen.getByRole('button', { name: '再開' }));
    await waitFor(() => expect(mockedApi.resume).toHaveBeenLastCalledWith(2, 6));
    expect(mockedApi.resume).toHaveBeenCalledTimes(2);
  });

  // 停止と再開は同じ行の版を運ぶ。一方が送信中・競合中なら、他方も古い版で送らない
  it('再開の応答待ちの間は停止も押せないこと', async () => {
    let respond!: () => void;
    mockedApi.resume.mockReturnValueOnce(new Promise<void>(resolve => (respond = resolve)));
    render(<ServiceIdentitiesPage />);
    fireEvent.click(await screen.findByRole('button', { name: '再開' }));
    await waitFor(() => expect(mockedApi.resume).toHaveBeenCalledTimes(1));

    expect(screen.getByRole('button', { name: '停止' })).toBeDisabled();
    expect(screen.getByRole('button', { name: '再開' })).toBeDisabled();

    await act(async () => respond());
    await waitFor(() => expect(screen.getByRole('button', { name: '停止' })).toBeEnabled());
    expect(notify.success).toHaveBeenCalledWith('サービスIDを再開しました');
  });

  it('再開の 412 の後は、取り直しが終わるまで停止も送らず、届いた版で停止すること', async () => {
    mockedApi.resume.mockRejectedValueOnce({ response: { status: 412, data: {} } });
    render(<ServiceIdentitiesPage />);
    await screen.findByText('外部連携');
    let arrive!: () => void;
    mockedApi.list.mockReturnValueOnce(
      new Promise(
        resolve =>
          (arrive = () =>
            resolve(
              paginated([
                identity({ id: 1, display_name: '夜間バッチ', enabled: true, version: 9 }),
              ])
            ))
      )
    );

    fireEvent.click(screen.getByRole('button', { name: '再開' }));
    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(2));
    expect(screen.queryByRole('button', { name: '停止' })).not.toBeInTheDocument();

    await act(async () => arrive());
    fireEvent.click(await screen.findByRole('button', { name: '停止' }));
    fireEvent.click(await screen.findByRole('button', { name: '停止する' }));
    await waitFor(() => expect(mockedApi.suspend).toHaveBeenCalledTimes(1));
    expect(mockedApi.suspend).toHaveBeenCalledWith(1, 9);
    expect(mockedApi.resume).toHaveBeenCalledTimes(1);
    // 成功後の取り直しまで待つ。保留の transition を次の検査へ持ち越さない
    await waitFor(() => expect(mockedApi.list).toHaveBeenCalledTimes(3));
    await screen.findByRole('button', { name: '停止' });
  });

  it('追加と編集は作成・編集画面への link であること', async () => {
    render(<ServiceIdentitiesPage />);
    await screen.findByText('夜間バッチ');

    expect(screen.getByRole('link', { name: 'サービスIDを追加' })).toHaveAttribute(
      'href',
      '/admin/service-identities/create'
    );
    expect(
      screen.getAllByRole('link', { name: '編集' }).map(link => link.getAttribute('href'))
    ).toEqual(['/admin/service-identities/1/edit', '/admin/service-identities/2/edit']);
  });
});
