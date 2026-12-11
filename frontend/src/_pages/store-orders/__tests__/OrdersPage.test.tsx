import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import OrderListPage from '../ui/OrdersPage';
import CreateOrderPage from '../ui/OrderCreatePage';
import {
  OrderArchiveRow,
  OrderWorkQueueRow,
  OrderApplicationRow,
  orderApi,
  orderApplicationApi,
} from '@/entities/order';
import { useMe } from '@/entities/user';
import type { PermissionCode } from '@/entities/user';
import { notify } from '@/shared/notify';

// URL の正本は jsdom の履歴。Next は history.pushState を取り込んで useSearchParams を後の描画で
// 合わせるので、代役も通知を遅らせる（URL と描画済みの条件がずれる間の操作を再現するため）
const ORDERS_PATH = '/store/1/orders';
const mockQueryListeners = new Set<() => void>();
const notifyQuery = () => mockQueryListeners.forEach(listener => listener());
const originalPushState = window.history.pushState.bind(window.history);
const pushState = jest.fn((...args: Parameters<History['pushState']>) => {
  originalPushState(...args);
  setTimeout(notifyQuery, 0);
});
window.history.pushState = pushState;
/** 戻る・進む・再読込の代役。URL を差し替えて購読中の描画へ知らせる。 */
const visit = (href: string) => {
  window.history.replaceState(null, '', href);
  notifyQuery();
};
const currentUrl = () => window.location.pathname + window.location.search;
const mockPush = jest.fn();

jest.mock('@/entities/order', () => ({
  // 種別表などの定数は実物を通す。丸ごと差し替えると明細の欄が選択肢を組めない
  ...jest.requireActual('@/entities/order'),
  // 表示ラベル等の定数は本物を使う（API だけを差し替える）
  orderApi: {
    ...jest.requireActual('../lib/orderTestSupport').courseApiMocks(),
    create: jest.fn(),
    cancel: jest.fn(),
    listReceptionists: jest.fn(),
    listCastCandidates: jest.fn(),
    listWorkQueue: jest.fn(),
    listArchive: jest.fn(),
    complete: jest.fn(),
    completionPreview: jest.fn(),
  },
  orderApplicationApi: {
    previewConfirmation: jest.requireActual('../lib/orderTestSupport').courseApiMocks()
      .previewCreate,
    list: jest.fn(),
    confirm: jest.fn(),
    decline: jest.fn(),
  },
}));

jest.mock('@/entities/user/model/MeContext', () => ({
  ...jest.requireActual('@/entities/user/model/MeContext'),
  useMe: jest.fn(),
}));

