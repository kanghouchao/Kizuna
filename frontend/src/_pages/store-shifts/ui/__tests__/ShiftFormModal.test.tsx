import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { LOAD_LATEST_LABEL } from '@/shared/ui';
import { ShiftFormModal } from '../ShiftFormModal';
import { CastResponse } from '@/entities/cast';
import { ShiftResponse, shiftApi } from '@/entities/shift';
import { notify } from '@/shared/notify';
import { useVersionedWrite } from '@/shared/lib';

jest.mock('@/entities/shift', () => ({
  shiftApi: {
    create: jest.fn(),
    update: jest.fn(),
    delete: jest.fn(),
  },
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedCreate = shiftApi.create as jest.Mock;
const mockedUpdate = shiftApi.update as jest.Mock;
const mockedDelete = shiftApi.delete as jest.Mock;

const cast = (id: string, name: string): CastResponse => ({
  id,
  name,
  status: 'ENROLLED',
  invitation_status: 'NOT_INVITED',
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
  version: 0,
});

const CASTS = [cast('cast-1', 'キャストA'), cast('cast-2', 'キャストB')];

const EDITING: ShiftResponse = {
  id: 'shift-1',
  cast_id: 'cast-2',
  work_date: '2026-08-02',
  start_time: '19:30:00',
  end_time: '01:00:00',
  status: 'CONFIRMED',
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
  version: 0,
};

/** モーダル内のセレクトは上から キャスト・ステータス の順に並ぶ。 */
const CAST_SELECT = 0;
const STATUS_SELECT = 1;

type ModalProps = React.ComponentProps<typeof ShiftFormModal>;

/** 取り直した一覧。頁の reload と同じく、読めた行を返す */
const reloadShifts = jest.fn(async (): Promise<ShiftResponse[] | null> => []);

/** 画面と同じく、シフトの版を送る書き込みを親が持って渡す。 */
function Harness(props: Omit<ModalProps, 'writer'>) {
  const writer = useVersionedWrite(reloadShifts);
  return <ShiftFormModal {...props} writer={writer} />;
}

function renderModal(props: Partial<Omit<ModalProps, 'writer'>> = {}) {
  const onClose = jest.fn();
  const onSaved = jest.fn();
  const base = {
    open: true,
    onClose,
    casts: CASTS,
    editing: null,
    hasAttendance: false,
    defaultDate: '2026-08-01',
    onSaved,
  };
  const view = render(<Harness {...base} {...props} />);
  return {
    ...view,
    onClose,
    onSaved,
    rerenderWith: (next: Partial<Omit<ModalProps, 'writer'>>) =>
      view.rerender(<Harness {...base} {...props} {...next} />),
  };
}

function selectAt(index: number) {
  return screen.getAllByRole('combobox')[index];
}

/**
 * 選択中の項目の表示文言。素の select は選択済み option、shadcn Select はトリガの内容。
 */
function selectedLabel(index: number) {
  const el = selectAt(index);
  if (el.tagName === 'SELECT') {
    return (el as HTMLSelectElement).selectedOptions[0]?.textContent ?? '';
  }
  return el.textContent ?? '';
}

/**
 * 表示文言で項目を選ぶ。素の select は change、shadcn Select は開いてから項目を押す
 * （項目の確定には pointerdown が要る——click だけでは無視される）。
 */
async function pickOption(index: number, optionName: string) {
  const el = selectAt(index);
  if (el.tagName === 'SELECT') {
    const option = within(el).getByRole('option', { name: optionName }) as HTMLOptionElement;
    fireEvent.change(el, { target: { value: option.value } });
    return;
  }
  fireEvent.click(el);
  const option = await screen.findByRole('option', { name: optionName });
  // Base UI の Item は pointerdown を経ていない mouse click を無視する
  fireEvent.pointerDown(option);
  fireEvent.click(option);
}

function submit() {
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
}

describe('シフトフォームのセレクト配線と送信ペイロード', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedCreate.mockResolvedValue({});
    mockedUpdate.mockResolvedValue({});
    mockedDelete.mockResolvedValue(undefined);
  });

  it('新規作成では退店済みを候補と既定値から除き、停止中を選べること', async () => {
    renderModal({
      casts: [
        { ...cast('retired', '退店キャスト'), status: 'WITHDRAWN' },
        { ...cast('suspended', '停止キャスト'), status: 'SUSPENDED' },
      ],
    });
    expect(selectedLabel(CAST_SELECT)).toBe('停止キャスト');
    fireEvent.click(selectAt(CAST_SELECT));
    expect(await screen.findByRole('option', { name: '停止キャスト' })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: '退店キャスト' })).not.toBeInTheDocument();
  });

  it('退店済みの元キャストを維持したまま既存シフトを保存できること', async () => {
    renderModal({
      editing: EDITING,
      casts: [
        cast('cast-1', 'キャストA'),
        { ...cast('cast-2', '退店キャスト'), status: 'WITHDRAWN' },
      ],
    });
    expect(selectedLabel(CAST_SELECT)).toBe('退店キャスト');
    submit();
    await waitFor(() => expect(mockedUpdate).toHaveBeenCalledTimes(1));
    expect(mockedUpdate.mock.calls[0][1].cast_id).toBe('cast-2');
  });

  it('新規作成の既定値が先頭キャスト・未確定・秒付き時刻で送られること', async () => {
    renderModal();

    submit();

    await waitFor(() => expect(mockedCreate).toHaveBeenCalledTimes(1));
    const payload = mockedCreate.mock.calls[0][0];
    expect(payload).toEqual({
      cast_id: 'cast-1',
      work_date: '2026-08-01',
      start_time: '18:00:00',
      end_time: '23:00:00',
      status: 'TENTATIVE',
      // 公開が常態・隠蔽が例外。既定 = 非公開は毎日の明示公開を強い、漏れ＝出勤表が空白になる
      published: true,
    });
    // キー集合そのものが移行で増減しないことを固定する
    expect(Object.keys(payload).sort()).toEqual([
      'cast_id',
      'end_time',
      'published',
      'start_time',
      'status',
      'work_date',
    ]);
  });

  it('公開の切替を外して追加すると非公開で出生すること', async () => {
    // 内密の出勤は追加の瞬間から非公開でなければ守れない（ADR 0015）
    renderModal();

    fireEvent.click(screen.getByRole('switch', { name: '公式サイトに公開する' }));
    submit();

    await waitFor(() => expect(mockedCreate).toHaveBeenCalledTimes(1));
    expect(mockedCreate.mock.calls[0][0].published).toBe(false);
  });

  it('公開の切替に説明文が読み上げで紐づくこと', async () => {
    renderModal();

    const sw = screen.getByRole('switch', { name: '公式サイトに公開する' });
    const describedBy = sw.getAttribute('aria-describedby');
    expect(describedBy).toBeTruthy();
    const description = describedBy!
      .split(' ')
      .map(id => document.getElementById(id)?.textContent ?? '')
      .join('');
    expect(description).toContain('内密の出勤はここで外してから追加します');
  });

  it('未確定のあいだは公開サイトに出ない旨をステータス欄に紐づけて示すこと', async () => {
    renderModal();

    const hint = await screen.findByText('未確定のシフトは公開サイトに表示されません');
    expect(selectAt(STATUS_SELECT).getAttribute('aria-describedby')).toContain(hint.id);

    await pickOption(STATUS_SELECT, '確定');
    await waitFor(() =>
      expect(
        screen.queryByText('未確定のシフトは公開サイトに表示されません')
      ).not.toBeInTheDocument()
    );
  });

  it('編集でも未確定のシフトには案内を出し、確定のシフトには出さないこと', async () => {
    const { rerenderWith } = renderModal({ editing: EDITING });
    await waitFor(() => expect(selectedLabel(STATUS_SELECT)).toBe('確定'));
    expect(
      screen.queryByText('未確定のシフトは公開サイトに表示されません')
    ).not.toBeInTheDocument();

    rerenderWith({ editing: { ...EDITING, id: 'shift-2', status: 'TENTATIVE' } });
    expect(
      await screen.findByText('未確定のシフトは公開サイトに表示されません')
    ).toBeInTheDocument();
  });

  it('編集では公開の切替を出さないこと', async () => {
    // 既にタイムラインの目玉と公開パネルという二つの入口がある
    renderModal({ editing: EDITING });

    await waitFor(() => expect(selectedLabel(STATUS_SELECT)).toBe('確定'));
    expect(screen.queryByRole('switch', { name: '公式サイトに公開する' })).not.toBeInTheDocument();
  });

  it('新規作成時に先頭キャストと未確定が表示されること', async () => {
    renderModal();

    await waitFor(() => expect(selectedLabel(CAST_SELECT)).toBe('キャストA'));
    expect(selectedLabel(STATUS_SELECT)).toBe('未確定');
  });

  it('キャストを選び直すと選んだ ID が送られること', async () => {
    renderModal();

    await pickOption(CAST_SELECT, 'キャストB');
    submit();

    await waitFor(() => expect(mockedCreate).toHaveBeenCalledTimes(1));
    expect(mockedCreate.mock.calls[0][0].cast_id).toBe('cast-2');
  });

  it('ステータスを確定へ変えると CONFIRMED が送られること', async () => {
    renderModal();

    await pickOption(STATUS_SELECT, '確定');
    submit();

    await waitFor(() => expect(mockedCreate).toHaveBeenCalledTimes(1));
    expect(mockedCreate.mock.calls[0][0].status).toBe('CONFIRMED');
  });

  it('編集時は既存のキャストとステータスが表示されること', async () => {
    renderModal({ editing: EDITING });

    await waitFor(() => expect(selectedLabel(CAST_SELECT)).toBe('キャストB'));
    expect(selectedLabel(STATUS_SELECT)).toBe('確定');
  });

  it('編集を未変更で保存すると既存値と編集対象の行の版がそのまま更新に送られること', async () => {
    const { onSaved, onClose } = renderModal({ editing: { ...EDITING, version: 3 } });

    await waitFor(() => expect(selectedLabel(CAST_SELECT)).toBe('キャストB'));
    submit();

    await waitFor(() => expect(mockedUpdate).toHaveBeenCalledTimes(1));
    expect(mockedUpdate).toHaveBeenCalledWith(
      'shift-1',
      {
        cast_id: 'cast-2',
        work_date: '2026-08-02',
        start_time: '19:30:00',
        end_time: '01:00:00',
        status: 'CONFIRMED',
      },
      3
    );
    expect(mockedCreate).not.toHaveBeenCalled();
    await waitFor(() => expect(onSaved).toHaveBeenCalledTimes(1));
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('編集でステータスを未確定へ戻すと TENTATIVE が送られること', async () => {
    renderModal({ editing: EDITING });

    await waitFor(() => expect(selectedLabel(STATUS_SELECT)).toBe('確定'));
    await pickOption(STATUS_SELECT, '未確定');
    submit();

    await waitFor(() => expect(mockedUpdate).toHaveBeenCalledTimes(1));
    expect(mockedUpdate.mock.calls[0][1].status).toBe('TENTATIVE');
  });

  it('編集で別のキャストへ付け替えると新しい ID が送られること', async () => {
    renderModal({ editing: EDITING });

    await waitFor(() => expect(selectedLabel(CAST_SELECT)).toBe('キャストB'));
    await pickOption(CAST_SELECT, 'キャストA');
    submit();

    await waitFor(() => expect(mockedUpdate).toHaveBeenCalledTimes(1));
    expect(mockedUpdate.mock.calls[0][1].cast_id).toBe('cast-1');
  });

  it('一覧に無いキャストを編集しても別のキャストが表示されないこと', async () => {
    renderModal({ editing: { ...EDITING, cast_id: 'cast-ghost' } });

    // ステータスの反映を待つことで初期化が済んだ状態を確かめてから空表示を見る
    await waitFor(() => expect(selectedLabel(STATUS_SELECT)).toBe('確定'));
    expect(selectedLabel(CAST_SELECT)).toBe('');
  });

  it('キャストが未登録のときは未登録の案内が表示され、保存しても送信されないこと', async () => {
    const { onSaved } = renderModal({ casts: [] });

    await waitFor(() => expect(selectedLabel(CAST_SELECT)).toBe('キャストが未登録です'));
    await act(async () => submit());

    expect(mockedCreate).not.toHaveBeenCalled();
    expect(onSaved).not.toHaveBeenCalled();
  });

  it('キャストが未登録のときに案内項目を選び直しても送信されないこと', async () => {
    const { onSaved } = renderModal({ casts: [] });

    await waitFor(() => expect(selectedLabel(CAST_SELECT)).toBe('キャストが未登録です'));
    await pickOption(CAST_SELECT, 'キャストが未登録です');
    await act(async () => submit());

    expect(mockedCreate).not.toHaveBeenCalled();
    expect(onSaved).not.toHaveBeenCalled();
  });

  // キャスト取得が失敗しても既存シフトは描けるため、未登録の案内項目と編集値が同時に存在しうる。
  // このときだけ案内項目は「選択されていない項目」になり、選ぶと値が空へ戻って送信が止まる。
  it('キャストが未登録のまま編集を開き案内項目を選ぶと送信されないこと', async () => {
    const { onSaved } = renderModal({ casts: [], editing: EDITING });

    await pickOption(CAST_SELECT, 'キャストが未登録です');
    await act(async () => submit());

    expect(mockedUpdate).not.toHaveBeenCalled();
    expect(mockedCreate).not.toHaveBeenCalled();
    expect(onSaved).not.toHaveBeenCalled();
  });

  it('時刻を消して保存すると欄ごとの文言を出し、作成を呼ばないこと', async () => {
    renderModal();

    fireEvent.change(screen.getByLabelText('開始'), { target: { value: '' } });
    fireEvent.change(screen.getByLabelText('終了'), { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    expect(await screen.findByText('開始時刻を入力してください')).toBeInTheDocument();
    expect(screen.getByText('終了時刻を入力してください')).toBeInTheDocument();
    expect(mockedCreate).not.toHaveBeenCalled();
    // 検証を理由にボタンを塞がない
    expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled();
  });

  // Select は button が焦点要素で、field.ref が trigger へ届かないと handleSubmit の
  // 焦点移動だけが静かに落ちる（文言は出るので他の症状が無い）。
  it('キャストが未登録なら理由を名乗り、その trigger へ焦点が移ること', async () => {
    renderModal({ casts: [] });

    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    expect(await screen.findByText('キャストを選択してください')).toBeInTheDocument();
    expect(mockedCreate).not.toHaveBeenCalled();
    expect(selectAt(CAST_SELECT)).toHaveFocus();
  });

  it('編集の面に削除の口が無いこと', async () => {
    // 削除は日別一覧の行が受ける。ここに口があると、確認がモーダルの上へ重なって出る
    renderModal({ editing: EDITING });

    await waitFor(() => expect(selectedLabel(CAST_SELECT)).toBe('キャストB'));
    expect(screen.queryByRole('button', { name: '削除' })).not.toBeInTheDocument();
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument();
    expect(mockedDelete).not.toHaveBeenCalled();
  });
});

describe('未取消の実績が付いたシフトの編集面', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedUpdate.mockResolvedValue({});
    mockedDelete.mockResolvedValue(undefined);
  });

  it('勤務日とキャストが塞がれ、理由と逃げ道が示されること', async () => {
    // 後端は付け替えを 400 で拒む（ADR 0014）。押せる口を残すと、必ず失敗する操作を
    // 出したまま「保存できません」とだけ言うことになる
    renderModal({ editing: EDITING, hasAttendance: true });

    await waitFor(() => expect(selectedLabel(CAST_SELECT)).toBe('キャストB'));
    expect(selectAt(CAST_SELECT)).toBeDisabled();
    expect(screen.getByLabelText('日付')).toBeDisabled();
    expect(
      screen.getByText(/勤務日とキャストの変更 — 当日実績が記録されているため行えません/)
    ).toBeInTheDocument();
  });

  it('時刻とステータスは塞がず、実績があっても更新できること', async () => {
    // 塞ぐのは実績が物化した帰属（営業日・キャスト）だけで、時間帯の訂正は通す
    renderModal({ editing: EDITING, hasAttendance: true });

    await waitFor(() => expect(selectedLabel(STATUS_SELECT)).toBe('確定'));
    expect(screen.getByLabelText('開始')).toBeEnabled();
    fireEvent.change(screen.getByLabelText('終了'), { target: { value: '02:00' } });
    submit();

    await waitFor(() => expect(mockedUpdate).toHaveBeenCalledTimes(1));
    expect(mockedUpdate.mock.calls[0][1]).toEqual({
      cast_id: 'cast-2',
      work_date: '2026-08-02',
      start_time: '19:30:00',
      end_time: '02:00:00',
      status: 'CONFIRMED',
    });
  });

  it('新規作成の面は実績の有無に関わらず塞がれないこと', async () => {
    // 実績が付き得るのは既存の行だけ。追加フォームまで塞ぐと何も作れなくなる
    renderModal({ editing: null, hasAttendance: true });

    await waitFor(() => expect(selectedLabel(CAST_SELECT)).toBe('キャストA'));
    expect(selectAt(CAST_SELECT)).toBeEnabled();
    expect(screen.getByLabelText('日付')).toBeEnabled();
  });
});

