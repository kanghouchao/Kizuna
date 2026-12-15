import { confirmPreview } from '../lib/orderTestSupport';
import { LOAD_LATEST_LABEL } from '@/shared/ui';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { notify } from '@/shared/notify';
import OrderCorrectionPage from '../ui/OrderCorrectionPage';
import { INPUT_KEPT_MESSAGE, LATEST_LOADED_MESSAGE, STALE_MESSAGE } from '../ui/orderStaleMessages';
import { Order, orderApi } from '@/entities/order';
import { AxiosError } from 'axios';
import { useMe } from '@/entities/user';
import type { PermissionCode } from '@/entities/user';

jest.mock('@/widgets/admin-shell', () => ({
  DeniedPage: () => <p role="alert">権限の無い画面</p>,
}));
jest.mock('@/entities/user/model/MeContext', () => ({
  ...jest.requireActual('@/entities/user/model/MeContext'),
  useMe: jest.fn(),
}));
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
const allPermissions: PermissionCode[] = [
  'ORDER_MANAGE',
  'ORDER_CORRECT',
  'POINT_ADJUST',
  'CUSTOMER_MANAGE',
];

const mockPush = jest.fn();
let mockStoreId = '1';
let mockParams = { id: 'o1' };

jest.mock('@/entities/order', () => ({
  // 種別表などの定数は実物を通す。丸ごと差し替えると明細の欄が選択肢を組めない
  ...jest.requireActual('@/entities/order'),
  orderApi: {
    ...jest.requireActual('../lib/orderTestSupport').courseApiMocks(),
    get: jest.fn(),
    correct: jest.fn(),
    attribution: jest.fn(),
  },
}));