jest.mock('next/navigation', () => {
  const React = jest.requireActual('react');
  return {
    useSearchParams: () => {
      const query = React.useSyncExternalStore(
        (listener: () => void) => {
          mockQueryListeners.add(listener);
          return () => mockQueryListeners.delete(listener);
        },
        () => window.location.search.slice(1)
      );
      return React.useMemo(() => new URLSearchParams(query), [query]);
    },
    usePathname: () => ORDERS_PATH,
    useRouter: () => ({ push: mockPush, back: jest.fn() }),
    useParams: () => ({}),
  };
});
jest.mock('@/entities/user', () => ({
  ...jest.requireActual('@/entities/user'),
  useCurrentStoreId: () => '1',
  useStoreContext: () => ({
    stores: [{ id: 1, name: 'テスト店舗' }],
    currentStoreId: '1',
    currentStore: { id: 1, name: 'テスト店舗' },
    loadFailed: false,
    reload: jest.fn(),
  }),
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedOrderApi = orderApi as jest.Mocked<typeof orderApi>;
const mockedApplicationApi = orderApplicationApi as jest.Mocked<typeof orderApplicationApi>;

/** 確定済みの受注 1 件。fixture は手書きで、OrderWorkQueueRow 型との照合は tsc の側で効く（jest は型検査しない）。 */
function confirmedOrder(overrides: Partial<OrderWorkQueueRow> = {}): OrderWorkQueueRow {
  return {
    completion_invalidated: false,
    accrued_remuneration: 0,
    total_remuneration: 7000,
    requires_attention: false,
    unresolved_special_service_count: 0,
    id: 'o1',
    business_date: '2026-07-03',
    arrival_scheduled_start_time: '19:30:00',
    customer_name: '山田太郎',
    cast_name: '花子',
    receptionist_name: '佐藤',
    pax: 2,
    course: {
      ...{
        service_id: 'course-1',
        revision_id: 'r1',
        revision_number: 1,
        name: '基本',
        duration_minutes: 60,
        price: 12000,
        remuneration: 7000,
        adoption_basis: 'CURRENT_SETTING' as const,
        adopted_at: '2026-09-15T00:00:00Z',
      },
      duration_minutes: 60,
    },
    receptionist_id: 3,
    cast_id: 'cast-1',
    status: 'CONFIRMED',
    reception_route: 'PHONE',
    version: 5,
    ...overrides,
  };
}

function archivedOrder(overrides: Partial<OrderArchiveRow> = {}): OrderArchiveRow {
  return {
    completion_invalidated: false,
    accrued_remuneration: 0,
    total_remuneration: 7000,
    requires_attention: false,
    unresolved_special_service_count: 0,
    course: {
      service_id: 'course-1',
      revision_id: 'r1',
      revision_number: 1,
      name: '基本',
      duration_minutes: 60,
      price: 12000,
      remuneration: 7000,
      adoption_basis: 'CURRENT_SETTING' as const,
      adopted_at: '2026-09-15T00:00:00Z',
    },
    id: 'o1',
    business_date: '2026-07-03',
    customer_name: '山田太郎',
    status: 'COMPLETED',
    ...overrides,
  };
}

/** 受付箱の未処理申請 1 件。fixture は手書きで、型との照合は tsc の側で効く。 */
function pendingApplication(overrides: Partial<OrderApplicationRow> = {}): OrderApplicationRow {
  return {
    id: 'a1',
    business_date: '2026-07-05',
    requester_declared_name: '高橋美咲',
    requester_member_code: '000123456789',
    pax: 2,
    status: 'PENDING',
    expired: false,
    version: 2,
    ...overrides,
  };
}

const EMPTY_ARCHIVE = { rows: [], page: 0, pageCount: 0, total: 0 };

function stubQueue(...rows: OrderWorkQueueRow[]) {
  mockedOrderApi.listWorkQueue.mockResolvedValue({ rows, page: 0, pageCount: 1, total: 0 });
}

function stubInbox(...rows: OrderApplicationRow[]) {
  mockedApplicationApi.list.mockResolvedValue({ rows, page: 0, pageCount: 1, total: 0 });
}

/** アーカイブの片群だけに行を置く。もう一方は空のまま（群ごとに別の読みが走るため）。 */
function stubArchive(status: OrderArchiveRow['status'], ...rows: OrderArchiveRow[]) {
  mockedOrderApi.listArchive.mockImplementation(async params =>
    params.statuses[0] === status
      ? { rows, page: 0, pageCount: 1, total: rows.length }
      : EMPTY_ARCHIVE
  );
}

/** 押せる「次へ」。ページが 1 つしか無い群のページ送りは押せないので除く。 */
const enabledNext = () => {
  const [next] = screen
    .getAllByRole('button', { name: '次へ' })
    .filter(button => !(button as HTMLButtonElement).disabled);
  return next;
};

const mockedUseMe = useMe as jest.MockedFunction<typeof useMe>;
const meWith = (permissions: PermissionCode[]) =>
  mockedUseMe.mockReturnValue({
    me: {
      email: 'staff@example.com',
      user_type: 'STAFF',
      permissions,
      line_linked: false,
      email_verified: false,
      version: 0,
    },
    isLoading: false,
    failure: null,
    reload: jest.fn(),
    setMe: jest.fn(),
  });

beforeEach(() => {
  jest.clearAllMocks();
  window.history.replaceState(null, '', ORDERS_PATH);
  mockedOrderApi.listWorkQueue.mockResolvedValue({ rows: [], page: 0, pageCount: 1, total: 0 });
  mockedOrderApi.listArchive.mockResolvedValue(EMPTY_ARCHIVE);
  mockedApplicationApi.list.mockResolvedValue({ rows: [], page: 0, pageCount: 1, total: 0 });
  mockedOrderApi.listReceptionists.mockResolvedValue([]);
  meWith(['ORDER_MANAGE']);
});

describe('作業キューの描画', () => {
  it('対応が要る受注をカードで出し、状態と内容を名乗ること', async () => {
    stubQueue(confirmedOrder());
    render(<OrderListPage />);

    expect(await screen.findByText('山田太郎')).toBeInTheDocument();
    expect(screen.getByText('確定')).toBeInTheDocument();
    expect(screen.getByText(/指名 花子/)).toBeInTheDocument();
    expect(screen.getByText(/2 名/)).toBeInTheDocument();
  });

  it('作業キューは確定済みとサービス中を含み、未処理の申請は受付箱の読み口へ要求すること', async () => {
    render(<OrderListPage />);

    await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalled());
    // すべての受注は確定で出生する（ADR 0017）。終端を混ぜると、完了が積み上がった店舗で
    // 対応が要る受注が取得窓から落ちる
    expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledWith(
      expect.objectContaining({ statuses: ['CONFIRMED', 'IN_SERVICE'] })
    );
    expect(mockedApplicationApi.list).toHaveBeenCalledWith(
      expect.objectContaining({ statuses: ['PENDING'] })
    );
  });

  it('受付箱の申請には確定・謝絶が出て、作業キューの受注は完了・取消を持つこと', async () => {
    stubInbox(pendingApplication());
    stubQueue(confirmedOrder());
    render(<OrderListPage />);

    expect(await screen.findByRole('link', { name: '確定' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '謝絶' })).toBeInTheDocument();
    expect(screen.getByText('高橋美咲')).toBeInTheDocument();
    expect(screen.getByText(/会員コード: 000123456789/)).toBeInTheDocument();
    // 確定済みの側は完了と取消を持つ。完了は画面への遷移なので link
    expect(screen.getByRole('link', { name: '完了' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '取消' })).toBeInTheDocument();
  });

  it('失効した申請は失効を名乗り、確定・謝絶を出さないこと', async () => {
    // サーバも拒否する操作を出し続けない。行は導出のまま残る（状態は PENDING のまま動かない）
    stubInbox(pendingApplication({ expired: true }));
    render(<OrderListPage />);

    expect(await screen.findByText('失効')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: '確定' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '謝絶' })).not.toBeInTheDocument();
  });

  it('確定は申請ごとの確定画面へのリンクで、一覧の検索条件と並び順を運ぶこと', async () => {
    visit(`${ORDERS_PATH}?customer_name=${encodeURIComponent('花子')}&sort_key=PAX`);
    stubInbox(pendingApplication());
    render(<OrderListPage />);

    expect(await screen.findByRole('link', { name: '確定' })).toHaveAttribute(
      'href',
      '/store/1/orders/applications/a1/confirm?customer_name=%E8%8A%B1%E5%AD%90&sort_key=PAX'
    );
    // 戻る・進むで条件が変われば、運ぶ条件も今の URL に合わせる
    act(() => visit(`${ORDERS_PATH}?desc=true`));
    await waitFor(() =>
      expect(screen.getByRole('link', { name: '確定' })).toHaveAttribute(
        'href',
        '/store/1/orders/applications/a1/confirm?desc=true'
      )
    );
  });

  it('完了は受注ごとの完了画面へのリンクで、一覧の検索条件と並び順を運ぶこと', async () => {
    visit(`${ORDERS_PATH}?customer_name=${encodeURIComponent('花子')}&sort_key=PAX`);
    stubQueue(confirmedOrder());
    render(<OrderListPage />);

    expect(await screen.findByRole('link', { name: '完了' })).toHaveAttribute(
      'href',
      `/store/1/orders/${confirmedOrder().id}/completion?customer_name=%E8%8A%B1%E5%AD%90&sort_key=PAX`
    );
  });

  it('要対応の受注は完了画面へ進めないこと', async () => {
    // 特殊サービスの要対応は編集で直すまで完了できない。押せるリンクにすると行き止まりの画面へ送る
    stubQueue(confirmedOrder({ requires_attention: true, unresolved_special_service_count: 1 }));
    render(<OrderListPage />);

    expect(await screen.findByText(/特殊サービスの本人拒否・要対応/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: '完了' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '完了' })).not.toBeInTheDocument();
  });

  it('識別子の無い申請の謝絶は要求を組まず、理由を名乗ること', async () => {
    // `?? ''` で素通しすると POST /order-applications//refusal が飛び、届いた先の 404 が
    // 「謝絶に失敗しました」と見分けが付かなくなる
    stubInbox(pendingApplication({ id: undefined }));
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '謝絶' }));
    fireEvent.change(screen.getByLabelText('謝絶の理由'), { target: { value: '満席' } });
    fireEvent.click(screen.getByRole('button', { name: '謝絶する' }));

    await waitFor(() =>
      expect(notify.error).toHaveBeenCalledWith(
        expect.stringContaining('予約申請の識別子が取得できていません')
      )
    );
    expect(mockedApplicationApi.decline).not.toHaveBeenCalled();
  });

  it('謝絶は理由が空のまま実行できず、理由を添えると申請が受付箱から外れること', async () => {
    stubInbox(pendingApplication());
    mockedApplicationApi.decline.mockResolvedValue(undefined);
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '謝絶' }));
    // 検証で押せなくしない — 灰色のボタンは何が足りないかを言わない（DESIGN.md）
    fireEvent.click(screen.getByRole('button', { name: '謝絶する' }));
    expect(await screen.findByText('謝絶の理由を入力してください')).toBeInTheDocument();
    expect(mockedApplicationApi.decline).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText('謝絶の理由'), { target: { value: '満席' } });
    stubInbox();
    fireEvent.click(screen.getByRole('button', { name: '謝絶する' }));

    await waitFor(() =>
      expect(mockedApplicationApi.decline).toHaveBeenCalledWith('a1', 2, { reason: '満席' })
    );
    await waitFor(() => expect(screen.queryByText('高橋美咲')).not.toBeInTheDocument());
    expect(mockedApplicationApi.list).toHaveBeenLastCalledWith(
      expect.objectContaining({ statuses: ['PENDING'], page: 0 })
    );
  });

  it('謝絶の版が古ければ受付箱を取り直し、理由を残したまま取り直した版で送り直せること', async () => {
    stubInbox(pendingApplication());
    mockedApplicationApi.decline
      .mockRejectedValueOnce({
        response: { status: 412, data: { error: '他の操作と競合しました' } },
      })
      .mockResolvedValue(undefined);
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '謝絶' }));
    fireEvent.change(screen.getByLabelText('謝絶の理由'), { target: { value: '満席' } });
    let arrive: (page: Awaited<ReturnType<typeof orderApplicationApi.list>>) => void = () => {};
    mockedApplicationApi.list.mockReturnValueOnce(
      new Promise(resolve => {
        arrive = resolve;
      })
    );
    fireEvent.click(screen.getByRole('button', { name: '謝絶する' }));

    await waitFor(() => expect(mockedApplicationApi.list).toHaveBeenCalledTimes(2));
    expect(notify.warning).toHaveBeenCalledWith(
      '予約申請が他の操作で更新されていたため、謝絶していません。最新の内容を読み込みます'
    );
    expect(screen.getByRole('button', { name: '謝絶する' })).toBeDisabled();
    await act(async () =>
      arrive({ rows: [pendingApplication({ version: 3 })], page: 0, pageCount: 1, total: 1 })
    );

    expect(screen.getByLabelText('謝絶の理由')).toHaveValue('満席');
    await waitFor(() => expect(screen.getByRole('button', { name: '謝絶する' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: '謝絶する' }));
    await waitFor(() =>
      expect(mockedApplicationApi.decline).toHaveBeenLastCalledWith('a1', 3, { reason: '満席' })
    );
  });

  it('謝絶の版が古く、受付箱の取り直しにも失敗しても、再試行で同じ申請が戻れば理由の続きから送り直せること', async () => {
    stubInbox(pendingApplication());
    mockedApplicationApi.decline
      .mockRejectedValueOnce({
        response: { status: 412, data: { error: '他の操作と競合しました' } },
      })
      .mockResolvedValue(undefined);
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '謝絶' }));
    fireEvent.change(screen.getByLabelText('謝絶の理由'), { target: { value: '満席' } });
    mockedApplicationApi.list.mockRejectedValueOnce(new Error('boom'));
    fireEvent.click(screen.getByRole('button', { name: '謝絶する' }));

    // 取得に失敗するとカードごと外れる。理由は一覧の側が持つ
    expect(await screen.findByText('予約申請を取得できませんでした。')).toBeInTheDocument();
    mockedApplicationApi.list.mockResolvedValue({
      rows: [pendingApplication({ version: 3 })],
      page: 0,
      pageCount: 1,
      total: 1,
    });
    fireEvent.click(screen.getByRole('button', { name: '再試行' }));

    expect(await screen.findByLabelText('謝絶の理由')).toHaveValue('満席');
    fireEvent.click(screen.getByRole('button', { name: '謝絶する' }));
    await waitFor(() =>
      expect(mockedApplicationApi.decline).toHaveBeenLastCalledWith('a1', 3, { reason: '満席' })
    );
  });

  it('謝絶の応答が返ってから受付箱を取り直し終えるまで、謝絶を押せないままにすること', async () => {
    stubInbox(pendingApplication());
    mockedApplicationApi.decline.mockResolvedValue(undefined);
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '謝絶' }));
    fireEvent.change(screen.getByLabelText('謝絶の理由'), { target: { value: '満席' } });
    let arrive: (page: Awaited<ReturnType<typeof orderApplicationApi.list>>) => void = () => {};
    mockedApplicationApi.list.mockReturnValueOnce(
      new Promise(resolve => {
        arrive = resolve;
      })
    );
    fireEvent.click(screen.getByRole('button', { name: '謝絶する' }));

    await waitFor(() => expect(mockedApplicationApi.list).toHaveBeenCalledTimes(2));
    expect(screen.getByRole('button', { name: '謝絶する' })).toBeDisabled();

    await act(async () => arrive({ rows: [], page: 0, pageCount: 1, total: 0 }));
    await waitFor(() => expect(screen.queryByText('高橋美咲')).not.toBeInTheDocument());
    expect(notify.success).toHaveBeenCalledWith('予約申請を謝絶しました');
  });

  it('謝絶の応答の前にページ送りでカードが外れても、応答の後に受付箱を取り直すこと', async () => {
    mockedApplicationApi.list.mockResolvedValueOnce({
      rows: [pendingApplication()],
      page: 0,
      pageCount: 2,
      total: 21,
    });
    let answer: () => void = () => {};
    mockedApplicationApi.decline.mockReturnValue(
      new Promise<void>(resolve => {
        answer = resolve;
      })
    );
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '謝絶' }));
    fireEvent.change(screen.getByLabelText('謝絶の理由'), { target: { value: '満席' } });
    fireEvent.click(screen.getByRole('button', { name: '謝絶する' }));
    await waitFor(() => expect(mockedApplicationApi.decline).toHaveBeenCalled());

    mockedApplicationApi.list.mockResolvedValue({
      rows: [pendingApplication({ id: 'a2', requester_declared_name: '佐藤結衣' })],
      page: 1,
      pageCount: 2,
      total: 21,
    });
    fireEvent.click(enabledNext());
    await screen.findByText('佐藤結衣');
    expect(screen.queryByText('高橋美咲')).not.toBeInTheDocument();
    expect(mockedApplicationApi.list).toHaveBeenCalledTimes(2);

    await act(async () => answer());
    await waitFor(() => expect(mockedApplicationApi.list).toHaveBeenCalledTimes(3));
  });

  it('取消の応答の前にページ送りでカードが外れても、応答の後に作業キューと取消のアーカイブを取り直すこと', async () => {
    mockedOrderApi.listWorkQueue.mockResolvedValueOnce({
      rows: [confirmedOrder()],
      page: 0,
      pageCount: 2,
      total: 21,
    });
    let answer: () => void = () => {};
    mockedOrderApi.cancel.mockReturnValue(
      new Promise<void>(resolve => {
        answer = resolve;
      })
    );
    render(<OrderListPage />);
    await waitFor(() => expect(mockedOrderApi.listArchive).toHaveBeenCalledTimes(2));

    fireEvent.click(await screen.findByRole('button', { name: '取消' }));
    fireEvent.change(screen.getByLabelText('取消の理由'), { target: { value: '客都合' } });
    fireEvent.click(screen.getByRole('button', { name: '取消する' }));
    await waitFor(() => expect(mockedOrderApi.cancel).toHaveBeenCalled());

    mockedOrderApi.listWorkQueue.mockResolvedValue({
      rows: [confirmedOrder({ id: 'o2', customer_name: '鈴木一郎' })],
      page: 1,
      pageCount: 2,
      total: 21,
    });
    fireEvent.click(enabledNext());
    await screen.findByText('鈴木一郎');
    expect(screen.queryByText('山田太郎')).not.toBeInTheDocument();
    expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledTimes(2);

    await act(async () => answer());
    await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledTimes(3));
    await waitFor(() => expect(mockedOrderApi.listArchive).toHaveBeenCalledTimes(3));
    const [lastCall] = mockedOrderApi.listArchive.mock.calls.slice(-1);
    expect(lastCall[0].statuses).toEqual(['CANCELLED']);
  });

  it('作業キューはページ送りで次のページを同じ条件で取り直すこと', async () => {
    mockedOrderApi.listWorkQueue.mockResolvedValue({
      rows: [confirmedOrder()],
      page: 0,
      pageCount: 2,
      total: 21,
    });
    render(<OrderListPage />);

    await screen.findByText('山田太郎');
    fireEvent.click(screen.getAllByRole('button', { name: '次へ' })[0]);

    await waitFor(() =>
      expect(mockedOrderApi.listWorkQueue).toHaveBeenLastCalledWith(
        expect.objectContaining({ statuses: ['CONFIRMED', 'IN_SERVICE'], page: 1, size: 20 })
      )
    );
  });

  it('受付箱の取得の失敗を空表示と区別すること', async () => {
    mockedApplicationApi.list.mockRejectedValue(new Error('boom'));
    render(<OrderListPage />);

    // 「申請なし」に見せると未処理を見落とす
    expect(await screen.findByRole('alert')).toHaveTextContent('予約申請を取得できませんでした');
    expect(screen.queryByText('未処理の予約申請はありません')).not.toBeInTheDocument();
  });

  it('取得の失敗を空表示と区別すること', async () => {
    mockedOrderApi.listWorkQueue.mockRejectedValue(new Error('boom'));
    render(<OrderListPage />);

    // 「受注なし」に見せると未対応を見落とす
    expect(await screen.findByRole('alert')).toHaveTextContent('受注を取得できませんでした');
    expect(screen.queryByText('条件に合う受注がありません')).not.toBeInTheDocument();
  });

  it('顧客未設定の受注は録入された連絡先で呼ぶこと', async () => {
    stubQueue(
      confirmedOrder({
        customer_name: undefined,
        contact_name: '匿名希望',
      })
    );
    render(<OrderListPage />);

    expect(await screen.findByText('匿名希望')).toBeInTheDocument();
    expect(screen.getByText('（顧客未設定）')).toBeInTheDocument();
  });
});

