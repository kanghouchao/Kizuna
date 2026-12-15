import { useMe } from '@/entities/user';
import { LOAD_LATEST_LABEL } from '@/shared/ui';
import type { PermissionCode } from '@/entities/user';
import { confirmPreview } from '../lib/orderTestSupport';
import { startTransition } from 'react';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import OrderEditPage from '../ui/OrderEditPage';
import { INPUT_KEPT_MESSAGE, LATEST_LOADED_MESSAGE, STALE_MESSAGE } from '../ui/orderStaleMessages';
import { Order, orderApi } from '@/entities/order';

import { mediumApi } from '@/entities/medium';
import { notify } from '@/shared/notify';
const mockPush = jest.fn();
let mockStoreId = '1';
let mockParams = { id: 'o1' };

jest.mock('@/entities/order', () => ({
  // 種別表などの定数は実物を通す。丸ごと差し替えると明細の欄が選択肢を組めない
  ...jest.requireActual('@/entities/order'),
  orderApi: {
    ...jest.requireActual('../lib/orderTestSupport').courseApiMocks(),
    get: jest.fn(),
    businessContactHistory: jest.fn(),
    start: jest.fn(),
    update: jest.fn(),
    listReceptionists: jest.fn(),
    listCastCandidates: jest.fn(),
  },
}));

// MediumSelect は API を slice 内の相対 import で読むため、barrel ではなく実体を差し替える。
jest.mock('@/entities/medium/api/medium', () => ({ mediumApi: { options: jest.fn() } }));