describe('同じ枠の重複（409）', () => {
  const DUPLICATE = '同じキャストの同じ日時のシフトが既に登録されています';
  const duplicate = () => ({
    response: { status: 409, data: { error: DUPLICATE, details: { start_time: DUPLICATE } } },
  });

  beforeEach(() => {
    jest.clearAllMocks();
  });

  /** 枠を決める、開始以外の欄の書き換え。 */
  const SLOT_PEER_CHANGES: [string, () => unknown][] = [
    ['キャスト', () => pickOption(CAST_SELECT, 'キャストB')],
    [
      '日付',
      () => fireEvent.change(screen.getByLabelText('日付'), { target: { value: '2026-08-03' } }),
    ],
    ['終了', () => fireEvent.change(screen.getByLabelText('終了'), { target: { value: '22:00' } })],
  ];

  /** 開始の欄に誤りが紐づき、案内は出さず、閉じずに入力を残すこと。 */
  async function expectErrorOnTheStartInput(onClose: jest.Mock, value: string) {
    const start = screen.getByLabelText('開始');
    await waitFor(() => expect(start).toHaveAttribute('aria-invalid', 'true'));
    expect(start).toHaveAccessibleDescription(DUPLICATE);
    expect(start).toHaveValue(value);
    // 送信中は名前が「保存中...」なので、名前で待って busy が戻った後を見る
    expect(await screen.findByRole('button', { name: '保存する' })).toBeEnabled();
    expect(notify.error).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
  }

  it('追加の重複は開始の欄に出し、案内を出さずに入力を残すこと', async () => {
    mockedCreate.mockRejectedValueOnce(duplicate());
    const { onClose, onSaved } = renderModal();
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('18:00'));

    submit();

    await expectErrorOnTheStartInput(onClose, '18:00');
    expect(onSaved).not.toHaveBeenCalled();
  });

  it('編集の重複も開始の欄に出すこと', async () => {
    mockedUpdate.mockRejectedValueOnce(duplicate());
    const { onClose } = renderModal({ editing: EDITING });
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('19:30'));

    submit();

    await expectErrorOnTheStartInput(onClose, '19:30');
  });

  // 枠はキャスト・日付・開始・終了の組で決まる。開始に触れずに重複を解いても、誤りは消える
  it.each(SLOT_PEER_CHANGES)(
    '重複の後に%sを変えると、保存を待たずに開始の欄の誤りが消えること',
    async (_, change) => {
      mockedCreate.mockRejectedValueOnce(duplicate());
      const { onClose } = renderModal();
      await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('18:00'));
      submit();
      await expectErrorOnTheStartInput(onClose, '18:00');

      await change();

      await waitFor(() => expect(screen.getByLabelText('開始')).not.toBeInvalid());
      expect(screen.queryByText(DUPLICATE)).not.toBeInTheDocument();
    }
  );

  it('編集でも、重複の後に終了を変えると開始の欄の誤りが消えること', async () => {
    mockedUpdate.mockRejectedValueOnce(duplicate());
    const { onClose } = renderModal({ editing: EDITING });
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('19:30'));
    submit();
    await expectErrorOnTheStartInput(onClose, '19:30');

    fireEvent.change(screen.getByLabelText('終了'), { target: { value: '02:00' } });

    await waitFor(() => expect(screen.getByLabelText('開始')).not.toBeInvalid());
  });

  it('重複の後に枠を決めない欄（ステータス）を変えても、開始の欄の誤りは残ること', async () => {
    mockedCreate.mockRejectedValueOnce(duplicate());
    const { onClose } = renderModal();
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('18:00'));
    submit();
    await expectErrorOnTheStartInput(onClose, '18:00');

    await pickOption(STATUS_SELECT, '確定');

    await waitFor(() => expect(selectedLabel(STATUS_SELECT)).toBe('確定'));
    expect(screen.getByLabelText('開始')).toHaveAccessibleDescription(DUPLICATE);
  });

  // 応答の重複は送った組の誤りで、今の組の誤りではない。欄には出さず、理由は案内で伝える
  it.each(SLOT_PEER_CHANGES)(
    '応答を待つ間に%sを変えたら、重複を開始の欄に出さず案内すること',
    async (_, change) => {
      let fail: (reason: unknown) => void = () => {};
      mockedCreate.mockReturnValueOnce(new Promise((_, reject) => (fail = reject)));
      const { onClose } = renderModal();
      await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('18:00'));
      submit();
      await screen.findByRole('button', { name: '保存中...' });

      await change();
      await act(async () => fail(duplicate()));

      expect(await screen.findByRole('button', { name: '保存する' })).toBeEnabled();
      expect(notify.error).toHaveBeenCalledWith(DUPLICATE);
      expect(screen.getByLabelText('開始')).not.toBeInvalid();
      expect(screen.queryByText(DUPLICATE)).not.toBeInTheDocument();
      expect(onClose).not.toHaveBeenCalled();
    }
  );

  // 閉じると欄が外れ、応答の誤りがどこにも見えなくなる。送信中は閉じさせず、応答の誤りを欄に出す
  it.each([
    ['キャンセル', () => fireEvent.click(screen.getByRole('button', { name: 'キャンセル' }))],
    ['×', () => fireEvent.click(screen.getByRole('button', { name: 'Close' }))],
    ['Escape', () => fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' })],
  ])('送信中は%sで閉じず、応答の重複を開始の欄に出すこと', async (_, close) => {
    let fail: (reason: unknown) => void = () => {};
    mockedCreate.mockReturnValueOnce(new Promise((_, reject) => (fail = reject)));
    const { onClose } = renderModal();
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('18:00'));
    submit();
    await screen.findByRole('button', { name: '保存中...' });
    expect(screen.getByRole('button', { name: 'キャンセル' })).toBeDisabled();

    close();
    await act(async () => fail(duplicate()));

    await expectErrorOnTheStartInput(onClose, '18:00');
  });
});