describe('検索と並び替え', () => {
  it('検索は適用してから取得へ渡り、群を跨いで同じ条件が当たること', async () => {
    render(<OrderListPage />);
    await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalled());

    fireEvent.change(screen.getByLabelText('お客様名'), { target: { value: '山田' } });
    // 入力しただけでは取得へ行かない（適用済みの条件だけを読む）
    expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole('button', { name: '検索' }));

    await waitFor(() =>
      expect(mockedOrderApi.listWorkQueue).toHaveBeenLastCalledWith(
        expect.objectContaining({ customer_name: '山田' })
      )
    );
    // アーカイブにも同じ条件が当たる — 群ごとに違う条件だと同じ画面が 2 つの母集合を主張する
    await waitFor(() =>
      expect(mockedOrderApi.listArchive).toHaveBeenLastCalledWith(
        expect.objectContaining({ customer_name: '山田' })
      )
    );
  });

  it('並び替えの向きを変えると、その条件で取り直すこと', async () => {
    render(<OrderListPage />);
    await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalled());

    fireEvent.click(screen.getByRole('button', { name: /昇順/ }));

    // 取り直さない形だと「並び替えても一覧が動かない」退行が静かに通る
    await waitFor(() =>
      expect(mockedOrderApi.listWorkQueue).toHaveBeenLastCalledWith(
        expect.objectContaining({ sort_key: 'BUSINESS_DATE', desc: true })
      )
    );
    await waitFor(() =>
      expect(mockedOrderApi.listArchive).toHaveBeenLastCalledWith(
        expect.objectContaining({ desc: true })
      )
    );
  });
});