jest.mock('next/navigation', () => ({
  useRouter: () => ({ push: mockPush, back: jest.fn() }),
  useParams: () => mockParams,
}));
jest.mock('@/entities/user', () => ({
  ...jest.requireActual('@/entities/user'),
  useCurrentStoreId: () => mockStoreId,
  useStoreContext: () => ({
    stores: [{ id: 1, name: 'テスト店舗' }],
    currentStoreId: mockStoreId,
    currentStore: { id: 1, name: 'テスト店舗' },
    loadFailed: false,
    reload: jest.fn(),
  }),
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedOrderApi = orderApi as jest.Mocked<typeof orderApi>;

/** 完了した受注 1 件。ポイント利用の行は完了処理が書いた記録で、門内でも編集できない。 */
function completedOrder(overrides: Partial<Order> = {}): Order {
  return {
    business_contact_permissions: [],
    completion_invalidated: false,
    accrued_remuneration: 0,
    requires_attention: false,
    unresolved_special_service_count: 0,
    special_services: [],
    id: 'o1',
    business_date: '2026-08-20',
    customer_id: 'c1',
    customer_name: '山田太郎',
    status: 'COMPLETED',
    version: 7,
    total_duration_minutes: 60,
    total_remuneration: 7000,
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
      name: '60 分コース',
      duration_minutes: 60,
    },
    actual_arrival_time: '19:35:00',
    total_fee: 11900,
    auto_grant_points: 120,
    fee_lines: [
      {
        kind: 'BASE_COURSE',
        name: '60 分コース',
        amount: 12000,
        remuneration: 0,
        system_owned: false,
      },
      { kind: 'CREDIT_SURCHARGE', name: '追加', amount: 0, remuneration: 0, system_owned: false },
      {
        kind: 'POINT_REDEMPTION',
        name: 'ポイント利用',
        amount: 100,
        remuneration: 0,
        system_owned: true,
      },
    ],
    ...overrides,
  };
}

/** 完了時に会員へ帰属した受注の現況。差額の手当ての宛先はこの記録が持つ会員。 */
const ATTRIBUTED = { id: 1, attributed: true, member_code: '123456789012' };

beforeEach(() => {
  jest.clearAllMocks();
  meWith(allPermissions);
  mockStoreId = '1';
  mockParams = { id: 'o1' };
  mockedOrderApi.attribution.mockResolvedValue(ATTRIBUTED);
});

describe('完了後訂正のページ', () => {
  it('三組の全量を送り、送らなかった欄は空として運ぶこと', async () => {
    mockedOrderApi.get.mockResolvedValue(completedOrder());
    mockedOrderApi.correct.mockResolvedValue({
      correction_id: 'corr1',
      order_id: 'o1',
      store_id: 1,
      business_date: '2026-08-20',
      completed_at: '2026-08-21T01:00:00+09:00',
      corrected_at: '2026-08-22T09:00:00+09:00',
      corrected_by: 7,
      reason: '訂正',
      before_version: 7,
      after_version: 8,
      previous_accrued_remuneration: 7000,
      accrued_remuneration: 8000,
      previous_total_remuneration: 0,
      total_remuneration: 0,
      previous_total_duration_minutes: 60,
      total_duration_minutes: 60,
      previous_fee_lines: [],
      fee_lines: [],
      previous_special_services: [],
      special_services: [],
      previous_total_fee: 11900,
      total_fee: 17900,
    });
    render(<OrderCorrectionPage />);

    await waitFor(() => expect(screen.getByLabelText('実際の到着')).toHaveValue('19:35'));
    fireEvent.change(screen.getByLabelText('実際の終了'), { target: { value: '22:40' } });
    fireEvent.change(screen.getByLabelText('明細1の金額'), { target: { value: '18000' } });
    fireEvent.change(screen.getByLabelText('理由'), { target: { value: 'コースの取り違え' } });
    fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
    await confirmPreview();

    await waitFor(() => expect(mockedOrderApi.correct).toHaveBeenCalled());
    // 訂正は選択した条件と編集可能明細の全量を運ぶ。
    // 開いた時点の版を If-Match で返す。読み直さずに送ると、間に挟まった別の訂正を黙って巻き戻す
    expect(mockedOrderApi.correct).toHaveBeenCalledWith('o1', 7, {
      reason: 'コースの取り違え',
      actual_arrival_time: '19:35:00',
      actual_end_time: '22:40:00',
      confirmation_token: 'confirmed',
      course_revision_id: undefined,
      special_service_revision_ids: [],
      // ポイント利用の行は送らない（システム専有で、混ぜるとサーバが撥ねる）
      fee_lines: [{ kind: 'CREDIT_SURCHARGE', name: '追加', amount: 18000 }],
    });
    expect(notify.success).toHaveBeenCalledWith('受注を訂正しました');
  });

  it('会計金額の前後と、付与が動かないこと・どの会員の台帳を見るかを名乗ること', async () => {
    mockedOrderApi.get.mockResolvedValue(completedOrder());
    mockedOrderApi.correct.mockResolvedValue({
      correction_id: 'corr1',
      order_id: 'o1',
      store_id: 1,
      business_date: '2026-08-20',
      completed_at: '2026-08-21T01:00:00+09:00',
      corrected_at: '2026-08-22T09:00:00+09:00',
      corrected_by: 7,
      reason: '訂正',
      before_version: 7,
      after_version: 8,
      previous_accrued_remuneration: 7000,
      accrued_remuneration: 8000,
      previous_total_remuneration: 0,
      total_remuneration: 0,
      previous_total_duration_minutes: 60,
      total_duration_minutes: 60,
      previous_fee_lines: [],
      fee_lines: [],
      previous_special_services: [],
      special_services: [],
      previous_total_fee: 11900,
      total_fee: 17900,
    });
    render(<OrderCorrectionPage />);
    await waitFor(() => expect(screen.getByLabelText('実際の到着')).toHaveValue('19:35'));

    fireEvent.change(screen.getByLabelText('理由'), { target: { value: '金額の誤記' } });
    fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
    await confirmPreview();

    // 差額を黙って出すだけだと「反映漏れ」に見える。動かない理由と行き先を同じ面に置く
    // 動いたのは会計金額だけ。差額も手当ての導線も出さない（門と手当てを結ぶ線が無いため）
    expect(await screen.findByText(/¥11,900 → ¥17,900/)).toBeInTheDocument();
    expect(screen.getByText(/この訂正では動きません/)).toBeInTheDocument();
    // どの会員の台帳を見ればよいかまでは名乗る。宛先は帰属記録が持つ会員で、顧客の現会員ではない
    expect(screen.getByText(/会員コード 123456789012/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /ポイントを調整/ })).not.toBeInTheDocument();
  });

  it('会員に帰属していない受注では差額も手当ての導線も出さないこと', async () => {
    // 帰属していない受注の付与 0pt は「少なく付いた付与」ではなく「付与が存在しない」。差額を出すと
    // 宛先の無い手動調整へ誘う
    mockedOrderApi.get.mockResolvedValue(completedOrder({ auto_grant_points: 0 }));
    mockedOrderApi.attribution.mockResolvedValue({ attributed: false });
    mockedOrderApi.correct.mockResolvedValue({
      correction_id: 'corr1',
      order_id: 'o1',
      store_id: 1,
      business_date: '2026-08-20',
      completed_at: '2026-08-21T01:00:00+09:00',
      corrected_at: '2026-08-22T09:00:00+09:00',
      corrected_by: 7,
      reason: '訂正',
      before_version: 7,
      after_version: 8,
      previous_accrued_remuneration: 7000,
      accrued_remuneration: 8000,
      previous_total_remuneration: 0,
      total_remuneration: 0,
      previous_total_duration_minutes: 60,
      total_duration_minutes: 60,
      previous_fee_lines: [],
      fee_lines: [],
      previous_special_services: [],
      special_services: [],
      previous_total_fee: 11900,
      total_fee: 17900,
    });
    render(<OrderCorrectionPage />);
    await waitFor(() => expect(screen.getByLabelText('実際の到着')).toHaveValue('19:35'));

    fireEvent.change(screen.getByLabelText('理由'), { target: { value: '金額の誤記' } });
    fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
    await confirmPreview();

    expect(await screen.findByText(/動くポイントはありません/)).toBeInTheDocument();
    // 未申領の伝票は完了時点の会計で凍結した額を後から付与する。「動かない」と言い切らない
    expect(screen.getByText(/完了時点の会計に基づく額です/)).toBeInTheDocument();
    expect(screen.queryByText(/会員コード/)).not.toBeInTheDocument();
    // 訂正そのものは成立しているので、金額の変化は名乗る
    expect(screen.getByText(/¥11,900 → ¥17,900/)).toBeInTheDocument();
  });

  it('帰属の現況を読めなければ手当ての案内を出す側へ倒すこと', async () => {
    // 「動くポイントはありません」と誤って言い切ると、実際に残った誤付与に気づく機会が消える
    mockedOrderApi.get.mockResolvedValue(completedOrder());
    mockedOrderApi.attribution.mockRejectedValue(new Error('boom'));
    mockedOrderApi.correct.mockResolvedValue({
      correction_id: 'corr1',
      order_id: 'o1',
      store_id: 1,
      business_date: '2026-08-20',
      completed_at: '2026-08-21T01:00:00+09:00',
      corrected_at: '2026-08-22T09:00:00+09:00',
      corrected_by: 7,
      reason: '訂正',
      before_version: 7,
      after_version: 8,
      previous_accrued_remuneration: 7000,
      accrued_remuneration: 8000,
      previous_total_remuneration: 0,
      total_remuneration: 0,
      previous_total_duration_minutes: 60,
      total_duration_minutes: 60,
      previous_fee_lines: [],
      fee_lines: [],
      previous_special_services: [],
      special_services: [],
      previous_total_fee: 11900,
      total_fee: 17900,
    });
    render(<OrderCorrectionPage />);
    await waitFor(() => expect(screen.getByLabelText('実際の到着')).toHaveValue('19:35'));

    fireEvent.change(screen.getByLabelText('理由'), { target: { value: '金額の誤記' } });
    fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
    await confirmPreview();

    // 読めなければ帰属している側へ倒す（「動くポイントはありません」と誤って言い切らない）
    expect(await screen.findByText(/この訂正では動きません/)).toBeInTheDocument();
    expect(screen.getByText(/会員コード 不明/)).toBeInTheDocument();
  });

  it.each([['送った版が古い 412', 412, { error: '他の操作と競合しました' }]])(
    '%s では通知して入力を残し、読み込むと最新の内容でフォームを組み直すこと',
    async (_name, status, data) => {
      // 読み込まないと画面は古い版を持ったままで、その場の再送は何度でも 412 になる（死に筋）
      mockedOrderApi.get.mockResolvedValueOnce(completedOrder()).mockResolvedValue(
        completedOrder({
          version: 9,
          total_duration_minutes: 60,
          total_remuneration: 7000,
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
            name: '90 分コース',
          },
        })
      );
      mockedOrderApi.correct.mockRejectedValue(
        new AxiosError('conflict', undefined, undefined, undefined, {
          status,
          data,
          statusText: 'Conflict',
          headers: {},
          config: { headers: undefined as never },
        })
      );
      render(<OrderCorrectionPage />);
      await waitFor(() => expect(screen.getByText(/採用済み: 60 分コース/)).toBeInTheDocument());

      fireEvent.change(screen.getByLabelText('理由'), { target: { value: '金額の誤記' } });
      fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
      await confirmPreview();

      const load = await screen.findByRole('button', { name: LOAD_LATEST_LABEL });
      expect(notify.warning).toHaveBeenCalledWith(STALE_MESSAGE);
      // busy が戻るまで、送信ボタンは「…中」を名乗る。名前が戻るのを待ってから位置を見る
      const submit = await screen.findByRole('button', { name: '訂正する' });
      expect(submit.closest('form')).toContainElement(load);
      // 自動では取り直さない。入力は操作者が読み込みを選ぶまで画面に残り、訂正は押せない
      expect(mockedOrderApi.get).toHaveBeenCalledTimes(1);
      expect(screen.getByLabelText('理由')).toHaveValue('金額の誤記');
      expect(await screen.findByRole('button', { name: '訂正する' })).toBeDisabled();

      await waitFor(() => expect(load).toBeEnabled());
      fireEvent.click(load);
      await waitFor(() => expect(notify.success).toHaveBeenCalledWith(LATEST_LOADED_MESSAGE));
      // 取り直した値で播き直る。入力は破棄され、頁は開いたまま
      await waitFor(() => expect(screen.getByText(/採用済み: 90 分コース/)).toBeInTheDocument());
      await waitFor(() =>
        expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument()
      );
      expect(screen.getByLabelText('理由')).toHaveValue('');
      expect(await screen.findByRole('button', { name: '訂正する' })).toBeInTheDocument();
      expect(notify.error).not.toHaveBeenCalled();
    }
  );

  // 版の照合を通った後の、受注が変わっていない拒否。入力を捨てさせない
  it('理由の付かない 409 はサーバの文言を出し、入力を残したまま版を取り直すこと', async () => {
    const message = 'この受注は現在の状態では処理できません';
    mockedOrderApi.get.mockResolvedValue(completedOrder());
    mockedOrderApi.correct.mockRejectedValueOnce({
      response: { status: 409, data: { error: message } },
    });
    render(<OrderCorrectionPage />);
    await waitFor(() => expect(screen.getByText(/採用済み: 60 分コース/)).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText('理由'), { target: { value: '金額の誤記' } });
    fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
    await confirmPreview();

    await waitFor(() => expect(notify.error).toHaveBeenCalledWith(message));
    expect(notify.warning).not.toHaveBeenCalled();
    await waitFor(() => expect(notify.success).toHaveBeenCalledWith(INPUT_KEPT_MESSAGE));
    expect(mockedOrderApi.get).toHaveBeenCalledTimes(2);
    expect(screen.getByLabelText('理由')).toHaveValue('金額の誤記');
    expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
    expect(await screen.findByRole('button', { name: '訂正する' })).toBeEnabled();
  });

  it('訂正の 404 でも受注が残っていれば、入力を残して取り直し、取り直し終えるまで再送できないこと', async () => {
    const message = '参照先が見つかりません';
    let settle!: (order: Order) => void;
    mockedOrderApi.get.mockResolvedValueOnce(completedOrder()).mockReturnValueOnce(
      new Promise<Order>(resolve => {
        settle = resolve;
      })
    );
    mockedOrderApi.correct.mockRejectedValueOnce({
      response: { status: 404, data: { error: message } },
    });
    render(<OrderCorrectionPage />);
    await waitFor(() => expect(screen.getByText(/採用済み: 60 分コース/)).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText('理由'), { target: { value: '金額の誤記' } });
    fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
    await confirmPreview();

    await waitFor(() => expect(mockedOrderApi.get).toHaveBeenCalledTimes(2));
    expect(screen.getByLabelText('理由')).toHaveValue('金額の誤記');
    expect(await screen.findByRole('button', { name: '訂正中...' })).toBeDisabled();
    expect(mockedOrderApi.correct).toHaveBeenCalledTimes(1);
    expect(notify.error).toHaveBeenCalledWith(message);

    await act(async () => settle(completedOrder({ version: 9 })));
    await waitFor(() => expect(screen.getByRole('button', { name: '訂正する' })).toBeEnabled());
    expect(screen.getByLabelText('理由')).toHaveValue('金額の誤記');
    expect(notify.success).toHaveBeenCalledWith(INPUT_KEPT_MESSAGE);
    expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
    await confirmPreview();
    await waitFor(() => expect(mockedOrderApi.correct).toHaveBeenCalledTimes(2));
    expect(mockedOrderApi.correct).toHaveBeenLastCalledWith(
      'o1',
      9,
      expect.objectContaining({ reason: '金額の誤記' })
    );
  });

  it('理由の無い訂正は送らないこと', async () => {
    mockedOrderApi.get.mockResolvedValue(completedOrder());
    render(<OrderCorrectionPage />);
    await waitFor(() => expect(screen.getByLabelText('実際の到着')).toHaveValue('19:35'));

    // 空白だけの理由も「書いていない」と同じ。確定した記録を動かす根拠がそこにしか残らない
    fireEvent.change(screen.getByLabelText('理由'), { target: { value: '   ' } });
    fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
    await confirmPreview();

    await waitFor(() =>
      expect(screen.getByText('訂正の理由を入力してください')).toBeInTheDocument()
    );
    expect(mockedOrderApi.correct).not.toHaveBeenCalled();
  });

  it('完了していない受注には欄を出さず、理由を名乗ること', async () => {
    // 欄を出してから 400 を返すと、入力し終えてから拒否を受け取ることになる
    mockedOrderApi.get.mockResolvedValue(completedOrder({ status: 'CANCELLED' }));
    render(<OrderCorrectionPage />);

    expect(await screen.findByText(/完了した受注だけが訂正できます/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '訂正する' })).not.toBeInTheDocument();
  });
});