describe('シフトの版の競合（412）', () => {
  const STALE = 'シフトが他の操作で更新されています。最新の状態を取得してやり直してください';
  const stale = () => ({ response: { status: 412, data: { error: STALE } } });

  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('編集の 412 は入力を残して止め、自分では取り直さず、読み込みで他人の値と新しい版に置き換えて送れること', async () => {
    const opened = { ...EDITING, version: 3 };
    // 他人が終了を直した行。読み込みを押すまでは届かない
    const theirs = { ...EDITING, end_time: '02:00:00', version: 4 };
    reloadShifts.mockResolvedValue([theirs]);
    mockedUpdate.mockRejectedValueOnce(stale()).mockResolvedValueOnce({ ...theirs, version: 5 });
    const { onClose, onSaved } = renderModal({ editing: opened });
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('19:30'));
    fireEvent.change(screen.getByLabelText('開始'), { target: { value: '20:00' } });

    submit();

    const load = await screen.findByRole('button', { name: LOAD_LATEST_LABEL });
    expect(mockedUpdate.mock.calls[0][2]).toBe(3);
    expect(notify.warning).toHaveBeenCalledWith(STALE);
    expect(reloadShifts).not.toHaveBeenCalled();
    expect(screen.getByLabelText('開始')).toHaveValue('20:00');
    expect(screen.getByRole('button', { name: '保存する' })).toBeDisabled();
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(load);

    await waitFor(() => expect(screen.getByLabelText('終了')).toHaveValue('02:00'));
    expect(screen.getByLabelText('開始')).toHaveValue('19:30');
    expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('開始'), { target: { value: '20:00' } });
    await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
    submit();

    await waitFor(() => expect(mockedUpdate).toHaveBeenCalledTimes(2));
    expect(mockedUpdate.mock.calls[1][1]).toEqual(
      expect.objectContaining({ start_time: '20:00:00', end_time: '02:00:00' })
    );
    expect(mockedUpdate.mock.calls[1][2]).toBe(4);
    await waitFor(() => expect(onSaved).toHaveBeenCalledTimes(1));
  });

  it('読み込んだ一覧に行が無ければ、理由を示して保存を止めること', async () => {
    reloadShifts.mockResolvedValue([]);
    mockedUpdate.mockRejectedValueOnce(stale());
    renderModal({ editing: EDITING });
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('19:30'));
    submit();

    fireEvent.click(await screen.findByRole('button', { name: LOAD_LATEST_LABEL }));

    expect(await screen.findByText(/このシフトは一覧に見つかりません/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '保存する' })).toBeDisabled();
  });

  it('読み込みに失敗したら、案内と保存の停止を残したまま読み込み直せること', async () => {
    reloadShifts.mockResolvedValueOnce(null).mockResolvedValue([{ ...EDITING, version: 4 }]);
    mockedUpdate.mockRejectedValueOnce(stale()).mockResolvedValue({});
    renderModal({ editing: EDITING });
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('19:30'));
    submit();

    fireEvent.click(await screen.findByRole('button', { name: LOAD_LATEST_LABEL }));

    await waitFor(() => expect(notify.error).toHaveBeenCalled());
    const load = await screen.findByRole('button', { name: LOAD_LATEST_LABEL });
    await waitFor(() => expect(load).toBeEnabled());
    expect(screen.getByRole('button', { name: '保存する' })).toBeDisabled();

    fireEvent.click(load);
    await waitFor(() =>
      expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument()
    );
    submit();
    await waitFor(() => expect(mockedUpdate).toHaveBeenCalledTimes(2));
    expect(mockedUpdate.mock.calls[1][2]).toBe(4);
  });

  it('編集中の行が 404 なら、理由を示して保存を止めること', async () => {
    reloadShifts.mockResolvedValueOnce([]);
    mockedUpdate.mockRejectedValueOnce({ response: { status: 404, data: {} } });
    renderModal({ editing: EDITING });
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('19:30'));
    submit();

    expect(await screen.findByText(/このシフトは一覧に見つかりません/)).toBeInTheDocument();
    // 取り直しの後に出す理由は、busy が戻るより先に描かれうる。ボタンは送信中の表示が戻るのを待つ
    expect(await screen.findByRole('button', { name: '保存する' })).toBeDisabled();
  });

  it('付け替え先のキャストが 404 でも、取り直した一覧に行があれば消えたと言わず、入力を残して保存できること', async () => {
    const MISSING_CAST = 'キャストが見つかりません';
    reloadShifts.mockResolvedValueOnce([EDITING]);
    mockedUpdate.mockRejectedValueOnce({
      response: { status: 404, data: { error: MISSING_CAST } },
    });
    renderModal({ editing: EDITING });
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('19:30'));
    await pickOption(CAST_SELECT, 'キャストA');

    submit();

    await waitFor(() => expect(notify.error).toHaveBeenCalledWith(MISSING_CAST));
    await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
    expect(screen.queryByText(/このシフトは一覧に見つかりません/)).not.toBeInTheDocument();
    expect(selectedLabel(CAST_SELECT)).toBe('キャストA');
  });

  it('404 の後の取り直しに失敗したら、消えたとは言わないこと', async () => {
    reloadShifts.mockResolvedValueOnce(null);
    mockedUpdate.mockRejectedValueOnce({ response: { status: 404, data: {} } });
    renderModal({ editing: EDITING });
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('19:30'));

    submit();

    await waitFor(() => expect(notify.error).toHaveBeenCalled());
    await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
    expect(screen.queryByText(/このシフトは一覧に見つかりません/)).not.toBeInTheDocument();
  });

  it('編集の重複は応答を待つ間に終了を変えたら開始の欄に出さないこと', async () => {
    const DUPLICATE = '同じキャストの同じ日時のシフトが既に登録されています';
    let fail: (reason: unknown) => void = () => {};
    mockedUpdate.mockReturnValueOnce(new Promise((_, reject) => (fail = reject)));
    renderModal({ editing: EDITING });
    await waitFor(() => expect(screen.getByLabelText('開始')).toHaveValue('19:30'));
    submit();
    await screen.findByRole('button', { name: '保存中...' });

    fireEvent.change(screen.getByLabelText('終了'), { target: { value: '23:00' } });
    await act(async () =>
      fail({
        response: { status: 409, data: { error: DUPLICATE, details: { start_time: DUPLICATE } } },
      })
    );

    await screen.findByRole('button', { name: '保存する' });
    expect(screen.getByLabelText('開始')).not.toBeInvalid();
    // 業務の 409 は読み込んでも直らない。版の競合の案内は出さず、入力を残したまま送り直せる
    expect(screen.queryByRole('button', { name: LOAD_LATEST_LABEL })).not.toBeInTheDocument();
    expect(screen.getByLabelText('終了')).toHaveValue('23:00');
    await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
    mockedUpdate.mockResolvedValueOnce({});
    submit();
    await waitFor(() => expect(mockedUpdate).toHaveBeenCalledTimes(2));
    expect(mockedUpdate.mock.calls[1][2]).toBe(EDITING.version);
  });
});