describe('検索条件と並び順の URL', () => {
  it('URL の条件で最初から取得し、入力欄と並びにも出すこと（再読込で条件が保たれる）', async () => {
    visit(
      `${ORDERS_PATH}?customer_name=%E5%B1%B1%E7%94%B0&business_date=2026-07-03&sort_key=PAX&desc=true`
    );
    render(<OrderListPage />);

    const expected = {
      customer_name: '山田',
      business_date: '2026-07-03',
      sort_key: 'PAX',
      desc: true,
    };
    await waitFor(() =>
      expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledWith(expect.objectContaining(expected))
    );
    // 既定の条件で一度取ってから取り直す形だと、古い条件の結果が一瞬出る
    expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledTimes(1);
    await waitFor(() =>
      expect(mockedOrderApi.listArchive).toHaveBeenCalledWith(expect.objectContaining(expected))
    );
    expect(screen.getByLabelText('お客様名')).toHaveValue('山田');
    expect(screen.getByLabelText('営業日')).toHaveValue('2026-07-03');
    expect(screen.getByRole('button', { name: /降順/ })).toBeInTheDocument();
  });

  it('検索と並び替えは条件を URL へ積み、既定値は query に書かないこと', async () => {
    render(<OrderListPage />);
    await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalled());

    fireEvent.change(screen.getByLabelText('お客様名'), { target: { value: '山田' } });
    fireEvent.click(screen.getByRole('button', { name: '検索' }));
    expect(currentUrl()).toBe(`${ORDERS_PATH}?customer_name=%E5%B1%B1%E7%94%B0`);
    await waitFor(() =>
      expect(mockedOrderApi.listWorkQueue).toHaveBeenLastCalledWith(
        expect.objectContaining({ customer_name: '山田' })
      )
    );

    fireEvent.click(screen.getByRole('button', { name: /昇順/ }));
    expect(currentUrl()).toBe(`${ORDERS_PATH}?customer_name=%E5%B1%B1%E7%94%B0&desc=true`);
    await waitFor(() => expect(screen.getByRole('button', { name: /降順/ })).toBeInTheDocument());

    fireEvent.click(screen.getByRole('button', { name: 'クリア' }));
    expect(currentUrl()).toBe(`${ORDERS_PATH}?desc=true`);
    expect(pushState).toHaveBeenCalledTimes(3);
  });

  it('検索の直後、描画が URL に追いつく前に並びを変えても、送った検索語を失わないこと', async () => {
    render(<OrderListPage />);
    await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalled());

    fireEvent.change(screen.getByLabelText('お客様名'), { target: { value: '山田' } });
    fireEvent.click(screen.getByRole('button', { name: '検索' }));
    fireEvent.click(screen.getByRole('button', { name: /昇順/ }));

    expect(currentUrl()).toBe(`${ORDERS_PATH}?customer_name=%E5%B1%B1%E7%94%B0&desc=true`);
    await waitFor(() =>
      expect(mockedOrderApi.listWorkQueue).toHaveBeenLastCalledWith(
        expect.objectContaining({ customer_name: '山田', desc: true })
      )
    );
  });

  it('戻る・進むで URL が変わると、その条件で取り直し入力欄も追従すること', async () => {
    visit(`${ORDERS_PATH}?customer_name=%E5%B1%B1%E7%94%B0`);
    render(<OrderListPage />);
    await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledTimes(1));

    act(() => visit(`${ORDERS_PATH}?customer_name=%E4%BD%90%E8%97%A4&sort_key=PAX`));

    await waitFor(() =>
      expect(mockedOrderApi.listWorkQueue).toHaveBeenLastCalledWith(
        expect.objectContaining({ customer_name: '佐藤', sort_key: 'PAX', desc: false })
      )
    );
    await waitFor(() =>
      expect(mockedOrderApi.listArchive).toHaveBeenLastCalledWith(
        expect.objectContaining({ customer_name: '佐藤', sort_key: 'PAX' })
      )
    );
    expect(screen.getByLabelText('お客様名')).toHaveValue('佐藤');

    act(() => visit(ORDERS_PATH));

    await waitFor(() =>
      expect(mockedOrderApi.listWorkQueue).toHaveBeenLastCalledWith(
        expect.objectContaining({ customer_name: undefined, sort_key: 'BUSINESS_DATE' })
      )
    );
    expect(screen.getByLabelText('お客様名')).toHaveValue('');
  });

  it('並びだけを変えても、未適用の入力は捨てないこと', async () => {
    render(<OrderListPage />);
    await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalled());

    fireEvent.change(screen.getByLabelText('お客様名'), { target: { value: '山' } });
    fireEvent.click(screen.getByRole('button', { name: /昇順/ }));

    await waitFor(() =>
      expect(mockedOrderApi.listWorkQueue).toHaveBeenLastCalledWith(
        expect.objectContaining({ customer_name: undefined, desc: true })
      )
    );
    expect(screen.getByLabelText('お客様名')).toHaveValue('山');
  });

  it('条件を変えずに検索を押すと、履歴を積まずに作業キューを取り直すこと', async () => {
    visit(`${ORDERS_PATH}?customer_name=%E5%B1%B1%E7%94%B0`);
    render(<OrderListPage />);
    await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledTimes(1));

    fireEvent.click(screen.getByRole('button', { name: '検索' }));

    await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledTimes(2));
    expect(mockedOrderApi.listWorkQueue).toHaveBeenLastCalledWith(
      expect.objectContaining({ customer_name: '山田', page: 0 })
    );
    expect(pushState).not.toHaveBeenCalled();
  });

  it.each(['2026-02-30', '2026-13-01', '2026-01-32'])(
    '暦に無い日付（%s）は既定へ倒して取得すること',
    async businessDate => {
      visit(`${ORDERS_PATH}?business_date=${businessDate}`);
      render(<OrderListPage />);

      await waitFor(() =>
        expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledWith(
          expect.objectContaining({ business_date: undefined })
        )
      );
    }
  );

  it('URL の不正な並び・日付は既定へ倒して取得すること', async () => {
    visit(`${ORDERS_PATH}?sort_key=DROP&desc=yes&business_date=2026-13`);
    render(<OrderListPage />);

    await waitFor(() =>
      expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledWith(
        expect.objectContaining({
          sort_key: 'BUSINESS_DATE',
          desc: false,
          business_date: undefined,
        })
      )
    );
  });
});

