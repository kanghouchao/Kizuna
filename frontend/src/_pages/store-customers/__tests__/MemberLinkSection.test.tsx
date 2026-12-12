import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { notify } from '@/shared/notify';
import { MemberLinkSection } from '../ui/MemberLinkSection';
import { customerApi } from '@/entities/customer';
import { useMe } from '@/entities/user';
import type { PermissionCode } from '@/entities/user';

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

jest.mock('@/entities/user/model/MeContext', () => ({
  ...jest.requireActual('@/entities/user/model/MeContext'),
  useMe: jest.fn(),
}));

jest.mock('@/entities/customer', () => ({
  customerApi: {
    linkMember: jest.fn(),
    unlinkMember: jest.fn(),
    memberLink: jest.fn(),
    memberLinkHistory: jest.fn(),
    memberPointBalance: jest.fn(),
    adjustPoints: jest.fn(),
  },
}));

const mockedApi = customerApi as jest.Mocked<typeof customerApi>;
const mockedNotify = notify as unknown as { error: jest.Mock; success: jest.Mock };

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

/** 未紐づけはサーバが 404 で返す（本体で表さない）。 */
const notLinked = { response: { status: 404 } };

/** 現に有効な紐づけの応答。 */
const currentLink = {
  id: 'l2',
  version: 1,
  linked: true,
  member_code: '123456789012',
  linked_at: '2026-08-01T10:00:00+09:00',
};

/** 履歴 1 頁分。既定は 1 ページで完結する。 */
function historyPage(rows: unknown[], page = 0, pageCount = 1) {
  return { rows, page, pageCount, total: rows.length } as never;
}

const activeRow = {
  id: 'l2',
  reason: 'MEMBER_CODE',
  member_code: '123456789012',
  status: 'ACTIVE' as const,
  linked_at: '2026-08-01T10:00:00+09:00',
  linked_by_name: '山田次郎',
};

const releasedRow = {
  id: 'l1',
  reason: 'MEMBER_CODE',
  member_code: '999999999999',
  status: 'RELEASED' as const,
  linked_at: '2026-07-01T10:00:00+09:00',
  linked_by_name: '田中花子',
  released_at: '2026-07-15T10:00:00+09:00',
  released_by_name: '山田次郎',
};