jest.mock('next/navigation', () => ({
  useRouter: () => ({ push: mockPush, back: jest.fn() }),
  useParams: () => mockParams,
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
// 顧客管理の権限を持たない利用者として描く。
beforeEach(() => meWith([]));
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

/** 確定済みの受注 1 件。fixture は手書きで、Order 型との照合は tsc の側で効く（jest は型検査しない）。 */
function confirmedOrder(overrides: Partial<Order> = {}): Order {
  return {
    business_contact_permissions: [],
    completion_invalidated: false,
    accrued_remuneration: 0,
    requires_attention: false,
    unresolved_special_service_count: 0,
    special_services: [],
    fee_lines: [],
    id: 'o1',
    business_date: '2026-07-03',
    arrival_scheduled_start_time: '19:30:00',
    customer_id: 'c1',
    customer_name: '山田太郎',
    cast_name: '花子',
    receptionist_name: '佐藤',
    pax: 2,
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
      duration_minutes: 60,
    },
    version: 3,
    receptionist_id: 3,
    cast_id: 'cast-1',
    status: 'CONFIRMED',
    reception_route: 'PHONE',
    ...overrides,
  };
}

beforeEach(() => {
  jest.clearAllMocks();
  mockStoreId = '1';
  mockParams = { id: 'o1' };
  mockedOrderApi.listReceptionists.mockResolvedValue([]);
  mockedOrderApi.listCastCandidates.mockResolvedValue([]);
});

describe('受注の編集ページ', () => {
  it('同じ値の履歴でも連絡先の種類を区別できる', async () => {
    mockedOrderApi.get.mockResolvedValue(confirmedOrder());
    mockedOrderApi.businessContactHistory.mockResolvedValue({
      rows: (['EMAIL', 'LINE'] as const).map((type, index) => ({
        id: String(index),
        type,
        action: 'RECORDED' as const,
        before: null,
        after: {
          value: 'same@example.com',
          status: 'ALLOWED' as const,
          source: '本人申告',
          reason: '今回のみ',
        },
        recorded_by: 1,
        recorded_at: '2026-09-25T10:00:00+09:00',
      })),
      page: 0,
      pageCount: 1,
      total: 0,
    });
    render(<OrderEditPage />);
    fireEvent.click(await screen.findByRole('button', { name: '連絡可否の履歴を表示' }));
    expect(await screen.findByText(/^メール ／.*明示記録/)).toBeInTheDocument();
    expect(screen.getByText(/^LINE ／.*明示記録/)).toBeInTheDocument();
    expect(screen.getAllByText(/変更後：same@example.com/)).toHaveLength(2);
  });

  it('同店の拒否を明示し履歴の取得失敗から再試行できる', async () => {
    mockedOrderApi.get.mockResolvedValue(
      confirmedOrder({
        business_contact_permissions: [
          {
            type: 'EMAIL',
            value: 'once@example.com',
            status: 'ALLOWED',
            source: '電話',
            reason: '希望',
            recorded_by: 1,
            recorded_at: '2026-09-25T10:00:00+09:00',
            decision: 'STORE_DENIED',
          },
        ],
      })
    );
    mockedOrderApi.businessContactHistory
      .mockRejectedValueOnce(new Error('network'))
      .mockResolvedValueOnce({ rows: [], page: 0, pageCount: 1, total: 0 });
    render(<OrderEditPage />);
    expect(
      await screen.findByText(/同店の顧客台帳に拒否があるため連絡できません/)
    ).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '連絡可否の履歴を表示' }));
    expect(await screen.findByText('連絡可否の履歴を取得できませんでした。')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '再試行' }));
    expect(await screen.findByText('履歴はありません。')).toBeInTheDocument();
  });

  it('根拠なしの許可を送らず宛先変更で編集中の許可も取り消す', async () => {
    mockedOrderApi.get.mockResolvedValue(
      confirmedOrder({ contact_snapshot: { email: 'old@example.com' } })
    );
    render(<OrderEditPage />);
    fireEvent.click(await screen.findByRole('button', { name: 'メールの連絡可否を記録' }));
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    expect(await screen.findByText('出所を入力してください')).toBeInTheDocument();
    expect(screen.getByText('根拠を入力してください')).toBeInTheDocument();
    expect(mockedOrderApi.update).not.toHaveBeenCalled();
    fireEvent.change(screen.getByLabelText('メール'), { target: { value: 'new@example.com' } });
    expect(
      await screen.findByRole('button', { name: 'メールの連絡可否を記録' })
    ).toBeInTheDocument();
    expect(screen.queryByLabelText('メールの根拠')).not.toBeInTheDocument();
  });

  it('台帳未登録のメールに今回だけの許可と根拠を明示保存する', async () => {
    mockedOrderApi.get.mockResolvedValue(
      confirmedOrder({ customer_id: null, contact_snapshot: { email: 'once@example.com' } })
    );
    mockedOrderApi.update.mockResolvedValue(confirmedOrder());
    render(<OrderEditPage />);
    fireEvent.click(await screen.findByRole('button', { name: 'メールの連絡可否を記録' }));
    fireEvent.click(screen.getByRole('combobox', { name: 'メールの今回の連絡可否' }));
    const allow = await screen.findByRole('option', { name: '許可' });
    fireEvent.pointerDown(allow);
    fireEvent.click(allow);
    fireEvent.change(screen.getByLabelText('メールの出所'), { target: { value: '電話受付' } });
    fireEvent.change(screen.getByLabelText('メールの根拠'), {
      target: { value: '今回の連絡を希望' },
    });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await confirmPreview();
    await waitFor(() =>
      expect(mockedOrderApi.update).toHaveBeenCalledWith(
        'o1',
        3,
        expect.objectContaining({
          business_contact_permissions: [
            { type: 'EMAIL', status: 'ALLOWED', source: '電話受付', reason: '今回の連絡を希望' },
          ],
        })
      )
    );
  });

  it('選び直した顧客名は検索結果から消えても元の顧客名へ戻らない', async () => {
    mockedOrderApi.get.mockResolvedValue(confirmedOrder());
    mockedOrderApi.customerCandidates.mockResolvedValue({
      rows: [{ id: 'c2', name: '別の顧客', phone_number: null }],
      page: 0,
      pageCount: 1,
      total: 0,
    });
    mockedOrderApi.update.mockResolvedValue(confirmedOrder({ customer_id: 'c2' }));
    render(<OrderEditPage />);
    fireEvent.click(await screen.findByRole('combobox', { name: '既存顧客の検索' }));
    const option = await screen.findByRole('option', { name: /別の顧客/ });
    fireEvent.pointerDown(option);
    fireEvent.click(option);
    mockedOrderApi.customerCandidates.mockResolvedValue({
      rows: [],
      page: 0,
      pageCount: 1,
      total: 0,
    });
    fireEvent.click(screen.getByRole('combobox', { name: '既存顧客の検索' }));
    fireEvent.change(screen.getByLabelText('顧客検索（氏名・電話）'), {
      target: { value: '候補なし' },
    });
    await screen.findByText('一致する顧客がいません');
    fireEvent.keyDown(screen.getByLabelText('顧客検索（氏名・電話）'), { key: 'Escape' });
    expect(screen.getByRole('combobox', { name: '既存顧客の検索' })).toHaveTextContent('別の顧客');
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await confirmPreview();
    await waitFor(() =>
      expect(mockedOrderApi.update).toHaveBeenCalledWith(
        'o1',
        3,
        expect.objectContaining({ customer_selection: { mode: 'EXISTING', customer_id: 'c2' } })
      )
    );
  });

  it('取消済みの受注は予定報酬ではなく報酬発生なしと表示すること', async () => {
    mockedOrderApi.get.mockResolvedValue(
      confirmedOrder({
        status: 'CANCELLED',
        total_remuneration: 7000,
        accrued_remuneration: 0,
      })
    );
    render(<OrderEditPage />);
    expect(await screen.findByText('報酬発生なし')).toBeInTheDocument();
    expect(screen.queryByText(/予定報酬/)).not.toBeInTheDocument();
  });

  it('完了日時を閲覧者の時間帯で表示すること', async () => {
    const completedAt = '2026-09-16T00:30:00Z';
    mockedOrderApi.get.mockResolvedValue(
      confirmedOrder({
        status: 'COMPLETED',
        completed_at: completedAt,
        accrued_remuneration: 7000,
      })
    );
    render(<OrderEditPage />);
    expect(
      await screen.findByText(text =>
        text.includes(`完了日時: ${new Date(completedAt).toLocaleString('ja-JP')}`)
      )
    ).toBeInTheDocument();
    expect(screen.queryByText(text => text.includes(completedAt))).not.toBeInTheDocument();
  });

  it('確定済みの編集は 1 件を読み直し、指名と受付担当を毎回運んで保存すること', async () => {
    mockedOrderApi.get.mockResolvedValue(confirmedOrder());
    mockedOrderApi.update.mockResolvedValue(confirmedOrder({ pax: 5 }));
    render(<OrderEditPage />);

    // 一覧の行を種にすると、他の操作者が直した後の画面で陳腐化した値を送り返す
    await waitFor(() => expect(mockedOrderApi.get).toHaveBeenCalledWith('o1'));
    await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));

    fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await confirmPreview();

    await waitFor(() => expect(mockedOrderApi.update).toHaveBeenCalled());
    // 触った欄と、省略が「外す」と区別できない 2 項目だけ。全項目を毎回運ぶと、この画面を開いている
    // 間に別の操作者が直した受注へ、触ってもいない項目を開いた時点の値で押し戻してしまう
    const [, version, body] = mockedOrderApi.update.mock.calls[0];
    // 版は If-Match で送り、本文には載せない（本文に残すと未知の項目として 400 になる）
    expect(version).toBe(3);
    expect(Object.keys(body).sort()).toEqual([
      'cast_id',
      'confirmation_token',
      'pax',
      'receptionist_id',
    ]);
    expect(body).toEqual({
      pax: 5,
      receptionist_id: 3,
      cast_id: 'cast-1',
      confirmation_token: 'confirmed',
    });
    // 保存し終えたこの頁に留まる理由は無い。出口は一覧
    await waitFor(() => expect(mockPush).toHaveBeenCalledWith('/store/1/orders'));
  });

  it('停止中の媒体を持つ受注は値を保ち、媒体だけを替えても経路と組で送ること', async () => {
    (mediumApi.options as jest.Mock).mockResolvedValue([{ id: 'm2', name: '有効な媒体' }]);
    mockedOrderApi.get.mockResolvedValue(
      confirmedOrder({ acquisition_source: 'MEDIA', medium: { id: 'm1', name: '止めた媒体' } })
    );
    mockedOrderApi.update.mockResolvedValue(confirmedOrder());
    render(<OrderEditPage />);

    const medium = await screen.findByRole('combobox', { name: '知った媒体' });
    await waitFor(() => expect(medium).toHaveTextContent('止めた媒体（停止中）'));
    // 記録済みの経路は未入力へ戻せない契約なので、選べても送れない「未入力」を出さない
    fireEvent.click(screen.getByRole('combobox', { name: '知った経路' }));
    expect(await screen.findByRole('option', { name: 'リピート' })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: '未入力' })).not.toBeInTheDocument();
    fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' });

    fireEvent.click(medium);
    const option = await screen.findByRole('option', { name: '有効な媒体' });
    fireEvent.pointerDown(option);
    fireEvent.click(option);
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await confirmPreview();

    await waitFor(() =>
      expect(mockedOrderApi.update).toHaveBeenCalledWith(
        'o1',
        3,
        expect.objectContaining({ acquisition_source: 'MEDIA', medium_id: 'm2' })
      )
    );
  });

  it('経路も媒体も触らなければどちらも送らないこと', async () => {
    mockedOrderApi.get.mockResolvedValue(
      confirmedOrder({ acquisition_source: 'MEDIA', medium: { id: 'm1', name: '止めた媒体' } })
    );
    mockedOrderApi.update.mockResolvedValue(confirmedOrder());
    render(<OrderEditPage />);
    await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));

    fireEvent.change(screen.getByLabelText('人数'), { target: { value: '3' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await confirmPreview();

    await waitFor(() => expect(mockedOrderApi.update).toHaveBeenCalled());
    const [, , body] = mockedOrderApi.update.mock.calls[0];
    expect(body).not.toHaveProperty('acquisition_source');
    expect(body).not.toHaveProperty('medium_id');
  });

  it('キャンセルは保存せずに一覧へ戻ること', async () => {
    mockedOrderApi.get.mockResolvedValue(confirmedOrder());
    render(<OrderEditPage />);
    await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));

    fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
    fireEvent.click(screen.getByRole('button', { name: 'キャンセル' }));

    expect(mockedOrderApi.update).not.toHaveBeenCalled();
    expect(mockPush).toHaveBeenCalledWith('/store/1/orders');
  });

  it('保存の最中は出口を塞ぐこと', async () => {
    // 送信中に離脱すると、要求はサーバへ届いたまま結果を誰も受け取らない（成否の通知も出ない）
    mockedOrderApi.get.mockResolvedValue(confirmedOrder());
    let settle: (order: Order) => void = () => {};
    mockedOrderApi.update.mockReturnValue(
      new Promise<Order>(resolve => {
        settle = resolve;
      })
    );
    render(<OrderEditPage />);
    await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));

    fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await confirmPreview();

    await waitFor(() => expect(screen.getByRole('button', { name: 'キャンセル' })).toBeDisabled());

    await act(async () => settle(confirmedOrder()));
  });

  it('保存の応答が返ってから一覧への遷移が終わるまで、保存を押せないままにすること', async () => {
    mockedOrderApi.get.mockResolvedValue(confirmedOrder());
    mockedOrderApi.update.mockResolvedValue(confirmedOrder());
    let arrive: () => void = () => {};
    // router.push と同じく何も返さず、自分の transition の中で画面を進める
    mockPush.mockImplementationOnce(() => {
      startTransition(async () => {
        await new Promise<void>(resolve => {
          arrive = resolve;
        });
      });
    });
    render(<OrderEditPage />);
    await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));

    fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await confirmPreview();

    await waitFor(() => expect(mockPush).toHaveBeenCalledWith('/store/1/orders'));
    expect(notify.success).toHaveBeenCalledWith('受注を更新しました');
    expect(screen.getByRole('button', { name: '保存中...' })).toBeDisabled();
    expect(mockedOrderApi.update).toHaveBeenCalledTimes(1);

    await act(async () => arrive());
    expect(screen.getByRole('button', { name: '保存' })).toBeEnabled();
  });

  it('文字列の欄は空にした結果も送ること（空文字が「空にする」の表し方）', async () => {
    mockedOrderApi.get.mockResolvedValue(confirmedOrder({ remarks: '消したい備考' }));
    mockedOrderApi.update.mockResolvedValue(confirmedOrder());
    render(<OrderEditPage />);

    await waitFor(() => expect(screen.getByLabelText('備考')).toHaveValue('消したい備考'));

    fireEvent.change(screen.getByLabelText('備考'), { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await confirmPreview();

    // 項目ごと落とすと、消したはずの備考が残る（サーバは送られない項目を「変更しない」と読む）
    await waitFor(() =>
      expect(mockedOrderApi.update).toHaveBeenCalledWith(
        'o1',
        3,
        expect.objectContaining({ remarks: '' })
      )
    );
  });

  it('取得が終わるまでフォームを出さないこと', async () => {
    // 取得の到着はレンダーより後。播く前に欄を出すと、空欄のまま保存して内容を消せてしまう
    mockedOrderApi.get.mockReturnValue(new Promise<Order>(() => {}));
    render(<OrderEditPage />);

    expect(await screen.findByText('読み込み中...')).toBeInTheDocument();
    expect(screen.queryByLabelText('人数')).not.toBeInTheDocument();
  });

  it('404 では再試行を出さず、一覧への導線だけを出すこと', async () => {
    mockedOrderApi.get.mockRejectedValue({ response: { status: 404 } });
    render(<OrderEditPage />);

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('この受注は見つかりませんでした。')).toBeInTheDocument();
    // 「お客様名なし」は顧客の着いていない受注を指す文言。取れていない受注に出すと失敗と紛れる
    expect(screen.queryByText('お客様名なし')).not.toBeInTheDocument();
    // 何度押しても取れないものを押させない
    expect(within(region).queryByRole('button', { name: '再試行' })).not.toBeInTheDocument();
    expect(within(region).getByRole('link', { name: 'オーダー一覧へ' })).toHaveAttribute(
      'href',
      '/store/1/orders'
    );
  });

  it('顧客の着いた受注でも受付時の写しを編集できる', async () => {
    mockedOrderApi.get.mockResolvedValue(
      confirmedOrder({ contact_snapshot: { name: '今回の名乗り', email: 'once@example.com' } })
    );
    mockedOrderApi.update.mockResolvedValue(confirmedOrder());
    render(<OrderEditPage />);
    expect(await screen.findByLabelText('メール')).toHaveValue('once@example.com');
    fireEvent.change(screen.getByLabelText('メール'), { target: { value: 'changed@example.com' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await confirmPreview();
    await waitFor(() =>
      expect(mockedOrderApi.update).toHaveBeenCalledWith(
        'o1',
        3,
        expect.objectContaining({
          contact_snapshot: expect.objectContaining({
            name: '今回の名乗り',
            email: 'changed@example.com',
          }),
        })
      )
    );
  });

  it('顧客の着いていない受注では連絡先を訂正でき、その 2 項目を送ること', async () => {
    const unlinked = confirmedOrder({
      customer_id: undefined,
      customer_name: undefined,
      contact_snapshot: { name: '誤記の名前' },
    });
    mockedOrderApi.get.mockResolvedValue(unlinked);
    mockedOrderApi.update.mockResolvedValue(unlinked);
    render(<OrderEditPage />);

    await waitFor(() => expect(screen.getByLabelText('お客様名')).toHaveValue('誤記の名前'));

    fireEvent.change(screen.getByLabelText('お客様名'), { target: { value: '正しい名前' } });
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await confirmPreview();

    await waitFor(() =>
      expect(mockedOrderApi.update).toHaveBeenCalledWith(
        'o1',
        3,
        expect.objectContaining({
          contact_snapshot: expect.objectContaining({ name: '正しい名前' }),
        })
      )
    );
  });
});

test('対象変更直後から旧フォームを隠し、新しい詳細で初期化する', async () => {
  let resolve!: (order: Order) => void;
  mockedOrderApi.get.mockResolvedValueOnce(confirmedOrder()).mockReturnValueOnce(
    new Promise(done => {
      resolve = done;
    })
  );
  const { rerender } = render(<OrderEditPage />);
  await screen.findByLabelText('人数');
  mockStoreId = '2';
  mockParams = { id: 'o2' };
  rerender(<OrderEditPage />);
  expect(screen.queryByLabelText('人数')).not.toBeInTheDocument();
  await act(async () =>
    resolve(
      confirmedOrder({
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
  expect(await screen.findByLabelText('人数')).toHaveValue(8);
});

test('候補資格のない元担当を表示し、別候補から変更しないへ戻して保存する', async () => {
  mockedOrderApi.get.mockResolvedValue(confirmedOrder());
  mockedOrderApi.update.mockResolvedValue(confirmedOrder());
  mockedOrderApi.listReceptionists.mockResolvedValue([{ id: 7, display_name: '田中' }]);
  render(<OrderEditPage />);
  const trigger = await screen.findByRole('combobox', { name: '受付' });
  expect(trigger).toHaveTextContent('佐藤');
  fireEvent.click(trigger);
  const candidate = await screen.findByRole('option', { name: '田中' });
  fireEvent.pointerDown(candidate);
  fireEvent.click(candidate);
  expect(trigger).toHaveTextContent('田中');
  fireEvent.click(trigger);
  expect(screen.queryByRole('option', { name: '佐藤' })).not.toBeInTheDocument();
  const unchanged = screen.getByRole('option', { name: '変更しない' });
  fireEvent.pointerDown(unchanged);
  fireEvent.click(unchanged);
  expect(trigger).toHaveTextContent('佐藤');
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();
  await waitFor(() =>
    expect(mockedOrderApi.update).toHaveBeenCalledWith('o1', 3, {
      confirmation_token: 'confirmed',
      cast_id: 'cast-1',
      receptionist_id: 3,
    })
  );
});

test('元担当が未設定なら別候補から未設定に戻して保存できる', async () => {
  const original = confirmedOrder({ receptionist_id: undefined, receptionist_name: undefined });
  mockedOrderApi.get.mockResolvedValue(original);
  mockedOrderApi.update.mockResolvedValue(original);
  mockedOrderApi.listReceptionists.mockResolvedValue([{ id: 7, display_name: '田中' }]);
  render(<OrderEditPage />);
  const trigger = await screen.findByRole('combobox', { name: '受付' });
  fireEvent.click(trigger);
  const candidate = await screen.findByRole('option', { name: '田中' });
  fireEvent.pointerDown(candidate);
  fireEvent.click(candidate);
  fireEvent.click(trigger);
  const unset = screen.getByRole('option', { name: '未設定' });
  fireEvent.pointerDown(unset);
  fireEvent.click(unset);
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();
  await waitFor(() =>
    expect(mockedOrderApi.update).toHaveBeenCalledWith('o1', 3, {
      confirmation_token: 'confirmed',
      cast_id: 'cast-1',
      receptionist_id: undefined,
    })
  );
});

test('候補取得に失敗しても名前のない元担当を識別でき、そのまま保存する', async () => {
  mockedOrderApi.get.mockResolvedValue(confirmedOrder({ receptionist_name: undefined }));
  mockedOrderApi.update.mockResolvedValue(confirmedOrder());
  mockedOrderApi.listReceptionists.mockRejectedValueOnce(new Error('offline'));
  render(<OrderEditPage />);
  expect(await screen.findByRole('alert')).toHaveTextContent('受付担当者の取得に失敗しました');
  expect(screen.getByRole('combobox', { name: '受付' })).toHaveTextContent('受付担当 ID: 3');
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();
  await waitFor(() =>
    expect(mockedOrderApi.update).toHaveBeenCalledWith('o1', 3, {
      confirmation_token: 'confirmed',
      cast_id: 'cast-1',
      receptionist_id: 3,
    })
  );
});

test('開始の応答で未保存の入力を失わず、新しい版で編集内容を保存できる', async () => {
  const initial = confirmedOrder({ remarks: '保存済み' });
  mockedOrderApi.get.mockResolvedValue(initial);
  let finish!: (order: Order) => void;
  mockedOrderApi.start.mockReturnValue(
    new Promise<Order>(resolve => {
      finish = resolve;
    })
  );
  mockedOrderApi.update.mockResolvedValue({ ...initial, status: 'IN_SERVICE' });
  render(<OrderEditPage />);
  await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));
  fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
  fireEvent.click(screen.getByRole('button', { name: 'クレジット加算を追加' }));
  fireEvent.change(screen.getByLabelText('明細1の名称'), { target: { value: 'クレジット' } });
  fireEvent.change(screen.getByLabelText('明細1の金額'), { target: { value: '300' } });
  fireEvent.change(screen.getByLabelText('開始の理由'), { target: { value: '提供開始' } });
  fireEvent.click(screen.getByRole('button', { name: 'サービスを開始' }));
  fireEvent.change(screen.getByLabelText('備考'), { target: { value: '送信中の追記' } });
  await act(async () => finish({ ...initial, status: 'IN_SERVICE', version: 4 }));
  expect(screen.getByLabelText('人数')).toHaveValue(5);
  expect(screen.getByLabelText('明細1の金額')).toHaveValue(300);
  expect(screen.getByLabelText('備考')).toHaveValue('送信中の追記');
  expect(screen.queryByRole('button', { name: 'サービスを開始' })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();
  await waitFor(() =>
    expect(mockedOrderApi.update).toHaveBeenCalledWith(
      'o1',
      4,
      expect.objectContaining({
        pax: 5,
        remarks: '送信中の追記',

        fee_lines: [{ kind: 'CREDIT_SURCHARGE', name: 'クレジット', amount: 300 }],
      })
    )
  );
});

test('開始の版競合では通知して入力を残し、読み込むまで保存も開始も塞ぐ', async () => {
  const initial = confirmedOrder({ remarks: '保存済み' });
  mockedOrderApi.get.mockResolvedValueOnce(initial).mockResolvedValue({ ...initial, version: 4 });
  mockedOrderApi.start
    .mockRejectedValueOnce({
      isAxiosError: true,
      response: { status: 412, data: { error: '他の操作と競合しました' } },
    })
    .mockResolvedValue({ ...initial, version: 5, status: 'IN_SERVICE' });
  render(<OrderEditPage />);
  await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));
  fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
  fireEvent.change(screen.getByLabelText('備考'), { target: { value: '未保存' } });
  fireEvent.change(screen.getByLabelText('開始の理由'), { target: { value: '提供開始' } });
  fireEvent.click(screen.getByRole('button', { name: 'サービスを開始' }));
  await waitFor(() => expect(notify.warning).toHaveBeenCalledWith(STALE_MESSAGE));
  // 読み込みの口は、押せなくなった開始のそばと保存のそばの両方に出る
  const start = screen.getByRole('region', { name: 'サービスの進行' });
  const load = within(start).getByRole('button', { name: LOAD_LATEST_LABEL });
  expect(screen.getAllByRole('button', { name: LOAD_LATEST_LABEL })).toHaveLength(2);
  // 自動では取り直さない。入力は操作者が読み込みを選ぶまで画面に残る
  expect(mockedOrderApi.get).toHaveBeenCalledTimes(1);
  expect(screen.getByLabelText('人数')).toHaveValue(5);
  expect(screen.getByLabelText('備考')).toHaveValue('未保存');
  expect(await screen.findByRole('button', { name: '保存' })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'サービスを開始' })).toBeDisabled();

  await waitFor(() => expect(load).toBeEnabled());
  fireEvent.click(load);
  await waitFor(() => expect(notify.success).toHaveBeenCalledWith(LATEST_LOADED_MESSAGE));
  expect(await screen.findByLabelText('人数')).toHaveValue(2);
  expect(screen.getByLabelText('備考')).toHaveValue('保存済み');
  expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
  expect(screen.getByLabelText('開始の理由')).toHaveValue('提供開始');
  await waitFor(() => expect(screen.getByRole('button', { name: 'サービスを開始' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: 'サービスを開始' }));
  await waitFor(() => expect(mockedOrderApi.start).toHaveBeenLastCalledWith('o1', 4, '提供開始'));
});

test('保存の 404 では取り直してフォームを畳み、見つからないと名乗る', async () => {
  mockedOrderApi.get
    .mockResolvedValueOnce(confirmedOrder())
    .mockRejectedValueOnce({ response: { status: 404 } });
  mockedOrderApi.update.mockRejectedValueOnce({ response: { status: 404 } });
  render(<OrderEditPage />);
  await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));
  fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();
  expect(await screen.findByText('この受注は見つかりませんでした。')).toBeInTheDocument();
  expect(screen.queryByLabelText('人数')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '保存' })).not.toBeInTheDocument();
  expect(notify.error).toHaveBeenCalledWith('受注の更新に失敗しました');
  expect(mockedOrderApi.get).toHaveBeenCalledTimes(2);
});