describe('カード内の取消（二段）', () => {
  it('取消を押すと理由の入力に変わり、理由が空のまま実行すると欄の傍が理由を求めること', async () => {
    stubQueue(confirmedOrder());
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '取消' }));

    // 検証で押せなくしない — 灰色のボタンは何が足りないかを言わない（DESIGN.md）
    fireEvent.click(screen.getByRole('button', { name: '取消する' }));

    expect(await screen.findByText('取消の理由を入力してください')).toBeInTheDocument();
    expect(mockedOrderApi.cancel).not.toHaveBeenCalled();
  });

  it('空白だけの理由も「書いていない」と同じに扱うこと', async () => {
    stubQueue(confirmedOrder());
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '取消' }));
    fireEvent.change(screen.getByLabelText('取消の理由'), { target: { value: '   ' } });
    fireEvent.click(screen.getByRole('button', { name: '取消する' }));

    expect(await screen.findByText('取消の理由を入力してください')).toBeInTheDocument();
    expect(mockedOrderApi.cancel).not.toHaveBeenCalled();
  });

  it('理由を添えて取消すと専用の口を叩き、その受注が群から外れること', async () => {
    stubQueue(confirmedOrder());
    mockedOrderApi.cancel.mockResolvedValue(undefined);
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '取消' }));
    fireEvent.change(screen.getByLabelText('取消の理由'), { target: { value: '客都合' } });
    stubQueue();
    fireEvent.click(screen.getByRole('button', { name: '取消する' }));

    await waitFor(() =>
      expect(mockedOrderApi.cancel).toHaveBeenCalledWith('o1', 5, { reason: '客都合' })
    );
    await waitFor(() => expect(screen.queryByText('山田太郎')).not.toBeInTheDocument());
    expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledTimes(2);
  });

  it('取消の版が古ければ作業キューを取り直し、理由を残したまま取り直した版で送り直せること', async () => {
    stubQueue(confirmedOrder());
    mockedOrderApi.cancel
      .mockRejectedValueOnce({
        response: { status: 412, data: { error: '他の操作と競合しました' } },
      })
      .mockResolvedValue(undefined);
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '取消' }));
    fireEvent.change(screen.getByLabelText('取消の理由'), { target: { value: '客都合' } });
    let arrive: (page: Awaited<ReturnType<typeof orderApi.listWorkQueue>>) => void = () => {};
    mockedOrderApi.listWorkQueue.mockReturnValueOnce(
      new Promise(resolve => {
        arrive = resolve;
      })
    );
    fireEvent.click(screen.getByRole('button', { name: '取消する' }));

    // 取り直すのは版を運ぶ作業キュー。取り直し終えるまで、古い版のまま送り直させない
    await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalledTimes(2));
    expect(notify.warning).toHaveBeenCalledWith(
      '受注が他の操作で更新されていたため、取消していません。最新の内容を読み込みます'
    );
    expect(screen.getByRole('button', { name: '取消する' })).toBeDisabled();
    await act(async () =>
      arrive({ rows: [confirmedOrder({ version: 6 })], page: 0, pageCount: 1, total: 1 })
    );

    expect(screen.getByLabelText('取消の理由')).toHaveValue('客都合');
    await waitFor(() => expect(screen.getByRole('button', { name: '取消する' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: '取消する' }));
    await waitFor(() =>
      expect(mockedOrderApi.cancel).toHaveBeenLastCalledWith('o1', 6, { reason: '客都合' })
    );
  });

  it('取消の版が古く、作業キューの取り直しにも失敗しても、再試行で同じ受注が戻れば理由の続きから送り直せること', async () => {
    stubQueue(confirmedOrder());
    mockedOrderApi.cancel
      .mockRejectedValueOnce({
        response: { status: 412, data: { error: '他の操作と競合しました' } },
      })
      .mockResolvedValue(undefined);
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '取消' }));
    fireEvent.change(screen.getByLabelText('取消の理由'), { target: { value: '客都合' } });
    mockedOrderApi.listWorkQueue.mockRejectedValueOnce(new Error('boom'));
    fireEvent.click(screen.getByRole('button', { name: '取消する' }));

    // 取得に失敗するとカードごと外れる。理由は一覧の側が持つ
    expect(await screen.findByText('受注を取得できませんでした。')).toBeInTheDocument();
    mockedOrderApi.listWorkQueue.mockResolvedValue({
      rows: [confirmedOrder({ version: 6 })],
      page: 0,
      pageCount: 1,
      total: 1,
    });
    fireEvent.click(screen.getByRole('button', { name: '再試行' }));

    expect(await screen.findByLabelText('取消の理由')).toHaveValue('客都合');
    fireEvent.click(screen.getByRole('button', { name: '取消する' }));
    await waitFor(() =>
      expect(mockedOrderApi.cancel).toHaveBeenLastCalledWith('o1', 6, { reason: '客都合' })
    );
  });

  it('やめるを押すと理由を捨てて元の操作に戻ること', async () => {
    stubQueue(confirmedOrder());
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '取消' }));
    fireEvent.change(screen.getByLabelText('取消の理由'), { target: { value: '書きかけ' } });
    fireEvent.click(screen.getByRole('button', { name: 'やめる' }));

    expect(screen.queryByLabelText('取消の理由')).not.toBeInTheDocument();
    expect(mockedOrderApi.cancel).not.toHaveBeenCalled();
  });
});