describe('MemberLinkSection', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedApi.memberLink.mockRejectedValue(notLinked);
    mockedApi.memberLinkHistory.mockResolvedValue(historyPage([]));
    mockedApi.memberPointBalance.mockResolvedValue({ linked: false });
    meWith(['CUSTOMER_MANAGE']);
  });

  it('変更理由がなければ変更できず、確認した区間と理由を送ること', async () => {
    mockedApi.memberLink.mockResolvedValue({ ...currentLink, id: 'l2' } as never);
    render(<MemberLinkSection customerId="c1" />);
    await screen.findByText('紐づけ済み');
    fireEvent.change(screen.getByLabelText('会員コード'), { target: { value: '999999999999' } });
    fireEvent.click(screen.getByRole('button', { name: '変更する' }));
    expect(await screen.findByText('操作理由を入力してください')).toBeInTheDocument();
    expect(mockedApi.linkMember).not.toHaveBeenCalled();
    fireEvent.change(screen.getByLabelText('操作理由'), {
      target: { value: '本人確認による変更' },
    });
    fireEvent.click(screen.getByRole('button', { name: '変更する' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(within(dialog).getByText(/123456789012/)).toBeInTheDocument();
    fireEvent.click(within(dialog).getByRole('button', { name: '変更する' }));
    await waitFor(() =>
      expect(mockedApi.linkMember).toHaveBeenCalledWith('c1', {
        member_code: '999999999999',
        expected_link_id: 'l2',
        operation_reason: '本人確認による変更',
      })
    );
  });

  it('権限がない場合は関連情報を照会せず操作を出さないこと', async () => {
    meWith(['POINT_ADJUST']);
    render(<MemberLinkSection customerId="c1" />);
    expect(screen.queryByText('会員紐づけ')).not.toBeInTheDocument();
    expect(mockedApi.memberLink).not.toHaveBeenCalled();
    expect(mockedApi.memberLinkHistory).not.toHaveBeenCalled();
  });

  it('競合後の履歴再取得に失敗したら、再試行して新しい区間を再確認してから送ること', async () => {
    mockedApi.memberLink
      .mockResolvedValueOnce(currentLink)
      .mockResolvedValue({ ...currentLink, id: 'l3', member_code: '888888888888' });
    mockedApi.memberLinkHistory
      .mockResolvedValueOnce(historyPage([]))
      .mockRejectedValueOnce(new Error('network'))
      .mockResolvedValue(historyPage([{ ...activeRow, operation_reason: '別担当者の確認' }]));
    mockedApi.linkMember
      .mockRejectedValueOnce({ isAxiosError: true, response: { status: 409 } })
      .mockResolvedValue(currentLink);
    render(<MemberLinkSection customerId="c1" />);
    await screen.findByText('紐づけ済み');
    fireEvent.change(screen.getByLabelText('会員コード'), { target: { value: '999999999999' } });
    fireEvent.change(screen.getByLabelText('操作理由'), { target: { value: '本人確認' } });
    fireEvent.click(screen.getByRole('button', { name: '変更する' }));
    fireEvent.click(
      within(await screen.findByRole('alertdialog')).getByRole('button', { name: '変更する' })
    );
    await screen.findByText('888888888888');
    expect(screen.getByLabelText('操作理由')).toHaveValue('本人確認');
    expect(mockedApi.linkMember).toHaveBeenCalledTimes(1);
    const failure = await screen.findByRole('alert');
    expect(screen.getByRole('button', { name: '変更する' })).toBeDisabled();
    expect(screen.getByRole('button', { name: '解除' })).toBeDisabled();
    fireEvent.click(within(failure).getByRole('button', { name: '再試行' }));
    await screen.findByText('成立・変更理由: 別担当者の確認');
    expect(screen.getByLabelText('操作理由')).toHaveValue('本人確認');
    fireEvent.click(screen.getByRole('button', { name: '変更する' }));
    const confirmation = await screen.findByRole('alertdialog');
    expect(within(confirmation).getByText(/888888888888/)).toBeInTheDocument();
    fireEvent.click(within(confirmation).getByRole('button', { name: '変更する' }));
    await waitFor(() =>
      expect(mockedApi.linkMember).toHaveBeenLastCalledWith('c1', {
        member_code: '999999999999',
        expected_link_id: 'l3',
        operation_reason: '本人確認',
      })
    );
  });

  it('紐づけが無ければ未紐づけを示し、履歴も空表示になること', async () => {
    render(<MemberLinkSection customerId="c1" />);

    expect(await screen.findByText('紐づけ履歴がありません')).toBeInTheDocument();
    expect(screen.getByText('未紐づけ')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '解除' })).not.toBeInTheDocument();
  });

  it('ACTIVE の区間があれば紐づけ済みバッジと会員コードを出し、履歴の実行者・日時を表示すること', async () => {
    mockedApi.memberLink.mockResolvedValue(currentLink);
    mockedApi.memberLinkHistory.mockResolvedValue(historyPage([activeRow, releasedRow]));

    render(<MemberLinkSection customerId="c1" />);

    // 状態行と履歴行の 2 箇所に出る
    expect(await screen.findAllByText('紐づけ済み')).toHaveLength(2);
    expect(screen.getAllByText('123456789012')).toHaveLength(2);
    expect(screen.getByText('999999999999')).toBeInTheDocument();
    expect(screen.getByText('解除済み')).toBeInTheDocument();
    // 実行者名は紐づけ・解除の両列に出る
    expect(screen.getByText(/田中花子・/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '解除' })).toBeInTheDocument();
  });

  it('会員コードを入力して紐づけると API を呼び、履歴を取り直すこと', async () => {
    mockedApi.linkMember.mockResolvedValue({ ...currentLink });

    render(<MemberLinkSection customerId="c1" />);
    await screen.findByText('紐づけ履歴がありません');

    fireEvent.change(screen.getByLabelText('会員コード'), {
      target: { value: '123456789012' },
    });
    fireEvent.click(screen.getByRole('button', { name: '紐づける' }));

    await waitFor(() =>
      expect(mockedApi.linkMember).toHaveBeenCalledWith('c1', {
        member_code: '123456789012',
        expected_link_id: undefined,
        operation_reason: undefined,
      })
    );
    // 初回ロード + 紐づけ後の取り直し
    await waitFor(() => expect(mockedApi.memberLinkHistory).toHaveBeenCalledTimes(2));
    // 現況も取り直す（紐づけ先が変わるのはこの読み口が答える事実）
    await waitFor(() => expect(mockedApi.memberLink).toHaveBeenCalledTimes(2));
    // 紐づく先が変われば残高の指す台帳も変わる
    expect(mockedApi.memberPointBalance).toHaveBeenCalledTimes(2);
    expect(mockedNotify.success).toHaveBeenCalledWith('会員を紐づけました');
  });

  it('409 のサーバー文言をそのまま toast に出すこと', async () => {
    mockedApi.linkMember.mockRejectedValue({
      isAxiosError: true,
      response: { status: 409, data: { error: 'この会員は既に他の顧客と紐づいています' } },
    });

    render(<MemberLinkSection customerId="c1" />);
    await screen.findByText('紐づけ履歴がありません');

    fireEvent.change(screen.getByLabelText('会員コード'), {
      target: { value: '123456789012' },
    });
    fireEvent.click(screen.getByRole('button', { name: '紐づける' }));

    await waitFor(() =>
      expect(mockedNotify.error).toHaveBeenCalledWith('この会員は既に他の顧客と紐づいています')
    );
  });

  it('現況が 404 なら未紐づけとして操作を解放すること', async () => {
    // 404 は「取れなかった」ではなく「紐づいていない」— 操作を止める理由にならない
    render(<MemberLinkSection customerId="c1" />);

    expect(await screen.findByText('未紐づけ')).toBeInTheDocument();
    expect(screen.queryByText('紐づけ状態は不明です')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '解除' })).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('会員コード'), {
      target: { value: '123456789012' },
    });
    expect(screen.getByRole('button', { name: '紐づける' })).toBeEnabled();
  });

  it('現況が 200 なら紐づけ済みとして解除の導線を出すこと', async () => {
    mockedApi.memberLink.mockResolvedValue(currentLink);

    render(<MemberLinkSection customerId="c1" />);

    expect(await screen.findByText('紐づけ済み')).toBeInTheDocument();
    expect(screen.getByText('123456789012')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '解除' })).toBeInTheDocument();
    expect(screen.queryByText('未紐づけ')).not.toBeInTheDocument();
  });

  it('現況の取得に失敗している間は未紐づけ表示にせず、紐づけ操作を無効化すること', async () => {
    // 404 以外の失敗は現況が不明。POST は既存の有効区間を置き換えるため、
    // 未読込のまま操作させると読み取り失敗が誤解除に化ける
    mockedApi.memberLink.mockRejectedValue(new Error('network'));

    render(<MemberLinkSection customerId="c1" />);

    expect(await screen.findByText('紐づけ状態は不明です')).toBeInTheDocument();
    expect(screen.queryByText('未紐づけ')).not.toBeInTheDocument();
    expect(mockedNotify.error).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText('会員コード'), {
      target: { value: '123456789012' },
    });
    expect(screen.getByRole('button', { name: '紐づける' })).toBeDisabled();
  });

  it.each([false, true])(
    '履歴の初回読込・失敗・再試行中は操作を止め、成功後に解放すること（関連あり: %s）',
    async linked => {
      if (linked) mockedApi.memberLink.mockResolvedValue(currentLink);
      let rejectHistory!: (reason: Error) => void;
      let resolveHistory!: (value: ReturnType<typeof historyPage>) => void;
      mockedApi.memberLinkHistory
        .mockReturnValueOnce(
          new Promise((_, reject) => {
            rejectHistory = reject;
          })
        )
        .mockReturnValueOnce(
          new Promise(resolve => {
            resolveHistory = resolve;
          })
        );
      render(<MemberLinkSection customerId="c1" />);
      await screen.findByText(linked ? '紐づけ済み' : '未紐づけ');
      const action = screen.getByRole('button', { name: linked ? '変更する' : '紐づける' });
      expect(action).toBeDisabled();
      if (linked) expect(screen.getByRole('button', { name: '解除' })).toBeDisabled();

      await act(async () => rejectHistory(new Error('network')));
      const region = await screen.findByRole('alert');
      expect(within(region).getByText('会員紐づけの履歴取得に失敗しました')).toBeInTheDocument();
      expect(action).toBeDisabled();
      if (linked) expect(screen.getByRole('button', { name: '解除' })).toBeDisabled();
      fireEvent.click(action);
      expect(mockedApi.linkMember).not.toHaveBeenCalled();
      expect(mockedApi.unlinkMember).not.toHaveBeenCalled();

      fireEvent.click(within(region).getByRole('button', { name: '再試行' }));
      expect(action).toBeDisabled();
      if (linked) expect(screen.getByRole('button', { name: '解除' })).toBeDisabled();
      await act(async () => resolveHistory(historyPage(linked ? [activeRow] : [])));
      await waitFor(() => expect(action).toBeEnabled());
      if (linked) expect(screen.getByRole('button', { name: '解除' })).toBeEnabled();
    }
  );

  it('現況の再試行は、書き込みが相手にする現況・履歴・残高をまとめて取り直すこと', async () => {
    mockedApi.memberLink.mockRejectedValueOnce(new Error('network'));
    render(<MemberLinkSection customerId="c1" />);
    const region = (await screen.findByText('会員の関連状態の取得に失敗しました')).closest(
      '[role="alert"]'
    ) as HTMLElement;
    await waitFor(() => expect(mockedApi.memberLinkHistory).toHaveBeenCalledTimes(1));

    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));

    expect(await screen.findByText('未紐づけ')).toBeInTheDocument();
    expect(mockedApi.memberLinkHistory).toHaveBeenCalledTimes(2);
    expect(mockedApi.memberPointBalance).toHaveBeenCalledTimes(2);
  });

  it('履歴の再試行は現況も取り直すこと', async () => {
    mockedApi.memberLinkHistory.mockRejectedValueOnce(new Error('network'));
    render(<MemberLinkSection customerId="c1" />);
    const region = (await screen.findByText('会員紐づけの履歴取得に失敗しました')).closest(
      '[role="alert"]'
    ) as HTMLElement;
    await waitFor(() => expect(mockedApi.memberLink).toHaveBeenCalledTimes(1));

    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));

    expect(await screen.findByText('紐づけ履歴がありません')).toBeInTheDocument();
    await waitFor(() => expect(mockedApi.memberLink).toHaveBeenCalledTimes(2));
  });

  it('紐づけの 404（会員コードの誤り）では関連状態の確かめ直しを案内しないこと', async () => {
    mockedApi.linkMember.mockRejectedValue({
      isAxiosError: true,
      response: { status: 404, data: { error: '会員コードに該当する会員が見つかりません' } },
    });
    render(<MemberLinkSection customerId="c1" />);
    await screen.findByText('紐づけ履歴がありません');

    fireEvent.change(screen.getByLabelText('会員コード'), { target: { value: '123456789012' } });
    fireEvent.click(screen.getByRole('button', { name: '紐づける' }));

    await waitFor(() =>
      expect(mockedNotify.error).toHaveBeenCalledWith('会員コードに該当する会員が見つかりません')
    );
    await waitFor(() => expect(screen.getByRole('button', { name: '紐づける' })).toBeEnabled());
    expect(screen.queryByText(/関連状態が変わりました/)).not.toBeInTheDocument();
  });

  it('ページ送りで次のページの履歴を取り直すこと', async () => {
    mockedApi.memberLinkHistory
      .mockResolvedValueOnce(historyPage([activeRow], 0, 2))
      .mockResolvedValueOnce(historyPage([releasedRow], 1, 2));

    render(<MemberLinkSection customerId="c1" />);

    fireEvent.click((await screen.findAllByRole('button', { name: '次へ' }))[0]);

    expect(await screen.findByText('999999999999')).toBeInTheDocument();
    expect(mockedApi.memberLinkHistory).toHaveBeenNthCalledWith(2, 'c1', 1);
    expect(screen.getAllByRole('button', { name: '次へ' })[0]).toBeDisabled();
  });

  it('解除は確認ダイアログの実行でのみ API を呼ぶこと', async () => {
    mockedApi.memberLink.mockResolvedValue(currentLink);
    mockedApi.memberLinkHistory.mockResolvedValue(historyPage([activeRow]));
    mockedApi.unlinkMember.mockResolvedValue(undefined);

    render(<MemberLinkSection customerId="c1" />);

    await screen.findByRole('button', { name: '解除' });
    fireEvent.change(screen.getByLabelText('操作理由'), { target: { value: '本人依頼' } });
    fireEvent.click(screen.getByRole('button', { name: '解除' }));
    fireEvent.click(await screen.findByRole('button', { name: 'キャンセル' }));
    expect(mockedApi.unlinkMember).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: '解除' }));
    fireEvent.click(await screen.findByRole('button', { name: '解除する' }));

    await waitFor(() =>
      expect(mockedApi.unlinkMember).toHaveBeenCalledWith(
        'c1',
        { id: 'l2', version: 1 },
        { operation_reason: '本人依頼' }
      )
    );
    // 解除で残高の指す台帳が無くなる
    await waitFor(() => expect(mockedApi.memberPointBalance).toHaveBeenCalledTimes(2));
  });

  it.each([412, 404])(
    '解除が %s で止まったら現況を取り直して確かめ直させ、取り直した紐づけの版で送ること',
    async status => {
      mockedApi.memberLink
        .mockResolvedValueOnce(currentLink)
        .mockResolvedValue({ ...currentLink, id: 'l3', version: 4, member_code: '888888888888' });
      mockedApi.memberLinkHistory.mockResolvedValue(historyPage([activeRow]));
      mockedApi.unlinkMember
        .mockRejectedValueOnce({ response: { status, data: {} } })
        .mockResolvedValue(undefined);

      render(<MemberLinkSection customerId="c1" />);
      await screen.findByRole('button', { name: '解除' });
      fireEvent.change(screen.getByLabelText('操作理由'), { target: { value: '本人依頼' } });
      fireEvent.click(screen.getByRole('button', { name: '解除' }));
      fireEvent.click(await screen.findByRole('button', { name: '解除する' }));

      expect(await screen.findByText('888888888888')).toBeInTheDocument();
      expect(screen.getByText(/関連状態が変わりました/)).toBeInTheDocument();
      expect(screen.getByLabelText('操作理由')).toHaveValue('本人依頼');
      await waitFor(() => expect(screen.getByRole('button', { name: '解除' })).toBeEnabled());
      fireEvent.click(screen.getByRole('button', { name: '解除' }));
      fireEvent.click(await screen.findByRole('button', { name: '解除する' }));
      await waitFor(() =>
        expect(mockedApi.unlinkMember).toHaveBeenLastCalledWith(
          'c1',
          { id: 'l3', version: 4 },
          { operation_reason: '本人依頼' }
        )
      );
    }
  );

  it('紐づけ済みなら会員台帳の残高を表示すること', async () => {
    mockedApi.memberLink.mockResolvedValue(currentLink);
    mockedApi.memberLinkHistory.mockResolvedValue(historyPage([activeRow]));
    mockedApi.memberPointBalance.mockResolvedValue({ linked: true, balance: 120 });

    render(<MemberLinkSection customerId="c1" />);

    expect(await screen.findByText('120 ポイント')).toBeInTheDocument();
  });

  it('未紐づけなら残高の数を出さないこと', async () => {
    render(<MemberLinkSection customerId="c1" />);

    // 台帳そのものが無いので、残高は 0 ではなく「無い」
    expect(await screen.findByText('—')).toBeInTheDocument();
  });

  it('残高を取得している間は、未紐づけの姿を先に出さないこと', async () => {
    // 「まだ読めていない」と「台帳が無い」は別の状態。読み込み中に — を出すと、
    // 到着の 1 フレーム手前で残高が無いと読める
    mockedApi.memberPointBalance.mockReturnValue(new Promise<never>(() => {}));

    render(<MemberLinkSection customerId="c1" />);

    // 履歴は先に着く。残り 1 つの「読み込み中...」は残高のもの
    await screen.findByText('紐づけ履歴がありません');
    expect(screen.getByText('読み込み中...')).toBeInTheDocument();
    expect(screen.queryByText('—')).not.toBeInTheDocument();
  });

  it('残高が読めないときは未紐づけの姿にせず、区画が自分で名乗って再試行できること', async () => {
    mockedApi.memberPointBalance.mockRejectedValueOnce(new Error('boom'));

    render(<MemberLinkSection customerId="c1" />);

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('ポイント残高の取得に失敗しました')).toBeInTheDocument();
    // 読めなかっただけの状態を「台帳が無い」と読ませない
    expect(screen.queryByText('—')).not.toBeInTheDocument();
    expect(mockedNotify.error).not.toHaveBeenCalled();

    mockedApi.memberPointBalance.mockResolvedValue({ linked: true, balance: 80 });
    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));

    expect(await screen.findByText('80 ポイント')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('POINT_ADJUST を持たなければ調整の導線を出さないこと', async () => {
    mockedApi.memberLink.mockResolvedValue(currentLink);
    mockedApi.memberLinkHistory.mockResolvedValue(historyPage([activeRow]));
    mockedApi.memberPointBalance.mockResolvedValue({ linked: true, balance: 120 });

    render(<MemberLinkSection customerId="c1" />);

    await screen.findByText('120 ポイント');
    expect(screen.queryByRole('button', { name: 'ポイント調整' })).not.toBeInTheDocument();
  });

  it('紐づけが無ければ、権限があっても調整の導線を出さないこと', async () => {
    meWith(['CUSTOMER_MANAGE', 'POINT_ADJUST']);

    render(<MemberLinkSection customerId="c1" />);

    await screen.findByText('紐づけ履歴がありません');
    expect(screen.queryByRole('button', { name: 'ポイント調整' })).not.toBeInTheDocument();
  });

  it('調整に成功したら、取り直さずに残高の表示を差し替えること', async () => {
    meWith(['CUSTOMER_MANAGE', 'POINT_ADJUST']);
    mockedApi.memberLink.mockResolvedValue(currentLink);
    mockedApi.memberLinkHistory.mockResolvedValue(historyPage([activeRow]));
    mockedApi.memberPointBalance.mockResolvedValue({ linked: true, balance: 120 });
    mockedApi.adjustPoints.mockResolvedValue({ linked: true, balance: 220 });

    render(<MemberLinkSection customerId="c1" />);

    fireEvent.click(await screen.findByRole('button', { name: 'ポイント調整' }));
    fireEvent.change(await screen.findByLabelText('増減ポイント'), { target: { value: '100' } });
    fireEvent.click(screen.getByRole('combobox', { name: '事由の分類' }));
    const category = await screen.findByRole('option', { name: '個別施策' });
    // Base UI の Item は pointerdown を経ていない mouse click を無視する
    fireEvent.pointerDown(category);
    fireEvent.click(category);
    fireEvent.change(screen.getByLabelText('事由'), { target: { value: '手動付与' } });
    fireEvent.click(screen.getByRole('button', { name: '調整する' }));

    expect(await screen.findByText('220 ポイント')).toBeInTheDocument();
    // 応答が調整後の残高を持つので読み直さない（読み込み表示で一瞬消えない）
    expect(mockedApi.memberPointBalance).toHaveBeenCalledTimes(1);
  });
});