test('保存の 404 でも受注が残っていれば、入力を残して取り直し、取り直し終えるまで再送できない', async () => {
  // 入力が指す相手（受付担当・選んだ顧客）が無いときも、保存は 404 を返す
  const message = '受付担当者が見つかりません';
  let settle!: (order: Order) => void;
  mockedOrderApi.get.mockResolvedValueOnce(confirmedOrder()).mockReturnValueOnce(
    new Promise<Order>(resolve => {
      settle = resolve;
    })
  );
  mockedOrderApi.update
    .mockRejectedValueOnce({ response: { status: 404, data: { error: message } } })
    .mockResolvedValue(confirmedOrder());
  render(<OrderEditPage />);
  await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));
  fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();

  await waitFor(() => expect(mockedOrderApi.get).toHaveBeenCalledTimes(2));
  expect(screen.getByLabelText('人数')).toHaveValue(5);
  expect(await screen.findByRole('button', { name: '保存中...' })).toBeDisabled();
  expect(mockedOrderApi.update).toHaveBeenCalledTimes(1);
  expect(notify.error).toHaveBeenCalledWith(message);

  await act(async () => settle(confirmedOrder({ version: 4, remarks: '他の操作者の備考' })));
  // 触った欄は残り、触っていない欄は取り直した内容になる
  await waitFor(() => expect(screen.getByLabelText('備考')).toHaveValue('他の操作者の備考'));
  expect(screen.getByLabelText('人数')).toHaveValue(5);
  expect(screen.queryByText('この受注は見つかりませんでした。')).not.toBeInTheDocument();
  expect(notify.success).toHaveBeenCalledWith(INPUT_KEPT_MESSAGE);
  expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
  await waitFor(() => expect(screen.getByRole('button', { name: '保存' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();
  await waitFor(() => expect(mockedOrderApi.update).toHaveBeenCalledTimes(2));
  expect(mockedOrderApi.update).toHaveBeenLastCalledWith(
    'o1',
    4,
    expect.objectContaining({ pax: 5 })
  );
});

test.each([
  {
    name: '試算の後に変わった採用条件',
    data: { error: '受注または採用条件が変更されています。再試算して変更内容を確認してください' },
  },
  { name: '理由を名指さない競合', data: { error: '完了した受注は編集できません' } },
])('$name の 409 では入力を残して取り直し、取り直し終えるまで再送できない', async ({ data }) => {
  let settle!: (order: Order) => void;
  mockedOrderApi.get.mockResolvedValueOnce(confirmedOrder()).mockReturnValueOnce(
    new Promise<Order>(resolve => {
      settle = resolve;
    })
  );
  mockedOrderApi.update
    .mockRejectedValueOnce({ response: { status: 409, data } })
    .mockResolvedValue(confirmedOrder());
  render(<OrderEditPage />);
  await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));
  fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();

  // 取り直しの間もフォームは外さず（欄が持つ選択中の表示を失わない）、押す口だけを塞ぐ
  expect(await screen.findByText('読み込み中...')).toBeInTheDocument();
  expect(screen.getByLabelText('人数')).toHaveValue(5);
  // 試算ダイアログが閉じ切るまで、背後のボタンは役割で引けない
  expect(await screen.findByRole('button', { name: '保存' })).toBeDisabled();
  expect(mockedOrderApi.get).toHaveBeenCalledTimes(2);
  expect(mockedOrderApi.update).toHaveBeenCalledTimes(1);
  // 開始は同じ受注の版を送るので、同じ取り直しの間は塞がる
  expect(screen.getByRole('button', { name: 'サービスを開始' })).toBeDisabled();
  // 業務の競合は受注の版の食い違いではない。読み込みの案内は出さず、サーバの文言で知らせる
  expect(notify.error).toHaveBeenCalledWith(data.error);
  expect(notify.warning).not.toHaveBeenCalledWith(STALE_MESSAGE);
  expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();

  await act(async () => settle(confirmedOrder({ version: 4, remarks: '他の操作者の備考' })));
  // 触った欄は残り、触っていない欄は取り直した内容になる
  expect(await screen.findByLabelText('人数')).toHaveValue(5);
  expect(screen.getByLabelText('備考')).toHaveValue('他の操作者の備考');
  // 取り直し終えたことと、入力が残っていることを伝える
  expect(notify.success).toHaveBeenCalledWith(INPUT_KEPT_MESSAGE);
  expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
  await waitFor(() => expect(screen.getByRole('button', { name: '保存' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();
  await waitFor(() => expect(mockedOrderApi.update).toHaveBeenCalledTimes(2));
  expect(mockedOrderApi.update).toHaveBeenLastCalledWith(
    'o1',
    4,
    expect.objectContaining({ pax: 5 })
  );
});

test('開始の 409 の取り直しに失敗しても、再試行で未保存の編集を残したまま復旧できる', async () => {
  const initial = confirmedOrder();
  mockedOrderApi.get
    .mockResolvedValueOnce(initial)
    .mockRejectedValueOnce({ response: { status: 500 } })
    .mockResolvedValueOnce({ ...initial, version: 4 });
  mockedOrderApi.start.mockRejectedValueOnce({
    isAxiosError: true,
    response: { status: 409, data: { error: '本人拒否の処置が必要です' } },
  });
  mockedOrderApi.update.mockResolvedValue(initial);
  render(<OrderEditPage />);
  await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));
  fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
  fireEvent.change(screen.getByLabelText('開始の理由'), { target: { value: '提供開始' } });
  fireEvent.click(screen.getByRole('button', { name: 'サービスを開始' }));

  expect(await screen.findByText('受注を取得できませんでした。')).toBeInTheDocument();
  expect(screen.queryByLabelText('人数')).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '再試行' }));

  expect(await screen.findByLabelText('人数')).toHaveValue(5);
  await waitFor(() => expect(screen.getByRole('button', { name: '保存' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();
  await waitFor(() =>
    expect(mockedOrderApi.update).toHaveBeenCalledWith('o1', 4, expect.objectContaining({ pax: 5 }))
  );
});

test('入力を残す取り直しの後も、選び直した顧客の表示名が元の顧客へ戻らない', async () => {
  mockedOrderApi.get
    .mockResolvedValueOnce(confirmedOrder())
    .mockResolvedValueOnce(confirmedOrder({ version: 4 }));
  mockedOrderApi.customerCandidates.mockResolvedValue({
    rows: [{ id: 'c2', name: '別の顧客', phone_number: null }],
    page: 0,
    pageCount: 1,
    total: 0,
  });
  mockedOrderApi.update
    .mockRejectedValueOnce({ response: { status: 409, data: { error: '確定できません' } } })
    .mockResolvedValue(confirmedOrder({ customer_id: 'c2' }));
  render(<OrderEditPage />);
  fireEvent.click(await screen.findByRole('combobox', { name: '既存顧客の検索' }));
  const option = await screen.findByRole('option', { name: /別の顧客/ });
  fireEvent.pointerDown(option);
  fireEvent.click(option);
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();

  await waitFor(() => expect(mockedOrderApi.get).toHaveBeenCalledTimes(2));
  await waitFor(() => expect(screen.getByRole('button', { name: '保存' })).toBeEnabled());
  expect(screen.getByRole('combobox', { name: '既存顧客の検索' })).toHaveTextContent('別の顧客');
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();
  await waitFor(() => expect(mockedOrderApi.update).toHaveBeenCalledTimes(2));
  expect(mockedOrderApi.update).toHaveBeenLastCalledWith(
    'o1',
    4,
    expect.objectContaining({
      customer_selection: { mode: 'EXISTING', customer_id: 'c2' },
    })
  );
});

test('開始の 409 では、取り直し終えるまで編集の保存も押せない', async () => {
  const initial = confirmedOrder();
  let settle!: (order: Order) => void;
  mockedOrderApi.get.mockResolvedValueOnce(initial).mockReturnValueOnce(
    new Promise<Order>(resolve => {
      settle = resolve;
    })
  );
  mockedOrderApi.start.mockRejectedValueOnce({
    isAxiosError: true,
    response: { status: 409, data: { error: '本人拒否の処置が必要です' } },
  });
  mockedOrderApi.update.mockResolvedValue(initial);
  render(<OrderEditPage />);
  await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));
  fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
  fireEvent.change(screen.getByLabelText('開始の理由'), { target: { value: '提供開始' } });
  fireEvent.click(screen.getByRole('button', { name: 'サービスを開始' }));

  await waitFor(() => expect(mockedOrderApi.get).toHaveBeenCalledTimes(2));
  expect(await screen.findByText('読み込み中...')).toBeInTheDocument();
  // 送信中の表示（保存中...）が戻った後も、取り直した受注が播かれるまで保存を塞ぐ
  expect(await screen.findByRole('button', { name: '保存' })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'サービスを開始' })).toBeDisabled();

  await act(async () => settle({ ...initial, version: 4 }));
  expect(await screen.findByLabelText('人数')).toHaveValue(5);
  await waitFor(() => expect(screen.getByRole('button', { name: '保存' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();
  await waitFor(() =>
    expect(mockedOrderApi.update).toHaveBeenCalledWith('o1', 4, expect.objectContaining({ pax: 5 }))
  );
});

const VERSION_CONFLICT_MESSAGE =
  'この受注は別の操作者が更新しました。最新の内容を読み直してからやり直してください';
const versionConflict = {
  isAxiosError: true,
  response: { status: 412, data: { error: VERSION_CONFLICT_MESSAGE } },
};

test('保存の版競合では通知して入力を残し、読み込みに失敗したら再試行で替わる', async () => {
  mockedOrderApi.get
    .mockResolvedValueOnce(confirmedOrder())
    .mockRejectedValueOnce({ response: { status: 500 } })
    .mockResolvedValueOnce(confirmedOrder({ version: 4, remarks: '他の操作者の備考' }));
  mockedOrderApi.update.mockRejectedValueOnce(versionConflict).mockResolvedValue(confirmedOrder());
  render(<OrderEditPage />);
  await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));
  fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  await confirmPreview();

  await waitFor(() => expect(notify.warning).toHaveBeenCalledWith(STALE_MESSAGE));
  const save = await screen.findByRole('button', { name: '保存' });
  // 通知は消える。止めている理由と読み込みの口は、押せなくなった保存のそばに残る
  const load = within(save.closest('form')!).getByRole('button', { name: LOAD_LATEST_LABEL });
  expect(mockedOrderApi.get).toHaveBeenCalledTimes(1);
  expect(screen.getByLabelText('人数')).toHaveValue(5);
  expect(save).toBeDisabled();

  await waitFor(() => expect(load).toBeEnabled());
  fireEvent.click(load);
  expect(await screen.findByText('受注を取得できませんでした。')).toBeInTheDocument();
  // フォームも開始の節も失敗の表示に替わる。入力はもう無いので、口は再試行だけ
  expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'サービスを開始' })).not.toBeInTheDocument();
  expect(notify.success).not.toHaveBeenCalledWith(LATEST_LOADED_MESSAGE);
  fireEvent.click(screen.getByRole('button', { name: '再試行' }));

  expect(await screen.findByLabelText('備考')).toHaveValue('他の操作者の備考');
  expect(screen.getByLabelText('人数')).toHaveValue(2);
  expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
  await waitFor(() => expect(screen.getByRole('button', { name: '保存' })).toBeEnabled());
});