describe('一覧からの編集', () => {
  it('編集は一覧の中で開かず、受注 1 件の編集ページへ送ること', async () => {
    stubQueue(confirmedOrder());
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: '編集' }));

    // 17 欄の編集面は顧客側と同じく専用の頁が持つ。一覧が担うのはそこへの導線だけ
    expect(mockPush).toHaveBeenCalledWith('/store/1/orders/o1/edit');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });
});

describe('アーカイブ', () => {
  it('たたまれた状態では行を出さず、開くと結末を名乗ること', async () => {
    mockedOrderApi.listArchive.mockImplementation(async params =>
      params.statuses[0] === 'CANCELLED'
        ? {
            rows: [
              archivedOrder({
                id: 'x1',
                status: 'CANCELLED',
                cancelled_reason: '客都合。当日夕方に連絡あり',
                cancelled_by_name: '田中店長',
                cancelled_at: '2026-07-03T17:42:00+09:00',
              }),
            ],
            page: 0,
            pageCount: 1,
            total: 1,
          }
        : EMPTY_ARCHIVE
    );
    render(<OrderListPage />);

    const toggle = await screen.findByRole('button', { name: /取消 \d+ 件/ });
    expect(screen.queryByText(/客都合。当日夕方に連絡あり/)).not.toBeInTheDocument();

    fireEvent.click(toggle);

    // 結末を確かめるために詳細を開かなくて済むよう、行が理由・実行者・時刻を名乗る
    expect(await screen.findByText(/客都合。当日夕方に連絡あり/)).toBeInTheDocument();
    expect(screen.getByText(/田中店長/)).toBeInTheDocument();
    // 時刻は閲覧者の時間帯へ直して出す。応答の文字列を切って出すと、末尾の +09:00 が落ちた壁時計が
    // そのまま日本時間の顔をして並ぶ（実行環境の時間帯に依らないよう、切った形が無いことで見る）
    expect(screen.queryByText(/2026-07-03 17:42/)).not.toBeInTheDocument();
  });

  it('受注が移ってきた群を取り直すこと', async () => {
    stubQueue(confirmedOrder());
    mockedOrderApi.cancel.mockResolvedValue(undefined);
    render(<OrderListPage />);

    // 起動時に 2 群ぶん取りに行く。ここから増えた分がアーカイブの取り直し
    await waitFor(() => expect(mockedOrderApi.listArchive).toHaveBeenCalledTimes(2));

    fireEvent.click(await screen.findByRole('button', { name: '取消' }));
    fireEvent.change(screen.getByLabelText('取消の理由'), { target: { value: '客都合' } });
    fireEvent.click(screen.getByRole('button', { name: '取消する' }));

    // 件数の控えはたたんだままでも出ているので、取り直さないと「アーカイブに入ったのか」が
    // 画面のどこからも読めない。取り直すのは行き先の群だけ
    await waitFor(() => expect(mockedOrderApi.listArchive).toHaveBeenCalledTimes(3));
    const [lastCall] = mockedOrderApi.listArchive.mock.calls.slice(-1);
    expect(lastCall[0].statuses).toEqual(['CANCELLED']);
  });

  it('完了アーカイブの日時を閲覧者の時間帯で表示すること', async () => {
    const completedAt = '2026-09-16T00:30:00Z';
    stubArchive(
      'COMPLETED',
      archivedOrder({
        id: 'completed-local',
        status: 'COMPLETED',
        completed_at: completedAt,
      })
    );
    render(<OrderListPage />);
    fireEvent.click(await screen.findByRole('button', { name: /完了/ }));
    expect(
      await screen.findByText(`完了日時: ${new Date(completedAt).toLocaleString('ja-JP')}`)
    ).toBeInTheDocument();
    expect(screen.queryByText(text => text.includes(completedAt))).not.toBeInTheDocument();
  });

  it('完了後訂正の導線は ORDER_CORRECT を持つ人にだけ出ること', async () => {
    // 押せない導線を描くと、訂正の内容を入力し終えてから 403 を受け取ることになる
    stubArchive('COMPLETED', archivedOrder({ id: 'x3', status: 'COMPLETED', total_fee: 28000 }));
    meWith(['ORDER_MANAGE']);
    const withoutPermission = render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: /完了/ }));
    expect(await screen.findByText(/請求 ¥28,000/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /訂正/ })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'ポイント救済' })).toHaveAttribute(
      'href',
      '/store/1/orders/x3/point-rollback'
    );

    withoutPermission.unmount();
    meWith(['ORDER_MANAGE', 'ORDER_CORRECT']);
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: /完了/ }));
    expect(await screen.findByRole('link', { name: /訂正/ })).toHaveAttribute(
      'href',
      '/store/1/orders/x3/correction'
    );
  });

  it('取消済みの行には訂正の導線を出さないこと', async () => {
    // 誤取消の救済は同内容で受注を起こし直すこと。門そのものが取消を受け付けない
    stubArchive('CANCELLED', archivedOrder({ id: 'x4', status: 'CANCELLED' }));
    meWith(['ORDER_MANAGE', 'ORDER_CORRECT']);
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: /取消 \d+ 件/ }));

    expect(await screen.findByText(/山田太郎/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /訂正/ })).not.toBeInTheDocument();
  });

  it('完了の行は会計金額と付与ポイントを名乗ること', async () => {
    mockedOrderApi.listArchive.mockImplementation(async params =>
      params.statuses[0] === 'COMPLETED'
        ? {
            rows: [
              archivedOrder({
                id: 'x2',
                status: 'COMPLETED',
                total_fee: 28000,
                auto_grant_points: 280,
              }),
            ],
            page: 0,
            pageCount: 1,
            total: 1,
          }
        : EMPTY_ARCHIVE
    );
    render(<OrderListPage />);

    fireEvent.click(await screen.findByRole('button', { name: /完了/ }));

    // 合計はポイント控除後の請求額なので、行は「会計」ではなく「請求」と名乗る
    expect(await screen.findByText(/請求 ¥28,000/)).toBeInTheDocument();
    expect(screen.getByText(/付与 280pt/)).toBeInTheDocument();
  });
});

