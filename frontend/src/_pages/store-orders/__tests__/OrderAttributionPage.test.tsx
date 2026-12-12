import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { notify } from '@/shared/notify';
import { AttributionCorrectionStep } from '../ui/AttributionCorrectionStep';
import OrderAttributionPage from '../ui/OrderAttributionPage';
import { Order, OrderAttribution, orderApi } from '@/entities/order';
import { useMe } from '@/entities/user';
import type { PermissionCode } from '@/entities/user';
import { LOAD_LATEST_LABEL } from '@/shared/ui';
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
jest.mock('@/shared/lib', () => ({
  ...jest.requireActual('@/shared/lib'),
  useAppDomain: () => 'kizuna.test',
}));

jest.mock('@/entities/order', () => ({
  orderApi: {
    get: jest.fn(),
    attribution: jest.fn(),
    invalidateAttribution: jest.fn(),
    reissueReceiptToken: jest.fn(),
    attributionCorrection: jest.fn(),
    correctAttributionPoints: jest.fn(),
  },
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

// QR は描画された画像からは中身を読めない。運ぶ値そのものを断言できるよう、値を属性へ出す差し替えにする
jest.mock('qrcode.react', () => ({
  QRCodeSVG: ({ value, ...props }: { value: string; 'aria-label': string; role: string }) => (
    <span data-testid="qr" data-value={value} aria-label={props['aria-label']} role={props.role} />
  ),
}));

const mockReplace = jest.fn();
let mockId = 'o1';
jest.mock('next/navigation', () => ({
  useRouter: () => ({ push: jest.fn(), replace: mockReplace, back: jest.fn() }),
  useParams: () => ({ id: mockId }),
}));

const mockedGet = orderApi.get as jest.Mock;
const mockedAttribution = orderApi.attribution as jest.Mock;
const mockedInvalidate = orderApi.invalidateAttribution as jest.Mock;
const mockedReissue = orderApi.reissueReceiptToken as jest.Mock;
const mockedCorrectionStatus = orderApi.attributionCorrection as jest.Mock;
const mockedCorrect = orderApi.correctAttributionPoints as jest.Mock;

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

const completedOrder: Order = {
  business_contact_permissions: [],
  completion_invalidated: false,
  accrued_remuneration: 0,
  total_duration_minutes: 60,
  total_remuneration: 7000,
  requires_attention: false,
  unresolved_special_service_count: 0,
  special_services: [],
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
  fee_lines: [],
  id: 'o1',
  status: 'COMPLETED',
  business_date: '2026-08-10',
  customer_name: '山田太郎',
  version: 3,
};

const attributed: OrderAttribution = {
  id: 501,
  attributed: true,
  member_code: '123456789012',
  source: 'COMPLETION',
  attributed_at: '2026-08-10T19:00:00Z',
  version: 0,
};

const invalidated: OrderAttribution = {
  id: 501,
  attributed: false,
  member_code: '123456789012',
  source: 'COMPLETION',
  attributed_at: '2026-08-10T19:00:00Z',
  invalidated_reason: '別人の来店を取り違えたため',
  invalidated_at: '2026-08-12T10:00:00Z',
  pending_correction_attribution_id: 501,
  pending_correction_member_code: '123456789012',
};

/**
 * 訂正を後回しにしたあと、正しい本人が再発行された伝票を申領し終えた状態。
 *
 * 現況は<b>その人の有効な帰属</b>に入れ替わり、差し引きが要るのは別人の古い記録（501）になる。
 */
const reclaimedByOther: OrderAttribution = {
  id: 502,
  attributed: true,
  member_code: '999999999999',
  source: 'RECEIPT_TOKEN',
  attributed_at: '2026-08-13T09:00:00Z',
  pending_correction_attribution_id: 501,
  pending_correction_member_code: '123456789012',
};

const renderPage = () => render(<OrderAttributionPage />);

/** 無効化して差し引きの節まで進める。 */
const invalidateAndOpenCorrection = async () => {
  fireEvent.change(await screen.findByLabelText('無効化の理由'), {
    target: { value: '取り違え' },
  });
  fireEvent.click(screen.getByRole('button', { name: '無効化する' }));
  return screen.findByLabelText('差し引くポイント');
};

describe('OrderAttributionPage', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockId = 'o1';
    mockedGet.mockResolvedValue(completedOrder);
    mockedAttribution.mockResolvedValue(attributed);
    mockedCorrectionStatus.mockResolvedValue({ granted_points: 100, corrected_points: 0 });
    meWith(['ORDER_MANAGE', 'POINT_ADJUST']);
  });

  it('見出しで受注を名指し、一覧へ戻るリンクを出す', async () => {
    renderPage();

    expect(screen.getByRole('heading', { level: 1, name: '会員帰属の訂正' })).toBeInTheDocument();
    expect(await screen.findByText('2026-08-10 / 山田太郎')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: '戻る' })).toHaveAttribute('href', '/store/1/orders');
  });

  it('帰属している受注では会員コードと成立の機構を出し、理由を添えて無効化できる', async () => {
    mockedInvalidate.mockResolvedValue(invalidated);
    renderPage();

    expect(await screen.findByText('123456789012')).toBeInTheDocument();
    expect(screen.getByText(/完了時の会員紐づけ/)).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText('無効化の理由'), {
      target: { value: '別人の来店を取り違えたため' },
    });
    fireEvent.click(screen.getByRole('button', { name: '無効化する' }));

    await waitFor(() =>
      // 受注から導かせず、画面が読み口で得た記録そのものを、その記録の版とともに名指す
      expect(mockedInvalidate).toHaveBeenCalledWith('o1', 0, {
        attribution_id: 501,
        reason: '別人の来店を取り違えたため',
      })
    );
    expect(notify.success).toHaveBeenCalledWith('帰属を無効化しました');
  });

  it('理由が空のまま無効化しようとしても要求を飛ばさない', async () => {
    renderPage();
    await screen.findByLabelText('無効化の理由');

    fireEvent.click(screen.getByRole('button', { name: '無効化する' }));

    // 理由はこの訂正の唯一の根拠。空のまま往復させると、サーバの 400 を待つ間に押し直せてしまう
    expect(await screen.findByText('無効化の理由を入力してください')).toBeInTheDocument();
    expect(mockedInvalidate).not.toHaveBeenCalled();
  });

  it.each(['COMPLETION', 'RECEIPT_TOKEN'] as const)(
    '無効化だけではポイントが戻らないことを操作の手前で述べる（%s）',
    async source => {
      // 台帳へ波及しないことを事後に知ると、誤付与が残ったまま訂正が済んだと見なされる。
      // 成立の機構によらず同じ文言を出す — どちらの経路でも台帳は動かない
      mockedAttribution.mockResolvedValue({ ...attributed, source });
      renderPage();

      expect(await screen.findByText(/付与済みのポイントは自動では戻りません/)).toBeInTheDocument();
      expect(screen.getByText(/差し引く手続きへ進みます/)).toBeInTheDocument();
    }
  );

  it('無効化に成功すると、そのまま差し引きの節へ送られること', async () => {
    mockedInvalidate.mockResolvedValue(invalidated);
    renderPage();

    // ここで通常の表示へ戻すと、誤って付与された分が相手の台帳に残ったまま「訂正が済んだ」ことになり、
    // やり残しに気づく機会がどこにも無くなる
    await invalidateAndOpenCorrection();
    expect(screen.getByRole('heading', { level: 2, name: '誤付与の差し引き' })).toBeInTheDocument();
    expect(screen.queryByLabelText('無効化の理由')).not.toBeInTheDocument();
    // 宛先は今まさに倒した記録そのもの。受注から導き直さない
    expect(mockedCorrectionStatus).toHaveBeenCalledWith('o1', 501);
    // 応答が訂正後の現況を持つので、読み込み表示を挟んで取り直さない
    expect(mockedAttribution).toHaveBeenCalledTimes(1);
  });

  it('差し引きは倒した帰属記録を名指し、付与の全額を既定値に取ること', async () => {
    mockedInvalidate.mockResolvedValue(invalidated);
    mockedCorrect.mockResolvedValue({ granted_points: 100, corrected_points: 100 });
    renderPage();

    // 取得できてからフォームを起こすので、既定値は最初に描かれたフレームから入っている
    expect(await invalidateAndOpenCorrection()).toHaveValue(100);

    // 差し引きが済めば残りの誤付与は無くなる。畳んだ後に現況を取り直すので、その応答を用意する
    mockedAttribution.mockResolvedValue({
      ...invalidated,
      pending_correction_attribution_id: undefined,
      pending_correction_member_code: undefined,
    });
    fireEvent.change(screen.getByLabelText('訂正の理由'), { target: { value: '誤付与の訂正' } });
    fireEvent.click(screen.getByRole('button', { name: '差し引く' }));

    await waitFor(() =>
      expect(mockedCorrect).toHaveBeenCalledWith('o1', {
        // 顧客に今紐づく会員ではなく、この帰属記録が持つ会員へ届かせる
        attribution_id: 501,
        points: 100,
        reason: '誤付与の訂正',
        idempotency_key: expect.any(String),
      })
    );
    // 差し引きを終えると通常の表示へ戻り、正しい本人への再発行に進める
    expect(await screen.findByRole('button', { name: '伝票QRを再発行' })).toBeInTheDocument();
  });

  it('付与の無い来店では差し引く欄を出さないこと', async () => {
    mockedInvalidate.mockResolvedValue(invalidated);
    mockedCorrectionStatus.mockResolvedValue({ granted_points: 0, corrected_points: 0 });
    renderPage();

    fireEvent.change(await screen.findByLabelText('無効化の理由'), {
      target: { value: '取り違え' },
    });
    fireEvent.click(screen.getByRole('button', { name: '無効化する' }));

    expect(await screen.findByText(/差し引く分はありません/)).toBeInTheDocument();
    expect(screen.queryByLabelText('差し引くポイント')).not.toBeInTheDocument();
  });

  describe('差し引くポイントの検証', () => {
    beforeEach(() => mockedInvalidate.mockResolvedValue(invalidated));

    it('空欄のまま送っても要求を飛ばさないこと', async () => {
      // 空欄の valueAsNumber は NaN で、null でも空文字でもないため required は素通りする。
      // そのまま送ると JSON の null になり、欄の傍ではなくサーバの失敗として返ってくる
      renderPage();
      const input = await invalidateAndOpenCorrection();
      fireEvent.change(input, { target: { value: '' } });
      fireEvent.change(screen.getByLabelText('訂正の理由'), { target: { value: '誤付与の訂正' } });
      fireEvent.click(screen.getByRole('button', { name: '差し引く' }));

      expect(await screen.findByText('差し引くポイントを入力してください')).toBeInTheDocument();
      expect(mockedCorrect).not.toHaveBeenCalled();
    });

    it('小数のまま送っても要求を飛ばさないこと', async () => {
      // noValidate は type="number" の暗黙の step=1 も止める。これが無いと 1.5 が int の points へ届く
      renderPage();
      const input = await invalidateAndOpenCorrection();
      fireEvent.change(input, { target: { value: '1.5' } });
      fireEvent.change(screen.getByLabelText('訂正の理由'), { target: { value: '誤付与の訂正' } });
      fireEvent.click(screen.getByRole('button', { name: '差し引く' }));

      expect(
        await screen.findByText('差し引くポイントは整数で入力してください')
      ).toBeInTheDocument();
      expect(mockedCorrect).not.toHaveBeenCalled();
    });
  });

  it('差し引きを後に回すと通常の表示へ戻り、差し引きへの導線が残ること', async () => {
    mockedInvalidate.mockResolvedValue(invalidated);
    renderPage();
    await invalidateAndOpenCorrection();

    // 畳んだ後に現況を取り直す。差し引いていないので、残りの誤付与はそのまま名指される
    mockedAttribution.mockResolvedValue(invalidated);
    fireEvent.click(screen.getByRole('button', { name: '後で行う' }));

    expect(await screen.findByRole('button', { name: 'ポイントを差し引く' })).toBeInTheDocument();
    expect(mockedCorrect).not.toHaveBeenCalled();
  });

  it('再発行が前の QR を殺すことを、押す手前で名乗る', async () => {
    // 2 度目の再発行は前に渡した QR を失効させる。押した後では取り戻せない副作用なので、
    // ボタンと同じ画面に出ていなければ操作者は自覚しないまま客の手元の QR を殺す
    mockedAttribution.mockResolvedValue(invalidated);
    renderPage();

    expect(await screen.findByText(/前に発行した伝票QRは使えなくなります/)).toBeInTheDocument();
  });

  it('完了を無効化した受注では再発行の案内とボタンを出さない', async () => {
    mockedGet.mockResolvedValue({ ...completedOrder, completion_invalidated: true });
    mockedAttribution.mockResolvedValue(invalidated);
    renderPage();

    expect(await screen.findByText('無効化した受注に伝票は発行できません。')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '伝票QRを再発行' })).not.toBeInTheDocument();
    expect(screen.queryByText(/この来店を取り戻せます/)).not.toBeInTheDocument();
    expect(mockedReissue).not.toHaveBeenCalled();
  });

  it('再発行した伝票の生値を、Esc で閉じないダイアログの QR が運ぶ', async () => {
    mockedAttribution.mockResolvedValue(invalidated);
    mockedReissue.mockResolvedValue({ receipt_token: 'raw-token-value' });
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: '伝票QRを再発行' }));

    const qr = await screen.findByTestId('qr');
    // 生値そのものへ退行しても描画は変わらないため、QR が運ぶ値を断言する
    expect(qr).toHaveAttribute('data-value', expect.stringContaining('raw-token-value'));
    expect(qr.getAttribute('data-value')).toContain('/member/receipts#');
    expect(screen.getByRole('dialog')).toHaveTextContent('再発行から 90 日以内');

    // 生値はこの応答にしか無い。誤って閉じると客が来店を取り戻す手段ごと消える
    fireEvent.keyDown(document.body, { key: 'Escape' });
    expect(screen.getByTestId('qr')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Close' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '閉じて一覧へ' }));
    expect(mockReplace).toHaveBeenCalledWith('/store/1/orders');
  });

  it('再読込では再発行した伝票を出し直さない', async () => {
    mockedAttribution.mockResolvedValue(invalidated);
    mockedReissue.mockResolvedValue({ receipt_token: 'raw-token-value' });
    const { unmount } = renderPage();
    fireEvent.click(await screen.findByRole('button', { name: '伝票QRを再発行' }));
    await screen.findByTestId('qr');

    unmount();
    renderPage();

    expect(await screen.findByRole('button', { name: '伝票QRを再発行' })).toBeInTheDocument();
    expect(screen.queryByTestId('qr')).not.toBeInTheDocument();
  });

  it('帰属したことのない受注では再発行の導線を出さない', async () => {
    mockedAttribution.mockResolvedValue({ attributed: false });
    renderPage();

    expect(await screen.findByText(/訂正の対象ではありません/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '伝票QRを再発行' })).not.toBeInTheDocument();
  });

  it('現況を読めなかったときは領域が失敗を名乗り、訂正の導線を出さない', async () => {
    // 読めなかった現況を「未帰属」で描くと、他人の来店が残っているのに再発行を勧めることになる
    mockedAttribution.mockRejectedValue(new Error('boom'));
    renderPage();

    expect(await screen.findByText('帰属の状況を取得できませんでした')).toBeInTheDocument();
    expect(screen.queryByLabelText('無効化の理由')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '伝票QRを再発行' })).not.toBeInTheDocument();
  });

  it('受注が見つからなければ一覧への導線だけを出す', async () => {
    mockedGet.mockRejectedValue({ response: { status: 404 } });
    renderPage();

    expect(await screen.findByText('受注が見つかりません。')).toBeInTheDocument();
    expect(screen.queryByLabelText('無効化の理由')).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'オーダー一覧へ' })).toHaveAttribute(
      'href',
      '/store/1/orders'
    );
  });

  it('完了していない受注では訂正の導線を出さない', async () => {
    // 帰属が生まれるのは完了と事後申領の瞬間だけ。URL を直に開いても未完了の受注では何も操作させない
    mockedGet.mockResolvedValue({ ...completedOrder, status: 'CONFIRMED' });
    renderPage();

    expect(
      await screen.findByText('完了した受注だけが会員帰属を訂正できます。')
    ).toBeInTheDocument();
    expect(screen.queryByLabelText('無効化の理由')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '伝票QRを再発行' })).not.toBeInTheDocument();
  });

  it('正しい本人が申領を済ませた後でも、残っている誤付与の差し引きへ戻れること', async () => {
    // 後回しにした差し引きは、その間に現況が別人の有効な帰属へ入れ替わると受注からは名指せなくなる。
    // ここに導線が無いと、誤付与は相手の台帳に残ったまま二度と辿り着けない
    mockedAttribution.mockResolvedValue(reclaimedByOther);
    renderPage();

    expect(await screen.findByText(/差し引かれていないポイントが残っています/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'ポイントを差し引く' }));

    // 宛先はサーバが名指す古い記録（501）。現況の 502 を訂正すると、取り戻したばかりの来店を消す
    await waitFor(() => expect(mockedCorrectionStatus).toHaveBeenCalledWith('o1', 501));
    expect(await screen.findByText(/123456789012 の台帳から差し引きます/)).toBeInTheDocument();
  });

  it('残っている誤付与が無ければ差し引きへの導線を出さないこと', async () => {
    mockedAttribution.mockResolvedValue({
      ...invalidated,
      pending_correction_attribution_id: undefined,
      pending_correction_member_code: undefined,
    });
    renderPage();

    await screen.findByText(/前に発行した伝票QRは使えなくなります/);
    expect(screen.queryByRole('button', { name: 'ポイントを差し引く' })).not.toBeInTheDocument();
  });

  it('ポイント調整の権限が無ければ無効化の導線も差し引きの導線も出さないこと', async () => {
    // 無効化は POINT_ADJUST 限定。押せる導線として描くと、理由を入力し終えてから拒否されることになる
    meWith(['ORDER_MANAGE']);
    mockedAttribution.mockResolvedValue(reclaimedByOther);
    renderPage();

    expect(await screen.findByText(/ポイント調整の権限が必要です/)).toBeInTheDocument();
    expect(screen.queryByLabelText('無効化の理由')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'ポイントを差し引く' })).not.toBeInTheDocument();
  });

  it('差し引きの送信中は戻れないこと', async () => {
    // 送信中に離れると、訂正が成立したか分からないまま冪等キーが失われる。開き直しでは別のキーになり、
    // 二重に引かれたのかどうかを操作者が判じられない
    mockedInvalidate.mockResolvedValue(invalidated);
    let settle: (value: unknown) => void = () => {};
    mockedCorrect.mockReturnValue(
      new Promise(resolve => {
        settle = resolve;
      })
    );
    renderPage();

    await invalidateAndOpenCorrection();
    fireEvent.change(screen.getByLabelText('訂正の理由'), { target: { value: '誤付与の訂正' } });
    fireEvent.click(screen.getByRole('button', { name: '差し引く' }));

    await screen.findByRole('button', { name: '処理中...' });
    expect(screen.queryByRole('link', { name: '戻る' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '戻る' })).toBeDisabled();

    await act(async () => settle({ granted_points: 100, corrected_points: 100 }));
    await waitFor(() => expect(notify.success).toHaveBeenCalled());
    expect(await screen.findByRole('link', { name: '戻る' })).toBeInTheDocument();
  });

  it('再発行の送信中は戻れないこと', async () => {
    // 生値は応答にしか現れない。待っている間に離れると、新しい QR は誰の手にも渡らず前の QR だけが死ぬ
    mockedAttribution.mockResolvedValue(invalidated);
    let settle: (value: unknown) => void = () => {};
    mockedReissue.mockReturnValue(
      new Promise(resolve => {
        settle = resolve;
      })
    );
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: '伝票QRを再発行' }));

    await screen.findByRole('button', { name: '発行中...' });
    expect(screen.getByRole('button', { name: '戻る' })).toBeDisabled();
    await act(async () => settle({ receipt_token: 'raw-token-value' }));
    expect(await screen.findByTestId('qr')).toBeInTheDocument();
  });

  it('帰属記録の版が古ければ入力を残して止め、読み込むと最新の記録と版で無効化できる', async () => {
    mockedInvalidate
      .mockRejectedValueOnce({
        response: { status: 412, data: { error: '他の操作と競合しました' } },
      })
      .mockResolvedValue(invalidated);
    mockedAttribution
      .mockResolvedValueOnce(attributed)
      .mockResolvedValue({ ...attributed, id: 503, member_code: '555555555555', version: 2 });
    renderPage();

    fireEvent.change(await screen.findByLabelText('無効化の理由'), {
      target: { value: '取り違え' },
    });
    fireEvent.click(screen.getByRole('button', { name: '無効化する' }));

    // 取り直すと理由の欄が播き直されるので、自動では取り直さない。止めた理由と読み込みの口を無効化のそばに出す
    const load = await screen.findByRole('button', { name: LOAD_LATEST_LABEL });
    const submit = await screen.findByRole('button', { name: '無効化する' });
    expect(submit.closest('form')).toContainElement(load);
    expect(submit).toBeDisabled();
    expect(screen.getByLabelText('無効化の理由')).toHaveValue('取り違え');
    expect(mockedAttribution).toHaveBeenCalledTimes(1);
    expect(notify.error).not.toHaveBeenCalled();

    // 読み込みは帰属の現況（版を運ぶ読み口）を取り直す
    await waitFor(() => expect(load).toBeEnabled());
    fireEvent.click(load);
    expect(await screen.findByText('555555555555')).toBeInTheDocument();
    expect(mockedAttribution).toHaveBeenCalledTimes(2);
    expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('無効化の理由'), { target: { value: '取り違え' } });
    await waitFor(() => expect(screen.getByRole('button', { name: '無効化する' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: '無効化する' }));
    await waitFor(() =>
      expect(mockedInvalidate).toHaveBeenLastCalledWith('o1', 2, {
        attribution_id: 503,
        reason: '取り違え',
      })
    );
  });

  it('無効化の失敗はサーバの文言をそのまま知らせ、入力を残す', async () => {
    mockedInvalidate.mockRejectedValue({
      response: { data: { message: 'この受注は会員へ帰属していません' } },
    });
    renderPage();

    fireEvent.change(await screen.findByLabelText('無効化の理由'), {
      target: { value: '取り違え' },
    });
    fireEvent.click(screen.getByRole('button', { name: '無効化する' }));

    await waitFor(() =>
      expect(notify.error).toHaveBeenCalledWith('この受注は会員へ帰属していません')
    );
    expect(screen.getByLabelText('無効化の理由')).toHaveValue('取り違え');
  });
});