test('試算の版競合で入力に戻ると通知して保存のそばに読み込みが出て、押すと最新の内容に替わる', async () => {
  mockedOrderApi.get
    .mockResolvedValueOnce(confirmedOrder())
    .mockResolvedValue(confirmedOrder({ version: 4, remarks: '他の操作者の備考' }));
  mockedOrderApi.previewUpdate.mockRejectedValueOnce(versionConflict);
  render(<OrderEditPage />);
  await waitFor(() => expect(screen.getByLabelText('人数')).toHaveValue(2));
  fireEvent.change(screen.getByLabelText('人数'), { target: { value: '5' } });
  fireEvent.click(screen.getByRole('button', { name: '保存' }));
  const dialog = await screen.findByRole('dialog');
  await within(dialog).findByRole('button', { name: LOAD_LATEST_LABEL });
  // 同じ版で試算し直しても同じ 409 が返る。進める口は読み込みと入力に戻るだけ
  expect(within(dialog).getByRole('alert')).toHaveTextContent(VERSION_CONFLICT_MESSAGE);
  expect(within(dialog).queryByRole('button', { name: '再試行' })).not.toBeInTheDocument();
  fireEvent.click(within(dialog).getByRole('button', { name: '入力に戻る' }));

  // 弾かれた理由を画面に残し、古い版のまま試算を繰り返させない
  const save = await screen.findByRole('button', { name: '保存' });
  expect(save).toBeDisabled();
  expect(notify.warning).toHaveBeenCalledWith(STALE_MESSAGE);
  // 末尾で保存を押した操作者の目の前（保存のそば）に、読み込みの口を出す
  const load = within(save.closest('form')!).getByRole('button', { name: LOAD_LATEST_LABEL });
  expect(screen.getByLabelText('人数')).toHaveValue(5);
  expect(mockedOrderApi.get).toHaveBeenCalledTimes(1);
  expect(mockedOrderApi.update).not.toHaveBeenCalled();

  await waitFor(() => expect(load).toBeEnabled());
  fireEvent.click(load);
  await waitFor(() => expect(notify.success).toHaveBeenCalledWith(LATEST_LOADED_MESSAGE));
  expect(await screen.findByLabelText('備考')).toHaveValue('他の操作者の備考');
  expect(screen.getByLabelText('人数')).toHaveValue(2);
  await waitFor(() => expect(screen.getByRole('button', { name: '保存' })).toBeEnabled());
});