test('対象変更直後から旧フォームを隠し、新しい詳細で初期化する', async () => {
  let resolve!: (order: Order) => void;
  mockedOrderApi.get.mockResolvedValueOnce(completedOrder()).mockReturnValueOnce(
    new Promise(done => {
      resolve = done;
    })
  );
  const { rerender } = render(<OrderCorrectionPage />);
  await screen.findByText(/採用済み:/);
  mockStoreId = '2';
  mockParams = { id: 'o2' };
  rerender(<OrderCorrectionPage />);
  expect(screen.queryByText(/採用済み:/)).not.toBeInTheDocument();
  await act(async () =>
    resolve(
      completedOrder({
        id: 'o2',
        pax: 8,
        total_duration_minutes: 60,
        total_remuneration: 7000,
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
          duration_minutes: 90,
        },
      })
    )
  );
  expect(await screen.findByText(/採用済み:.*90分/)).toBeInTheDocument();
});

test('最新の読み込み中は編集を止め、失敗したら再試行を出して読み込みの完了を伝えない', async () => {
  let reject!: (error: unknown) => void;
  mockedOrderApi.get.mockResolvedValueOnce(completedOrder()).mockReturnValueOnce(
    new Promise((_, fail) => {
      reject = fail;
    })
  );
  mockedOrderApi.correct.mockRejectedValueOnce({
    response: { status: 412, data: { error: '他の操作と競合しました' } },
  });
  render(<OrderCorrectionPage />);
  fireEvent.change(await screen.findByLabelText('理由'), { target: { value: '変更理由' } });
  fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
  await confirmPreview();
  const load = await screen.findByRole('button', { name: LOAD_LATEST_LABEL });
  // 書き込みの後始末が済むまでは押せない
  await waitFor(() => expect(load).toBeEnabled());
  fireEvent.click(load);
  await waitFor(() => expect(mockedOrderApi.get).toHaveBeenCalledTimes(2));
  expect(screen.queryByLabelText('理由')).not.toBeInTheDocument();
  await act(async () => reject(new Error('network')));
  expect(screen.getByText('受注を取得できませんでした。')).toBeInTheDocument();
  // フォームごと失敗の表示に替わる。入力はもう無いので、口は再試行だけ
  expect(screen.getByRole('button', { name: '再試行' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
  expect(notify.success).not.toHaveBeenCalledWith(LATEST_LOADED_MESSAGE);
});

test('訂正後の帰属取得中に別対象へ移ると、古い通知と結果を出さない', async () => {
  let resolve!: (value: typeof ATTRIBUTED) => void;
  mockedOrderApi.get.mockResolvedValue(completedOrder());
  mockedOrderApi.correct.mockResolvedValueOnce({
    correction_id: 'corr1',
    order_id: 'o1',
    store_id: 1,
    business_date: '2026-08-20',
    completed_at: '2026-08-21T01:00:00+09:00',
    corrected_at: '2026-08-22T09:00:00+09:00',
    corrected_by: 7,
    reason: '訂正',
    before_version: 7,
    after_version: 8,
    previous_accrued_remuneration: 7000,
    accrued_remuneration: 8000,
    previous_total_remuneration: 0,
    total_remuneration: 0,
    previous_total_duration_minutes: 60,
    total_duration_minutes: 60,
    previous_fee_lines: [],
    fee_lines: [],
    previous_special_services: [],
    special_services: [],
    previous_total_fee: 100,
    total_fee: 200,
  });
  mockedOrderApi.attribution.mockReturnValueOnce(
    new Promise(done => {
      resolve = done;
    })
  );
  const { rerender } = render(<OrderCorrectionPage />);
  fireEvent.change(await screen.findByLabelText('理由'), { target: { value: '変更理由' } });
  fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
  await confirmPreview();
  await waitFor(() => expect(mockedOrderApi.attribution).toHaveBeenCalled());
  expect(notify.success).toHaveBeenCalledWith('受注を訂正しました');
  jest.mocked(notify.success).mockClear();
  mockStoreId = '1';
  mockParams = { id: 'o2' };
  rerender(<OrderCorrectionPage />);
  await act(async () => resolve(ATTRIBUTED));
  expect(notify.success).not.toHaveBeenCalled();
  expect(screen.queryByText('訂正しました')).not.toBeInTheDocument();
});

test('帰属取得が未着でも訂正成功を通知し、詳細を更新して編集を再開する', async () => {
  let resolve!: (value: typeof ATTRIBUTED) => void;
  mockedOrderApi.get.mockResolvedValue(completedOrder({ version: 8 }));
  mockedOrderApi.correct.mockResolvedValueOnce({
    correction_id: 'corr1',
    order_id: 'o1',
    store_id: 1,
    business_date: '2026-08-20',
    completed_at: '2026-08-21T01:00:00+09:00',
    corrected_at: '2026-08-22T09:00:00+09:00',
    corrected_by: 7,
    reason: '訂正',
    before_version: 7,
    after_version: 8,
    previous_accrued_remuneration: 7000,
    accrued_remuneration: 8000,
    previous_total_remuneration: 0,
    total_remuneration: 0,
    previous_total_duration_minutes: 60,
    total_duration_minutes: 60,
    previous_fee_lines: [],
    fee_lines: [],
    previous_special_services: [],
    special_services: [],
    previous_total_fee: 100,
    total_fee: 200,
  });
  mockedOrderApi.attribution.mockReturnValueOnce(
    new Promise(done => {
      resolve = done;
    })
  );
  render(<OrderCorrectionPage />);
  fireEvent.change(await screen.findByLabelText('理由'), { target: { value: '変更理由' } });
  fireEvent.click(screen.getByRole('button', { name: '訂正する' }));
  await confirmPreview();
  await waitFor(() => expect(mockedOrderApi.attribution).toHaveBeenCalled());
  expect(notify.success).toHaveBeenCalledWith('受注を訂正しました');
  await waitFor(() => expect(mockedOrderApi.get).toHaveBeenCalledTimes(2));
  expect(await screen.findByText('訂正しました')).toBeInTheDocument();
  await waitFor(() => expect(screen.getByRole('button', { name: '訂正する' })).toBeEnabled());
  await act(async () => resolve(ATTRIBUTED));
  expect(screen.getByText(/会員コード 123456789012/)).toBeInTheDocument();
  expect(notify.success).toHaveBeenCalledTimes(1);
});

it('訂正権限がない利用者には詳細も編集フォームも取得・表示しない', async () => {
  meWith([]);
  render(<OrderCorrectionPage />);
  expect(await screen.findByRole('alert')).toHaveTextContent('権限の無い画面');
  expect(mockedOrderApi.get).not.toHaveBeenCalled();
  expect(screen.queryByRole('button', { name: '訂正を保存' })).not.toBeInTheDocument();
});
