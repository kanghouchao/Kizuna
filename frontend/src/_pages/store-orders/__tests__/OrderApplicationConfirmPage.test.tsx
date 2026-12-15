import { useMe } from '@/entities/user';
import type { PermissionCode } from '@/entities/user';
import { chooseCourse, confirmPreview } from '../lib/orderTestSupport';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { LOAD_LATEST_LABEL } from '@/shared/ui';
import { notify } from '@/shared/notify';
import { INPUT_KEPT_MESSAGE, LATEST_LOADED_MESSAGE } from '../ui/orderStaleMessages';
import OrderApplicationConfirmPage from '../ui/OrderApplicationConfirmPage';
import { OrderApplicationDetail, orderApi, orderApplicationApi } from '@/entities/order';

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
const allPermissions: PermissionCode[] = ['ORDER_MANAGE', 'CUSTOMER_MANAGE'];

jest.mock('@/entities/order', () => ({
  ...jest.requireActual('@/entities/order'),
  orderApi: {
    ...jest.requireActual('../lib/orderTestSupport').courseApiMocks(),
    listReceptionists: jest.fn(),
    listCastCandidates: jest.fn(),
  },
  orderApplicationApi: {
    ...jest.requireActual('../lib/orderTestSupport').courseApiMocks(),
    confirm: jest.fn(),
    detail: jest.fn(),
  },
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockPush = jest.fn();
const mockReplace = jest.fn();
let mockParams: { id: string } = { id: 'app-1' };
let mockQuery = '';
jest.mock('next/navigation', () => ({
  useRouter: () => ({ push: mockPush, replace: mockReplace, back: jest.fn() }),
  useParams: () => mockParams,
  useSearchParams: () => new URLSearchParams(mockQuery),
}));

const mockedConfirm = orderApplicationApi.confirm as jest.Mock;
const mockedDetail = jest.mocked(orderApplicationApi.detail);
const mockedCustomerList = orderApi.customerCandidates as jest.Mock;

function guestApplication(overrides: Partial<OrderApplicationDetail> = {}): OrderApplicationDetail {
  return {
    id: 'app-1',
    business_date: '2026-08-25',
    pax: 2,
    status: 'PENDING',
    expired: false,
    version: 4,
    contact_snapshot: { name: 'ゲスト花子', phone_number: '09000000000' },
    business_contact_permissions: [],
    contact_imports: [],
    ...overrides,
  };
}

function memberApplication(
  overrides: Partial<OrderApplicationDetail> = {}
): OrderApplicationDetail {
  return {
    id: 'app-2',
    business_date: '2026-08-25',
    pax: 2,
    status: 'PENDING',
    expired: false,
    version: 4,
    requester_member_code: '123456789012',
    requester_declared_name: '名乗り太郎',
    business_contact_permissions: [],
    contact_imports: [],
    ...overrides,
  };
}

const renderPage = (application: OrderApplicationDetail) => {
  mockParams = { id: application.id ?? '' };
  mockedDetail.mockResolvedValue(application);
  return render(<OrderApplicationConfirmPage />);
};

const confirmButton = () => screen.getByRole('button', { name: '確定する' });

/** キーボード/クリックで開く経路のみを使う（ポインタ系 API は jsdom に無い）。 */
async function pickCustomerMode(optionName: string) {
  fireEvent.click(await screen.findByRole('combobox', { name: /顧客/ }));
  const option = await screen.findByRole('option', { name: optionName });
  // Base UI の Item は pointerdown を経ていない mouse click を無視する
  fireEvent.pointerDown(option);
  fireEvent.click(option);
}

beforeEach(() => {
  jest.clearAllMocks();
  mockQuery = '';
  meWith(allPermissions);
  jest.mocked(orderApi.listReceptionists).mockResolvedValue([]);
  mockedConfirm.mockResolvedValue({ id: 'o1' });
});

describe('予約申請の確定画面', () => {
  it('会員申請を確定し、確定端点の項目だけを送って検索条件付きの受注一覧へ戻る', async () => {
    mockQuery = 'customer_name=%E8%8A%B1%E5%AD%90&sort_key=PAX&desc=true';
    renderPage(
      memberApplication({
        arrival_scheduled_start_time: '19:30:00',
        cast_id: 'cast-1',
        cast_name: '担当花子',
        remarks: '申請の備考',
      })
    );
    expect(
      await screen.findByRole('heading', { level: 1, name: '予約申請を確定' })
    ).toBeInTheDocument();
    expect(await screen.findByLabelText('お客様名')).toHaveValue('名乗り太郎');
    await chooseCourse();
    fireEvent.click(confirmButton());
    await confirmPreview();

    await waitFor(() => expect(mockedConfirm).toHaveBeenCalled());
    const [id, version, body] = mockedConfirm.mock.calls[0];
    expect(id).toBe('app-2');
    // 試算と確定は、画面が読んだ申請の版を If-Match で運ぶ
    expect(version).toBe(4);
    expect(orderApplicationApi.previewConfirmation).toHaveBeenCalledWith(
      'app-2',
      4,
      expect.anything()
    );
    // 確定端点は未知の項目を 400 で拒む。受注作成だけの項目（受付経路・業務連絡の可否など）を載せない
    expect(Object.keys(JSON.parse(JSON.stringify(body))).sort()).toEqual(
      [
        'arrival_scheduled_start_time',
        'business_date',
        'cast_id',
        'confirmation_token',
        'contact_snapshot',
        'course_id',
        'fee_lines',
        'pax',
        'remarks',
        'special_service_ids',
      ].sort()
    );
    expect(body).toEqual(
      expect.objectContaining({
        business_date: '2026-08-25',
        arrival_scheduled_start_time: '19:30:00',
        pax: 2,
        cast_id: 'cast-1',
        course_id: 'course-1',
        remarks: '申請の備考',
        // 会員申請の顧客は会員の紐づけが決める
        customer_selection: undefined,
        contact_imports: undefined,
        confirmation_token: 'confirmed',
      })
    );
    expect(body.contact_snapshot.name).toBe('名乗り太郎');
    // 確定後の戻るで処理済みの申請の画面へ戻さない
    await waitFor(() =>
      expect(mockReplace).toHaveBeenCalledWith(
        '/store/1/orders?customer_name=%E8%8A%B1%E5%AD%90&sort_key=PAX&desc=true'
      )
    );
    expect(mockPush).not.toHaveBeenCalled();
  });

  it.each([
    ['営業日', '営業日を選択してください'],
    ['人数', '人数を入力してください'],
  ])('%s が空のままの確定は欄の傍で止める', async (label, message) => {
    renderPage(guestApplication());
    await chooseCourse();
    fireEvent.change(await screen.findByLabelText(label), { target: { value: '' } });
    fireEvent.click(confirmButton());
    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(orderApplicationApi.previewConfirmation).not.toHaveBeenCalled();
    expect(mockedConfirm).not.toHaveBeenCalled();
  });

  it('申請が見つからなければフォームを出さず、検索条件付きの受注一覧へ戻る導線を出す', async () => {
    mockQuery = 'sort_key=PAX';
    mockParams = { id: 'app-1' };
    mockedDetail.mockRejectedValue({ response: { status: 404 } });
    render(<OrderApplicationConfirmPage />);
    expect(await screen.findByText('予約申請が見つかりません。')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '確定する' })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'オーダー一覧へ' })).toHaveAttribute(
      'href',
      '/store/1/orders?sort_key=PAX'
    );
  });

  it.each([
    ['確定済み', { status: 'CONFIRMED' as const }],
    ['失効', { expired: true }],
  ])('%s の申請はフォームを出さない', async (_label, overrides) => {
    renderPage(guestApplication(overrides));
    expect(
      await screen.findByText('この予約申請は処理済みか失効しているため確定できません。')
    ).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '確定する' })).not.toBeInTheDocument();
  });

  it('戻るは検索条件付きの受注一覧へのリンクで、受注作成だけの項目を出さない', async () => {
    mockQuery = 'business_date=2026-08-25';
    renderPage(guestApplication());
    expect(await screen.findByRole('link', { name: '戻る' })).toHaveAttribute(
      'href',
      '/store/1/orders?business_date=2026-08-25'
    );
    expect(screen.queryByLabelText('住所')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('キャスト・ドライバーへのメッセージ')).not.toBeInTheDocument();
    expect(screen.queryByText('受付経路')).not.toBeInTheDocument();
  });

  it('確定に失敗したら一覧へ遷移せず、サーバの文言を出す', async () => {
    mockedConfirm.mockRejectedValue({
      response: { status: 409, data: { error: '指名のキャストが出勤していません' } },
    });
    renderPage(guestApplication());
    await chooseCourse();
    fireEvent.click(await screen.findByRole('button', { name: '確定する' }));
    await confirmPreview();
    await waitFor(() =>
      expect(jest.requireMock('@/shared/notify').notify.error).toHaveBeenCalledWith(
        '指名のキャストが出勤していません'
      )
    );
    expect(mockReplace).not.toHaveBeenCalled();
    await waitFor(() => expect(screen.getByRole('button', { name: '確定する' })).toBeEnabled());
  });

  it('確定の 404 でも申請が残っていれば、取り直しの間も入力を外さない', async () => {
    mockedConfirm.mockRejectedValueOnce({
      response: { status: 404, data: { error: '受付担当者が見つかりません' } },
    });
    renderPage(guestApplication());
    await chooseCourse();
    fireEvent.change(await screen.findByLabelText('備考'), { target: { value: '書き足した備考' } });
    const latest = await mockedDetail.mock.results[0].value;
    let arrive: (value: typeof latest) => void = () => {};
    mockedDetail.mockImplementationOnce(() => new Promise(resolve => (arrive = resolve)));
    fireEvent.click(confirmButton());
    await confirmPreview();

    await waitFor(() => expect(notify.error).toHaveBeenCalledWith('受付担当者が見つかりません'));
    await waitFor(() => expect(mockedDetail).toHaveBeenCalledTimes(2));
    expect(screen.getByLabelText('備考')).toHaveValue('書き足した備考');
    await act(async () => arrive(latest));
    await waitFor(() => expect(confirmButton()).toBeEnabled());
    expect(screen.getByLabelText('備考')).toHaveValue('書き足した備考');
  });

  it('確定の 409 は入力を残したまま申請を取り直し、取り直し終えれば同じ入力で送り直せる', async () => {
    mockedConfirm
      .mockRejectedValueOnce({
        response: {
          status: 409,
          data: {
            error: '受注または採用条件が変更されています。再試算して変更内容を確認してください',
          },
        },
      })
      .mockResolvedValue({ id: 'o1' });
    renderPage(guestApplication());
    await chooseCourse();
    fireEvent.change(await screen.findByLabelText('備考'), { target: { value: '書き足した備考' } });
    fireEvent.click(confirmButton());
    await confirmPreview();

    await waitFor(() =>
      expect(notify.error).toHaveBeenCalledWith(
        '受注または採用条件が変更されています。再試算して変更内容を確認してください'
      )
    );
    await waitFor(() => expect(mockedDetail).toHaveBeenCalledTimes(2));
    // 業務の競合は申請の版の食い違いではない。読み込みの案内は出さず、入力は外さない
    expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
    await waitFor(() => expect(confirmButton()).toBeEnabled());
    expect(screen.getByLabelText('備考')).toHaveValue('書き足した備考');
    fireEvent.click(confirmButton());
    await confirmPreview();
    await waitFor(() => expect(mockedConfirm).toHaveBeenCalledTimes(2));
    expect(mockedConfirm.mock.calls[1][2]).toEqual(
      expect.objectContaining({ remarks: '書き足した備考' })
    );
  });

  it('確定の 409 の後の取り直しを待つ間は、古い版のままの確定を押せない', async () => {
    mockedConfirm.mockRejectedValueOnce({
      response: { status: 409, data: { error: '指名のキャストが出勤していません' } },
    });
    renderPage(guestApplication());
    await chooseCourse();
    let finishReload: (application: OrderApplicationDetail) => void = () => {};
    mockedDetail.mockReturnValueOnce(
      new Promise(resolve => {
        finishReload = resolve;
      })
    );
    fireEvent.click(confirmButton());
    await confirmPreview();

    await waitFor(() => expect(mockedDetail).toHaveBeenCalledTimes(2));
    // busy が戻るまで、送信ボタンは「…中」を名乗る。名前が戻るのを待ってから見る
    await waitFor(() => expect(confirmButton()).toBeDisabled());

    await act(async () => finishReload(guestApplication({ version: 5 })));
    await waitFor(() => expect(confirmButton()).toBeEnabled());
  });

  it('確定の 412 は入力を残して止め、読み込むと最新の申請と版で組み直す', async () => {
    mockedConfirm
      .mockRejectedValueOnce({
        response: { status: 412, data: { error: '他の操作と競合しました' } },
      })
      .mockResolvedValue({ id: 'o1' });
    renderPage(guestApplication());
    await chooseCourse();
    fireEvent.change(await screen.findByLabelText('備考'), { target: { value: '書き足した備考' } });
    fireEvent.click(confirmButton());
    await confirmPreview();

    // 取り直すとフォームが申請から組み直されて入力が消える。止めた理由と読み込みの口を確定のそばに出す
    const load = await screen.findByRole('button', { name: LOAD_LATEST_LABEL });
    await waitFor(() => expect(confirmButton()).toBeDisabled());
    expect(confirmButton().closest('form')).toContainElement(load);
    expect(screen.getByLabelText('備考')).toHaveValue('書き足した備考');
    expect(mockedDetail).toHaveBeenCalledTimes(1);
    expect(notify.error).not.toHaveBeenCalled();
    expect(notify.warning).toHaveBeenCalledWith(
      expect.stringContaining('この予約申請は他の操作で更新された')
    );

    mockedDetail.mockResolvedValue(guestApplication({ version: 5, remarks: '店が直した備考' }));
    await waitFor(() => expect(load).toBeEnabled());
    fireEvent.click(load);
    await waitFor(() => expect(screen.getByLabelText('備考')).toHaveValue('店が直した備考'));
    expect(mockedDetail).toHaveBeenCalledTimes(2);
    expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
    expect(notify.success).toHaveBeenCalledWith(LATEST_LOADED_MESSAGE);
    await chooseCourse();
    await waitFor(() => expect(confirmButton()).toBeEnabled());
    fireEvent.click(confirmButton());
    await confirmPreview();
    await waitFor(() => expect(mockedConfirm).toHaveBeenCalledTimes(2));
    expect(mockedConfirm.mock.calls[1][1]).toBe(5);
  });

  it('確定の 409 の後の取り直しに失敗しても入力を残し、再試行で読めた版で送り直せる', async () => {
    mockedConfirm
      .mockRejectedValueOnce({
        response: { status: 409, data: { error: '指名のキャストが出勤していません' } },
      })
      .mockResolvedValue({ id: 'o1' });
    renderPage(guestApplication());
    await chooseCourse();
    fireEvent.change(await screen.findByLabelText('備考'), { target: { value: '書き足した備考' } });
    mockedDetail.mockRejectedValueOnce(new Error('network'));
    fireEvent.click(confirmButton());
    await confirmPreview();

    const retry = await screen.findByRole('button', { name: '再試行' });
    // 取得できていないのに「入力は残っています」とは言わない。送る版が無い間は確定を塞ぐ
    expect(screen.getByLabelText('備考')).toHaveValue('書き足した備考');
    expect(notify.success).not.toHaveBeenCalledWith(INPUT_KEPT_MESSAGE);
    // busy が戻るまで、送信ボタンは「…中」を名乗る。名前が戻るのを待ってから見る
    await waitFor(() => expect(confirmButton()).toBeDisabled());

    mockedDetail.mockResolvedValue(guestApplication({ version: 5 }));
    fireEvent.click(retry);
    await waitFor(() => expect(confirmButton()).toBeEnabled());
    expect(screen.getByLabelText('備考')).toHaveValue('書き足した備考');
    fireEvent.click(confirmButton());
    await confirmPreview();
    await waitFor(() => expect(mockedConfirm).toHaveBeenCalledTimes(2));
    expect(mockedConfirm.mock.calls[1][1]).toBe(5);
    expect(mockedConfirm.mock.calls[1][2]).toEqual(
      expect.objectContaining({ remarks: '書き足した備考' })
    );
  });

  it('確定の 412 の後の読み込みに失敗したら読み込んだとは言わず、再試行で最新の申請を組み直す', async () => {
    mockedConfirm.mockRejectedValueOnce({
      response: { status: 412, data: { error: '他の操作と競合しました' } },
    });
    renderPage(guestApplication());
    await chooseCourse();
    fireEvent.click(confirmButton());
    await confirmPreview();
    const load = await screen.findByRole('button', { name: LOAD_LATEST_LABEL });
    await waitFor(() => expect(load).toBeEnabled());

    mockedDetail.mockRejectedValueOnce(new Error('network'));
    fireEvent.click(load);
    const retry = await screen.findByRole('button', { name: '再試行' });
    expect(notify.success).not.toHaveBeenCalledWith(LATEST_LOADED_MESSAGE);

    mockedDetail.mockResolvedValue(guestApplication({ version: 5, remarks: '店が直した備考' }));
    fireEvent.click(retry);
    await waitFor(() => expect(screen.getByLabelText('備考')).toHaveValue('店が直した備考'));
    // 読めた申請は古くない。読み込みの案内を残さず、確定を塞がない
    expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
    await chooseCourse();
    await waitFor(() => expect(confirmButton()).toBeEnabled());
  });

  it('試算の 412 で入力に戻ると確定のそばに読み込みが出て、ダイアログから読み込めば組み直す', async () => {
    const preview = jest.mocked(orderApplicationApi.previewConfirmation);
    preview.mockRejectedValueOnce({
      response: { status: 412, data: { error: '他の操作と競合しました' } },
    });
    renderPage(guestApplication());
    await chooseCourse();
    fireEvent.change(await screen.findByLabelText('備考'), { target: { value: '書き足した備考' } });
    fireEvent.click(confirmButton());
    const dialog = await screen.findByRole('dialog');
    await within(dialog).findByRole('button', { name: LOAD_LATEST_LABEL });
    fireEvent.click(within(dialog).getByRole('button', { name: '入力に戻る' }));

    const load = await screen.findByRole('button', { name: LOAD_LATEST_LABEL });
    expect(confirmButton()).toBeDisabled();
    expect(screen.getByLabelText('備考')).toHaveValue('書き足した備考');
    expect(mockedConfirm).not.toHaveBeenCalled();

    preview.mockRejectedValueOnce({
      response: { status: 412, data: { error: '他の操作と競合しました' } },
    });
    mockedDetail.mockResolvedValue(guestApplication({ version: 5 }));
    await act(async () => fireEvent.click(load));
    await waitFor(() => expect(mockedDetail).toHaveBeenCalledTimes(2));
    await chooseCourse();
    await waitFor(() => expect(confirmButton()).toBeEnabled());
    fireEvent.click(confirmButton());
    // ダイアログの読み込みは、入力に戻らずその場で申請を取り直す
    const again = await screen.findByRole('dialog');
    fireEvent.click(await within(again).findByRole('button', { name: LOAD_LATEST_LABEL }));
    await waitFor(() => expect(mockedDetail).toHaveBeenCalledTimes(3));
    expect(preview.mock.calls.map(call => call[1])).toEqual([4, 5]);
  });

  it('新規顧客への連絡先と販促同意の取り込みをそれぞれ明示する', async () => {
    const application = guestApplication({
      contact_consent: {
        version: '1',
        business_text: '業務',
        marketing_text: '販促',
        business_allowed: true,
        marketing_allowed: true,
        acquired_at: '2026-09-25T10:00:00Z',
      },
      business_contact_permissions: [
        { type: 'PHONE', value: '+819000000000', status: 'ALLOWED', decision: 'ALLOWED' },
      ],
    });
    renderPage(application);
    await pickCustomerMode('新規顧客');
    fireEvent.change(await screen.findByLabelText('新規顧客名'), {
      target: { value: '取り込み先' },
    });
    fireEvent.click(await screen.findByRole('checkbox', { name: '電話を台帳へ取り込む' }));
    fireEvent.click(screen.getByRole('checkbox', { name: '電話の販促同意を取り込む' }));
    await chooseCourse();
    fireEvent.click(confirmButton());
    await confirmPreview();
    await waitFor(() =>
      expect(mockedConfirm).toHaveBeenCalledWith(
        'app-1',
        4,
        expect.objectContaining({
          contact_imports: [{ type: 'PHONE', import_marketing_consent: true }],
        })
      )
    );
  });

  it('申請の同意原文と今回の拒否判定を表示する', async () => {
    const application = guestApplication({
      contact_consent: {
        version: '1',
        business_text: '申請時の業務文面',
        marketing_text: '申請時の販促文面',
        business_allowed: true,
        marketing_allowed: false,
        acquired_at: '2026-09-25T10:00:00Z',
      },
      business_contact_permissions: [
        { type: 'PHONE', value: '+819000000000', status: 'ALLOWED', decision: 'STORE_DENIED' },
      ],
    });
    renderPage(application);
    expect(await screen.findByText('申請時の業務文面')).toBeInTheDocument();
    expect(screen.getByText(/店舗内の拒否により連絡不可/)).toBeInTheDocument();
    expect(screen.getByText(/販促同意：未選択/)).toBeInTheDocument();
  });

  it('空の新規顧客名は入力へ焦点を戻し、形式不正のメールは欄の傍で説明する', async () => {
    renderPage(guestApplication());
    await pickCustomerMode('新規顧客');
    await chooseCourse();
    fireEvent.click(confirmButton());
    const name = await screen.findByLabelText('新規顧客名');
    await waitFor(() => expect(name).toHaveFocus());
    expect(name).toHaveAttribute('aria-invalid', 'true');
    fireEvent.change(name, { target: { value: '新規顧客' } });
    fireEvent.change(screen.getByLabelText('メール'), { target: { value: 'invalid' } });
    fireEvent.click(confirmButton());
    await screen.findByText('メールアドレスの形式が正しくありません');
    expect(mockedConfirm).not.toHaveBeenCalled();
  });

  it('顧客管理権限がなくても既存選択と連絡先入力ができ、新規登録は表示しない', async () => {
    meWith([]);
    renderPage(guestApplication());
    fireEvent.change(await screen.findByLabelText('メール'), {
      target: { value: 'once@example.com' },
    });
    fireEvent.click(await screen.findByRole('combobox', { name: '顧客の選択' }));
    expect(await screen.findByRole('option', { name: '既存顧客' })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: '新規顧客' })).not.toBeInTheDocument();
    expect(screen.getByLabelText('メール')).toHaveValue('once@example.com');
  });

  it('会員申請の空の連絡先からも名乗りを受注に写し、顧客選択は送らない', async () => {
    renderPage({
      ...memberApplication(),
      contact_snapshot: { name: null, phone_number: null, email: null, line_id: null },
    });
    expect(await screen.findByLabelText('お客様名')).toHaveValue('名乗り太郎');
    await chooseCourse();
    fireEvent.click(confirmButton());
    await confirmPreview();
    await waitFor(() => expect(mockedConfirm).toHaveBeenCalled());
    expect(mockedConfirm.mock.calls[0][2].customer_selection).toBeUndefined();
    expect(mockedConfirm.mock.calls[0][2].contact_snapshot.name).toBe('名乗り太郎');
  });

  it.each([false, true])(
    '指名解除で特殊サービスを消し、解除を戻しても旧選択を送らない（戻す: %s）',
    async restore => {
      jest.mocked(orderApi.specialServiceCandidates).mockResolvedValue({
        rows: [
          {
            service_id: 'special-1',
            revision_id: 'sr1',
            revision_number: 1,
            terms_version: 1,
            name: '受諾済み追加',
            charge_type: 'PAID',
            price: 2000,
            remuneration: 1000,
            consent_event_id: 'consent-1',
            consent_version: 1,
          },
        ],
        page: 0,
        pageCount: 1,
        total: 1,
      });
      renderPage(guestApplication({ cast_id: 'cast-1', cast_name: '担当花子' }));
      await chooseCourse();
      const option = await screen.findByRole('checkbox', { name: /受諾済み追加/ });
      fireEvent.click(option);
      expect(option).toBeChecked();
      expect(screen.getByText('小計 ¥14,000')).toBeInTheDocument();
      fireEvent.click(screen.getByRole('checkbox', { name: '指名を外して確定する' }));
      expect(screen.queryByRole('checkbox', { name: /受諾済み追加/ })).not.toBeInTheDocument();
      expect(
        screen.getByText('指名を外すため、特殊サービスは選択できません。')
      ).toBeInTheDocument();
      expect(screen.getByText('小計 ¥12,000')).toBeInTheDocument();
      if (restore) {
        fireEvent.click(screen.getByRole('checkbox', { name: '指名を外して確定する' }));
        expect(await screen.findByRole('checkbox', { name: /受諾済み追加/ })).not.toBeChecked();
      }
      fireEvent.click(confirmButton());
      await confirmPreview();
      await waitFor(() => expect(mockedConfirm).toHaveBeenCalled());
      expect(jest.mocked(orderApplicationApi.previewConfirmation).mock.calls.at(-1)?.[2]).toEqual(
        expect.objectContaining({
          special_service_ids: [],
          cast_id: restore ? 'cast-1' : undefined,
        })
      );
      expect(mockedConfirm.mock.calls[0][2]).toEqual(
        expect.objectContaining({
          special_service_ids: [],
          cast_id: restore ? 'cast-1' : undefined,
        })
      );
    }
  );

  it('受付の明示選択は数値 ID で確定する', async () => {
    jest
      .mocked(orderApi.listReceptionists)
      .mockResolvedValue([{ id: 7, display_name: '受付花子' }]);
    renderPage(guestApplication());
    fireEvent.click(await screen.findByRole('combobox', { name: '受付担当' }));
    const item = await screen.findByRole('option', { name: '受付花子' });
    fireEvent.pointerDown(item);
    fireEvent.click(item);
    await chooseCourse();
    fireEvent.click(confirmButton());
    await confirmPreview();
    await waitFor(() => expect(mockedConfirm).toHaveBeenCalled());
    expect(mockedConfirm.mock.calls[0][2].receptionist_id).toBe(7);
  });

  it('ゲスト申請では顧客の決め方を店員に選ばせる', async () => {
    renderPage(guestApplication());

    expect(await screen.findByText('顧客の選択')).toBeInTheDocument();
  });

  it('会員申請では顧客を選ばせない（顧客は会員の紐づけが決める）', async () => {
    renderPage(memberApplication());

    expect(await screen.findByText('予約申請を確定')).toBeInTheDocument();
    expect(screen.queryByText('顧客の選択')).not.toBeInTheDocument();
  });

  it('新規作成を選ぶと申請の連絡先が事前入力されている', async () => {
    renderPage(guestApplication());
    await screen.findByText('顧客の選択');

    await pickCustomerMode('新規顧客');
    fireEvent.change(await screen.findByLabelText('新規顧客名'), {
      target: { value: '台帳の名前' },
    });

    expect(await screen.findByLabelText('お客様名')).toHaveValue('ゲスト花子');
    expect(screen.getByLabelText('電話番号')).toHaveValue('09000000000');
  });

  it('既定は顧客未設定で、顧客の項目を送らずに確定する', async () => {
    renderPage(guestApplication());
    await screen.findByText('顧客の選択');

    await chooseCourse();
    fireEvent.click(confirmButton());
    await confirmPreview();

    await waitFor(() => expect(mockedConfirm).toHaveBeenCalled());
    // 既定で台帳行を起こすと、店員が判断しないまま重複した行が積み上がる
    expect(mockedConfirm.mock.calls[0][2].receptionist_id).toBeUndefined();
    expect(mockedConfirm.mock.calls[0][2].customer_selection).toEqual({ mode: 'NONE' });
    expect(mockedConfirm.mock.calls[0][2].new_customer).toBeUndefined();
  });

  it('新規作成を選んだ確定は new_customer を送る', async () => {
    renderPage(guestApplication());
    await screen.findByText('顧客の選択');
    await pickCustomerMode('新規顧客');
    fireEvent.change(await screen.findByLabelText('新規顧客名'), {
      target: { value: '台帳の名前' },
    });
    await screen.findByLabelText('お客様名');

    await chooseCourse();
    fireEvent.click(confirmButton());
    await confirmPreview();

    await waitFor(() => expect(mockedConfirm).toHaveBeenCalled());
    expect(mockedConfirm.mock.calls[0][2].customer_selection).toEqual({
      mode: 'NEW',
      new_customer: { name: '台帳の名前' },
    });
  });

  it('既存顧客は店員が探して選んだ 1 行だけを送る（電話番号の自動照合はしない）', async () => {
    mockedCustomerList.mockResolvedValue({
      rows: [{ id: 'cust-1', name: 'ゲスト花子', phone_number: '09000000000' }],
      page: 0,
      pageCount: 1,
      total: 0,
    });
    renderPage(guestApplication());
    await screen.findByText('顧客の選択');
    await pickCustomerMode('既存顧客');

    fireEvent.click(await screen.findByRole('combobox', { name: '既存顧客の検索' }));
    const candidate = await screen.findByRole('option', { name: /ゲスト花子/ });
    fireEvent.pointerDown(candidate);
    fireEvent.click(candidate);
    await chooseCourse();
    fireEvent.click(confirmButton());
    await confirmPreview();

    await waitFor(() => expect(mockedConfirm).toHaveBeenCalled());
    expect(mockedConfirm.mock.calls[0][2].customer_selection).toEqual({
      mode: 'EXISTING',
      customer_id: 'cust-1',
    });
    expect(mockedConfirm.mock.calls[0][2].new_customer).toBeUndefined();
  });

  it('ゲスト申請の確定でも、顧客の決め方と一緒に選択したコースを運ぶ', async () => {
    // 確定は受注の出生なので、快照が写る経路は会員申請とゲスト申請で分かれない。
    // 顧客の決め方（ゲスト専用）と快照（両方）が同じ要求に同居することを固定する
    renderPage(guestApplication());
    await screen.findByText('顧客の選択');
    await pickCustomerMode('新規顧客');
    fireEvent.change(await screen.findByLabelText('新規顧客名'), {
      target: { value: '台帳の名前' },
    });
    await screen.findByLabelText('お客様名');

    await chooseCourse();
    fireEvent.click(confirmButton());
    await confirmPreview();

    await waitFor(() => expect(mockedConfirm).toHaveBeenCalled());
    expect(mockedConfirm.mock.calls[0][2].course_id).toBe('course-1');
    expect(mockedConfirm.mock.calls[0][2].customer_selection).toEqual({
      mode: 'NEW',
      new_customer: { name: '台帳の名前' },
    });
  });
});