test('帰属記録の複合キーが変わったら旧上限と理由を隠す', async () => {
  let resolve!: (value: { granted_points: number; corrected_points: number }) => void;
  mockedCorrectionStatus
    .mockResolvedValueOnce({ granted_points: 100, corrected_points: 0 })
    .mockReturnValueOnce(
      new Promise(done => {
        resolve = done;
      })
    );
  const props = {
    orderId: 'o1',
    attributionId: 1,
    correction: { busy: false, write: jest.fn() },
    onDone: jest.fn(),
  };
  const { rerender } = render(<AttributionCorrectionStep {...props} attributionId={1} />);
  fireEvent.change(await screen.findByLabelText('訂正の理由'), { target: { value: '旧理由' } });
  rerender(<AttributionCorrectionStep {...props} attributionId={2} />);
  expect(screen.queryByLabelText('訂正の理由')).not.toBeInTheDocument();
  await act(async () => resolve({ granted_points: 200, corrected_points: 50 }));
  expect(await screen.findByLabelText('差し引くポイント')).toHaveValue(150);
  expect(screen.getByLabelText('訂正の理由')).toHaveValue('');
});

test('旧受注の無効化応答は別受注の現況・通知・差し引きの節へ反映しない', async () => {
  let resolve!: (value: OrderAttribution) => void;
  mockId = 'o1';
  meWith(['POINT_ADJUST']);
  mockedGet.mockResolvedValue(completedOrder);
  mockedAttribution.mockResolvedValue(attributed);
  mockedInvalidate.mockReturnValueOnce(
    new Promise(done => {
      resolve = done;
    })
  );
  const { rerender } = render(<OrderAttributionPage />);
  fireEvent.change(await screen.findByLabelText('無効化の理由'), { target: { value: '訂正' } });
  fireEvent.click(screen.getByRole('button', { name: '無効化する' }));
  await waitFor(() => expect(mockedInvalidate).toHaveBeenCalled());
  mockedGet.mockResolvedValue({ ...completedOrder, id: 'o2' });
  mockedAttribution.mockResolvedValue({ ...attributed, id: 502, member_code: '999999999999' });
  mockId = 'o2';
  rerender(<OrderAttributionPage />);
  await screen.findByText('999999999999');
  await act(async () => resolve(invalidated));
  expect(screen.getByText('999999999999')).toBeInTheDocument();
  expect(screen.queryByText('誤付与の差し引き')).not.toBeInTheDocument();
  expect(notify.success).not.toHaveBeenCalled();
});