describe('オーダー一覧ページ固有の要素', () => {
  it('見出し（h1）・副題・主アクションのリンク先を備えること', async () => {
    render(<OrderListPage />);

    expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent('オーダー一覧');
    expect(screen.getByRole('link', { name: /新規オーダー登録/ })).toHaveAttribute(
      'href',
      '/store/1/orders/create'
    );
  });
});

describe('新規オーダー登録', () => {
  beforeEach(() => {
    mockedOrderApi.listReceptionists.mockResolvedValue([{ id: 3, display_name: '山田次郎' }]);
    mockedOrderApi.listCastCandidates.mockResolvedValue([{ id: 'cast-1', name: '花子' }]);
  });

  it('受付担当を選ばなければ項目ごと送らないこと（サーバが実行者本人に解決する）', async () => {
    mockedOrderApi.create.mockResolvedValue({
      business_contact_permissions: [],
      ...confirmedOrder(),
      total_duration_minutes: 60,
      total_remuneration: 7000,
      special_services: [],
      fee_lines: [],
    });
    render(<CreateOrderPage />);

    fireEvent.change(screen.getByLabelText('お客様名'), { target: { value: '新規客' } });
    // キャストは必須。候補から選ばずに送ると欄の傍で止まる
    const form = screen.getByRole('button', { name: '登録する' });
    fireEvent.click(form);

    await waitFor(() => expect(screen.getByText(/キャストを候補から選択/)).toBeInTheDocument());
    expect(mockedOrderApi.create).not.toHaveBeenCalled();
  });

  it('受付経路の選択肢に Web 申請を出さないこと', async () => {
    render(<CreateOrderPage />);

    // Web 申請の群（MEMBER_WEB / GUEST_WEB）は予約申請の確定だけが名乗る値（後端も拒否する）
    expect(screen.queryByText('Web 申請')).not.toBeInTheDocument();
  });
});

describe('運営帳票の入口', () => {
  it.each<[PermissionCode]>([['ORDER_MANAGE'], ['OPERATIONAL_REPORT_VIEW']])(
    '片方の権限だけでは入口を表示しない: %s',
    async permission => {
      meWith([permission]);
      render(<OrderListPage />);
      await waitFor(() => expect(mockedOrderApi.listWorkQueue).toHaveBeenCalled());
      expect(screen.queryByRole('link', { name: '運営金額集計' })).not.toBeInTheDocument();
    }
  );
  it('両方の権限で現在店舗の入口を表示する', async () => {
    meWith(['ORDER_MANAGE', 'OPERATIONAL_REPORT_VIEW']);
    render(<OrderListPage />);
    expect(await screen.findByRole('link', { name: '運営金額集計' })).toHaveAttribute(
      'href',
      '/store/1/operational-reports'
    );
  });
});
