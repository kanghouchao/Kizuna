import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import ShiftsPage from '../ShiftsPage';
import { castApi } from '@/entities/cast';
import { attendanceApi, shiftApi } from '@/entities/shift';
import { notify } from '@/shared/notify';
import { addDaysStr, toDateStr } from '../../lib/datetime';
import { ClientDataError } from '@/shared/lib';
import { LOAD_LATEST_LABEL } from '@/shared/ui';

jest.mock('@/entities/cast', () => ({
  castApi: { list: jest.fn() },
}));

jest.mock('@/entities/shift', () => ({
  shiftApi: {
    list: jest.fn(),
    create: jest.fn(),
    update: jest.fn(),
    delete: jest.fn(),
    changePublication: jest.fn(),
    listShiftRequests: jest.fn(),
    approveShiftRequest: jest.fn(),
    declineShiftRequest: jest.fn(),
  },
  attendanceApi: {
    list: jest.fn(),
    record: jest.fn(),
    correct: jest.fn(),
    cancel: jest.fn(),
    listAbsences: jest.fn(),
  },
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedCastList = castApi.list as jest.Mock;
const mockedShiftList = shiftApi.list as jest.Mock;
const mockedShiftCreate = shiftApi.create as jest.Mock;
const mockedShiftDelete = shiftApi.delete as jest.Mock;
const mockedShiftUpdate = shiftApi.update as jest.Mock;
const mockedRequestList = shiftApi.listShiftRequests as jest.Mock;
const mockedApprove = shiftApi.approveShiftRequest as jest.Mock;
const mockedChangePublication = shiftApi.changePublication as jest.Mock;
const mockedAttendanceList = attendanceApi.list as jest.Mock;
const mockedAbsenceList = attendanceApi.listAbsences as jest.Mock;
const mockedRecord = attendanceApi.record as jest.Mock;
const mockedCorrect = attendanceApi.correct as jest.Mock;
const mockedCancel = attendanceApi.cancel as jest.Mock;

const STALE_SHIFT = {
  response: {
    status: 412,
    data: { error: 'シフトが他の操作で更新されています。最新の状態を取得してやり直してください' },
  },
};

/** 月グリッドの先頭 6 セル・末尾 14 セルにしか他月は現れないため、15 日は常に当月で一意。 */
const DAY_IN_MONTH = 15;

/** キャスト一覧の 1 ページ分。頁側は rows と総ページ数だけを読む。 */
const castPage = (rows: { id: string; name: string }[] = []) => ({
  rows,
  page: 0,
  pageCount: 1,
  total: rows.length,
});

describe('ShiftsPage のタブ遷移', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedAttendanceList.mockResolvedValue([]);
    mockedAbsenceList.mockResolvedValue([]);
    mockedCastList.mockResolvedValue(castPage());
    mockedShiftList.mockResolvedValue([]);
  });

  it('カレンダーの日付をクリックするとタイムラインタブへ切り替わり、その日を表示すること', async () => {
    render(<ShiftsPage />);

    const day = await screen.findByRole('button', { name: String(DAY_IN_MONTH) });
    fireEvent.click(day);

    const now = new Date();
    const expected = toDateStr(new Date(now.getFullYear(), now.getMonth(), DAY_IN_MONTH));

    await waitFor(() =>
      expect(screen.getByRole('tab', { name: 'タイムライン' })).toHaveAttribute(
        'aria-selected',
        'true'
      )
    );
    expect(screen.getByRole('tab', { name: 'カレンダー' })).toHaveAttribute(
      'aria-selected',
      'false'
    );
    expect(await screen.findByText(`${expected} の出勤`)).toBeInTheDocument();
  });

  it('月を切り替えると新しい区間で取り直すこと', async () => {
    render(<ShiftsPage />);
    await waitFor(() => expect(mockedShiftList).toHaveBeenCalledTimes(1));
    const firstFrom = mockedShiftList.mock.calls[0][0].from;

    fireEvent.click(screen.getByRole('button', { name: '前の月' }));

    await waitFor(() => expect(mockedShiftList).toHaveBeenCalledTimes(2));
    expect(mockedShiftList.mock.calls[1][0].from < firstFrom).toBe(true);
  });

  it('保存後はシフトを取り直すこと', async () => {
    // 保存の反映は再取得でしか起きない。配線が切れても保存自体は成功するので症状が出ない
    mockedCastList.mockResolvedValue(castPage([{ id: 'c1', name: 'さくら' }]));
    mockedShiftCreate.mockResolvedValue({});
    render(<ShiftsPage />);

    fireEvent.click(await screen.findByRole('button', { name: String(DAY_IN_MONTH) }));
    fireEvent.click(await screen.findByRole('button', { name: 'シフト追加' }));

    const dialog = await screen.findByRole('dialog');
    const callsBeforeSave = mockedShiftList.mock.calls.length;
    fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedShiftCreate).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(mockedShiftList.mock.calls.length).toBeGreaterThan(callsBeforeSave));
  });
});

describe('タイムラインの日付ナビゲーション', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedAttendanceList.mockResolvedValue([]);
    mockedAbsenceList.mockResolvedValue([]);
    mockedCastList.mockResolvedValue(castPage());
    mockedShiftList.mockResolvedValue([]);
  });

  const openTimeline = async () => {
    render(<ShiftsPage />);
    fireEvent.click(screen.getByRole('tab', { name: 'タイムライン' }));
    const today = toDateStr(new Date());
    expect(await screen.findByText(`${today} の出勤`)).toBeInTheDocument();
    return today;
  };

  it('翌日ボタンで表示日が進み、その日の区間で取り直すこと', async () => {
    const today = await openTimeline();
    const callsBefore = mockedShiftList.mock.calls.length;

    fireEvent.click(screen.getByRole('button', { name: '翌日' }));

    const tomorrow = addDaysStr(today, 1);
    expect(await screen.findByText(`${tomorrow} の出勤`)).toBeInTheDocument();
    await waitFor(() => expect(mockedShiftList.mock.calls.length).toBeGreaterThan(callsBefore));
    expect(mockedShiftList.mock.calls.at(-1)?.[0]).toEqual({ from: tomorrow, to: tomorrow });
  });

  it('クイックボタンは選択中の日ではなく実際の今日を基準にジャンプすること', async () => {
    const today = await openTimeline();

    // 先に前日へ動かしてから明後日を押す — 選択中の日基準なら today+1 に化ける
    fireEvent.click(screen.getByRole('button', { name: '前日' }));
    expect(await screen.findByText(`${addDaysStr(today, -1)} の出勤`)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '明後日' }));
    expect(await screen.findByText(`${addDaysStr(today, 2)} の出勤`)).toBeInTheDocument();
  });

  it('取得に失敗しても日付ナビは残り、別の日へ動けば取り直して復旧すること', async () => {
    const today = await openTimeline();
    mockedShiftList.mockRejectedValueOnce(new Error('boom'));

    fireEvent.click(screen.getByRole('button', { name: '翌日' }));

    // 本体だけが失敗を名乗り、ヘッダのナビは操作可能なまま
    const region = await screen.findByRole('alert');
    expect(within(region).getByText('シフトの取得に失敗しました')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '翌日' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '翌日' }));

    expect(await screen.findByText(`${addDaysStr(today, 2)} の出勤`)).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('alert')).not.toBeInTheDocument());
  });

  it('日付入力で任意の日へ切り替わり、その日の区間で取り直すこと', async () => {
    await openTimeline();

    fireEvent.change(screen.getByLabelText('表示する日付'), { target: { value: '2031-01-05' } });

    expect(await screen.findByText('2031-01-05 の出勤')).toBeInTheDocument();
    await waitFor(() =>
      expect(mockedShiftList.mock.calls.at(-1)?.[0]).toEqual({
        from: '2031-01-05',
        to: '2031-01-05',
      })
    );
  });
});

describe('ShiftsPage の取得失敗', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedAttendanceList.mockResolvedValue([]);
    mockedAbsenceList.mockResolvedValue([]);
    mockedCastList.mockResolvedValue(castPage());
    mockedShiftList.mockResolvedValue([]);
  });

  it('シフトが取れなければカレンダーを出さず、その場所が失敗を名乗って再試行できること', async () => {
    mockedShiftList.mockRejectedValueOnce(new Error('boom'));

    render(<ShiftsPage />);

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('シフトの取得に失敗しました')).toBeInTheDocument();
    // 空のカレンダーは「この月は誰も出勤しない」と読める
    expect(screen.queryByRole('button', { name: String(DAY_IN_MONTH) })).not.toBeInTheDocument();

    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));

    expect(await screen.findByRole('button', { name: String(DAY_IN_MONTH) })).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('キャスト名簿が取れなければ頁の高さで失敗を名乗り、再試行できること', async () => {
    mockedCastList.mockRejectedValueOnce(new Error('boom'));

    render(<ShiftsPage />);

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('キャストの取得に失敗しました')).toBeInTheDocument();

    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));

    await waitFor(() => expect(screen.queryByRole('alert')).not.toBeInTheDocument());
  });

  it('キャスト名簿は総ページ数に達するまで続きのページを取ること', async () => {
    const full = Array.from({ length: 50 }, (_, i) => ({ id: `c${i}`, name: `キャスト${i}` }));
    mockedCastList
      .mockResolvedValueOnce({ ...castPage(full), pageCount: 2 })
      .mockResolvedValueOnce({
        ...castPage([{ id: 'c100', name: 'さいご' }]),
        page: 1,
        pageCount: 2,
      });

    render(<ShiftsPage />);

    await waitFor(() => expect(mockedCastList).toHaveBeenCalledTimes(2));
    expect(mockedCastList.mock.calls.map(([params]) => params.page)).toEqual([0, 1]);
  });
});

describe('シフトの公開可否', () => {
  const TODAY = toDateStr(new Date());
  const SAKURA = { id: 'c1', name: 'さくら' };
  const AOI = { id: 'c2', name: 'あおい' };

  /** 公開中の確定シフト（さくら 18:00–23:00）。 */
  const shown = {
    id: 's1',
    cast_id: 'c1',
    work_date: TODAY,
    start_time: '18:00:00',
    end_time: '23:00:00',
    status: 'CONFIRMED',
    published: true,
    version: 0,
  };
  /** 非公開の確定シフト（あおい 19:00–22:00）。 */
  const hidden = {
    ...shown,
    id: 's2',
    cast_id: 'c2',
    start_time: '19:00:00',
    end_time: '22:00:00',
    published: false,
  };
  /** 仮シフト（あおい 20:00–21:00）。公開の操作面を持たない。 */
  const tentative = {
    ...shown,
    id: 's3',
    cast_id: 'c2',
    start_time: '20:00:00',
    end_time: '21:00:00',
    status: 'TENTATIVE',
    published: false,
  };

  beforeEach(() => {
    jest.clearAllMocks();
    mockedAttendanceList.mockResolvedValue([]);
    mockedAbsenceList.mockResolvedValue([]);
    mockedCastList.mockResolvedValue(castPage([SAKURA, AOI]));
  });

  const openTimeline = async () => {
    render(<ShiftsPage />);
    fireEvent.click(screen.getByRole('tab', { name: 'タイムライン' }));
    expect(await screen.findByText(`${TODAY} の出勤`)).toBeInTheDocument();
  };

  it('バーの目玉で個別に切り替わり、応答がその場に反映されること', async () => {
    mockedShiftList.mockResolvedValue([shown]);
    mockedChangePublication.mockResolvedValue({ ...shown, published: false });
    await openTimeline();

    fireEvent.click(
      await screen.findByRole('button', { name: 'さくら 18:00–23:00 を非公開にする' })
    );

    await waitFor(() => expect(mockedChangePublication).toHaveBeenCalledWith('s1', false, 0));
    // 取り直しではなく応答の差し替えで反映する — 目玉が裏返り、押し直せば戻せる
    expect(
      await screen.findByRole('button', { name: 'さくら 18:00–23:00 を公開する' })
    ).toBeInTheDocument();
  });

  it('日単位一括は必要な行だけを逐行で切り替えること', async () => {
    mockedShiftList.mockResolvedValue([shown, hidden]);
    mockedChangePublication.mockImplementation(async (id: string) => ({
      ...(id === 's1' ? shown : hidden),
      published: true,
    }));
    await openTimeline();

    fireEvent.click(await screen.findByRole('button', { name: '全て公開' }));

    // 既に公開中の s1 まで送ると、一括 API の無い逐行呼びが無用に倍化する
    await waitFor(() => expect(mockedChangePublication).toHaveBeenCalledTimes(1));
    expect(mockedChangePublication).toHaveBeenCalledWith('s2', true, 0);
  });

  it('非公開のシフトが破線中抜きバーとパネルの件数で区別されること', async () => {
    mockedShiftList.mockResolvedValue([shown, hidden]);
    await openTimeline();

    const bar = (await screen.findByRole('button', { name: 'あおい 19:00–22:00 を編集' }))
      .parentElement;
    expect(bar).toHaveClass('border-dashed');
    const shownBar = screen.getByRole('button', {
      name: 'さくら 18:00–23:00 を編集',
    }).parentElement;
    expect(shownBar).not.toHaveClass('border-dashed');

    expect(screen.getByText('非公開 1件')).toBeInTheDocument();
    expect(screen.getByText('公開 1件')).toBeInTheDocument();
  });

  it('カレンダーの日セルに非公開の件数が出ること', async () => {
    mockedShiftList.mockResolvedValue([shown, hidden]);
    render(<ShiftsPage />);

    expect(await screen.findByText('非公開1')).toBeInTheDocument();
  });

  it('仮シフトと published 無しの行を非公開の数に入れないこと', async () => {
    // 仮シフトはフラグ値に関わらず店外へ出ないので「隠されている確定シフト」ではない。
    // published が載らない応答を非公開へ倒すと、日セルが全件「隠れている」に化ける
    const noFlag = { ...shown, id: 's6', cast_id: 'c2', published: undefined };
    mockedShiftList.mockResolvedValue([noFlag, tentative]);
    render(<ShiftsPage />);

    expect(await screen.findByText('未確定1')).toBeInTheDocument();
    expect(screen.queryByText(/^非公開\d+$/)).not.toBeInTheDocument();
  });

  it('仮シフトには公開の操作面が現れないこと', async () => {
    mockedShiftList.mockResolvedValue([shown, tentative]);
    await openTimeline();

    // 仮シフトはフラグ値に関わらず店外へ出ない。切替を出すと「公開した」と読める操作が
    // 効かないまま残る（後端は TENTATIVE への切替を拒まない — 守っているのはここだけ）
    expect(
      await screen.findByRole('button', { name: 'あおい 20:00–21:00 を編集' })
    ).toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: /あおい 20:00–21:00 を(非)?公開/ })
    ).not.toBeInTheDocument();
    expect(screen.queryByRole('switch', { name: /あおい 20:00–21:00/ })).not.toBeInTheDocument();
    expect(screen.getByText('確定すると公開できます')).toBeInTheDocument();
  });

  it('一括の途中で落ちた行があっても、通った行だけが切り替わること', async () => {
    mockedShiftList.mockResolvedValue([
      shown,
      { ...shown, id: 's4', cast_id: 'c2', start_time: '19:00:00', end_time: '22:00:00' },
    ]);
    mockedChangePublication.mockImplementation(async (id: string) =>
      id === 's1' ? { ...shown, published: false } : Promise.reject(new Error('boom'))
    );
    await openTimeline();

    fireEvent.click(await screen.findByRole('button', { name: '全て非公開' }));

    // 通った s1 は裏返り、落ちた s4 は公開のまま。落ちた行まで裏返すと、画面が「隠した」と
    // 言いながら公式サイトには出続ける
    expect(
      await screen.findByRole('button', { name: 'さくら 18:00–23:00 を公開する' })
    ).toBeInTheDocument();
    expect(
      screen.getByRole('button', { name: 'あおい 19:00–22:00 を非公開にする' })
    ).toBeInTheDocument();
    await waitFor(() =>
      expect(notify.error).toHaveBeenCalledWith('1件のシフトの公開状態を変更できませんでした')
    );
  });

  it('一括で版の競合と別の失敗が混ざると、競合の件数と別の失敗の件数を分けて知らせること', async () => {
    const third = { ...shown, id: 's7', start_time: '23:00:00', end_time: '23:30:00' };
    const fourth = { ...shown, id: 's8', cast_id: 'c2', start_time: '19:00:00' };
    mockedShiftList.mockResolvedValue([shown, fourth, third]);
    mockedChangePublication.mockImplementation(async (id: string) => {
      if (id === 's1') throw STALE_SHIFT;
      if (id === 's8') throw { response: { status: 400, data: { error: '入力が不正です' } } };
      return { ...third, published: false };
    });
    await openTimeline();

    fireEvent.click(await screen.findByRole('button', { name: '全て非公開' }));

    await waitFor(() =>
      expect(notify.warning).toHaveBeenCalledWith(
        '他の操作で更新されたシフトがあるため、1件の公開状態を変更できませんでした。最新の状態を表示します'
      )
    );
    expect(notify.error).toHaveBeenCalledWith('1件のシフトの公開状態を変更できませんでした');
  });

  it('別の日のシフトは一括の宛先にも一覧にも入らないこと', async () => {
    // 日を切り替えた最初のフレームは月の配列が残る。器が日で絞らないと、一括がその月全体へ及ぶ
    mockedShiftList.mockResolvedValue([shown, { ...shown, id: 's5', work_date: '2020-01-01' }]);
    mockedChangePublication.mockResolvedValue({ ...shown, published: false });
    await openTimeline();

    fireEvent.click(await screen.findByRole('button', { name: '全て非公開' }));

    await waitFor(() => expect(mockedChangePublication).toHaveBeenCalledTimes(1));
    expect(mockedChangePublication).toHaveBeenCalledWith('s1', false, 0);
  });

  it('切り替えた後の二度目の切替は、応答の行の新しい版を送ること', async () => {
    mockedShiftList.mockResolvedValue([shown]);
    mockedChangePublication
      .mockResolvedValueOnce({ ...shown, published: false, version: 1 })
      .mockResolvedValueOnce({ ...shown, published: true, version: 2 });
    await openTimeline();

    fireEvent.click(
      await screen.findByRole('button', { name: 'さくら 18:00–23:00 を非公開にする' })
    );
    const flipped = await screen.findByRole('button', { name: 'さくら 18:00–23:00 を公開する' });
    await waitFor(() => expect(flipped).toBeEnabled());
    fireEvent.click(flipped);

    await waitFor(() => expect(mockedChangePublication).toHaveBeenLastCalledWith('s1', true, 1));
  });

  it('版が古い（412）なら警告を出して一覧を取り直し、取り直した版で切り替えられること', async () => {
    mockedShiftList.mockResolvedValueOnce([shown]).mockResolvedValue([{ ...shown, version: 4 }]);
    mockedChangePublication
      .mockRejectedValueOnce(STALE_SHIFT)
      .mockResolvedValueOnce({ ...shown, published: false, version: 5 });
    await openTimeline();
    const callsBefore = mockedShiftList.mock.calls.length;

    fireEvent.click(
      await screen.findByRole('button', { name: 'さくら 18:00–23:00 を非公開にする' })
    );

    await waitFor(() => expect(notify.warning).toHaveBeenCalled());
    await waitFor(() => expect(mockedShiftList.mock.calls.length).toBeGreaterThan(callsBefore));
    expect(notify.error).not.toHaveBeenCalled();

    const eye = await screen.findByRole('button', { name: 'さくら 18:00–23:00 を非公開にする' });
    await waitFor(() => expect(eye).toBeEnabled());
    fireEvent.click(eye);
    await waitFor(() => expect(mockedChangePublication).toHaveBeenLastCalledWith('s1', false, 4));
  });

  it('パネルの Switch も同じ切替の口へ入ること', async () => {
    mockedShiftList.mockResolvedValue([shown]);
    mockedChangePublication.mockResolvedValue({ ...shown, published: false });
    await openTimeline();

    fireEvent.click(await screen.findByRole('switch', { name: 'さくら 18:00–23:00 を公開する' }));

    await waitFor(() => expect(mockedChangePublication).toHaveBeenCalledWith('s1', false, 0));
  });
});

describe('日別一覧からのシフト削除', () => {
  const TODAY = toDateStr(new Date());
  const SAKURA = { id: 'c1', name: 'さくら' };
  const AOI = { id: 'c2', name: 'あおい' };

  /** さくらの確定シフト 18:00–23:00。 */
  const confirmed = {
    id: 's1',
    cast_id: 'c1',
    work_date: TODAY,
    start_time: '18:00:00',
    end_time: '23:00:00',
    status: 'CONFIRMED',
    published: true,
    version: 0,
  };
  /** あおいの仮シフト 20:00–21:00。 */
  const tentative = {
    ...confirmed,
    id: 's2',
    cast_id: 'c2',
    start_time: '20:00:00',
    end_time: '21:00:00',
    status: 'TENTATIVE',
    published: false,
  };
  /** s1 に紐づくさくらの未取消の実績。 */
  const attendance = {
    id: 'a1',
    cast_id: 'c1',
    shift_id: 's1',
    business_date: TODAY,
    actual_start_at: `${TODAY}T18:05:00`,
    actual_end_at: `${TODAY}T23:10:00`,
  };

  beforeEach(() => {
    jest.clearAllMocks();
    mockedAttendanceList.mockResolvedValue([]);
    mockedAbsenceList.mockResolvedValue([]);
    mockedCastList.mockResolvedValue(castPage([SAKURA, AOI]));
    mockedShiftDelete.mockResolvedValue(undefined);
  });

  const openTimeline = async () => {
    render(<ShiftsPage />);
    fireEvent.click(screen.getByRole('tab', { name: 'タイムライン' }));
    expect(await screen.findByText(`${TODAY} の出勤`)).toBeInTheDocument();
  };

  it('行から編集モーダルを開かずに削除でき、確認は 1 枚で受けること', async () => {
    mockedShiftList.mockResolvedValue([confirmed]);
    await openTimeline();

    fireEvent.click(await screen.findByRole('button', { name: 'さくら 18:00–23:00 を削除' }));

    // 編集モーダルを経由しない。モーダルの上に確認が重なる姿にもしない
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    const dialog = await screen.findByRole('alertdialog');
    expect(dialog).toHaveTextContent('このシフトを削除しますか？');
    // どの行を消すのかは一覧から呼び出す以上、確認の側でも名乗る
    expect(dialog).toHaveTextContent('さくら 18:00–23:00');

    const callsBeforeDelete = mockedShiftList.mock.calls.length;
    fireEvent.click(within(dialog).getByRole('button', { name: '削除する' }));

    await waitFor(() => expect(mockedShiftDelete).toHaveBeenCalledWith('s1', 0));
    await waitFor(() =>
      expect(mockedShiftList.mock.calls.length).toBeGreaterThan(callsBeforeDelete)
    );
  });

  it('削除の送信から取り直しが終わるまで、ほかの行の削除口も押せないままにすること', async () => {
    mockedShiftList.mockResolvedValue([confirmed, tentative]);
    await openTimeline();
    let respond!: () => void;
    mockedShiftDelete.mockImplementationOnce(
      () => new Promise<void>(resolve => (respond = resolve))
    );
    let reloaded!: (rows: (typeof tentative)[]) => void;

    fireEvent.click(await screen.findByRole('button', { name: 'さくら 18:00–23:00 を削除' }));
    fireEvent.click(
      within(await screen.findByRole('alertdialog')).getByRole('button', { name: '削除する' })
    );
    await waitFor(() => expect(mockedShiftDelete).toHaveBeenCalledWith('s1', 0));
    const other = () => screen.getByRole('button', { name: 'あおい 20:00–21:00 を削除' });
    expect(other()).toBeDisabled();

    mockedShiftList.mockImplementationOnce(() => new Promise(resolve => (reloaded = resolve)));
    const callsBeforeReload = mockedShiftList.mock.calls.length;
    await act(async () => respond());
    await waitFor(() =>
      expect(mockedShiftList.mock.calls.length).toBeGreaterThan(callsBeforeReload)
    );
    // 取り直しの間は表が読み込み表示に替わり、削除の口そのものが無い
    expect(
      screen.queryByRole('button', { name: 'あおい 20:00–21:00 を削除' })
    ).not.toBeInTheDocument();

    await act(async () => reloaded([tentative]));
    await waitFor(() => expect(other()).toBeEnabled());
    expect(
      screen.queryByRole('button', { name: 'さくら 18:00–23:00 を削除' })
    ).not.toBeInTheDocument();
  });

  it('確認を取り消すと削除されないこと', async () => {
    mockedShiftList.mockResolvedValue([confirmed]);
    await openTimeline();

    fireEvent.click(await screen.findByRole('button', { name: 'さくら 18:00–23:00 を削除' }));
    fireEvent.click(
      within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'キャンセル' })
    );

    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
    expect(mockedShiftDelete).not.toHaveBeenCalled();
  });

  it('仮シフトの行にも削除の口があること', async () => {
    // 中性化（未確定へ戻す）で生まれた行と誤登録はどちらも仮シフト。ここが唯一の削除口なので、
    // 出さなければ未確定のシフトは画面から消せない
    mockedShiftList.mockResolvedValue([tentative]);
    await openTimeline();

    fireEvent.click(await screen.findByRole('button', { name: 'あおい 20:00–21:00 を削除' }));
    fireEvent.click(
      within(await screen.findByRole('alertdialog')).getByRole('button', { name: '削除する' })
    );

    await waitFor(() => expect(mockedShiftDelete).toHaveBeenCalledWith('s2', 0));
  });

  it('未取消の実績が付いた行には削除の口を出さず、理由と代わりの手順を示すこと', async () => {
    mockedShiftList.mockResolvedValue([confirmed]);
    mockedAttendanceList.mockResolvedValue([attendance]);
    await openTimeline();

    expect(await screen.findByText('実績があるため削除できません')).toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: 'さくら 18:00–23:00 を削除' })
    ).not.toBeInTheDocument();
    expect(
      screen.getByText(/実績を取り消しても削除できません。ステータスを未確定に戻して/)
    ).toBeInTheDocument();
  });

  it('未確定へ戻した実績付きのシフトにも削除の口を出さないこと', async () => {
    // 中性化の手順が産む姿がまさにこれ（仮シフト + 未取消の実績）。確定行にだけ門を置くと、
    // 手順どおり操作した行に必ず失敗する口が出る
    mockedShiftList.mockResolvedValue([{ ...tentative, id: 's1', cast_id: 'c1' }]);
    mockedAttendanceList.mockResolvedValue([attendance]);
    await openTimeline();

    expect(await screen.findByText('実績があるため削除できません')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /を削除$/ })).not.toBeInTheDocument();
  });

  it('実績がまだ読めていない間は削除の口も理由も出さないこと', async () => {
    // 未知は「実績なし」ではない。この窓で口を出すと実績付きの行が一瞬だけ消せる姿になり、
    // かといって理由を名乗れば、読めていないものを「実績がある」と偽ることになる
    mockedShiftList.mockResolvedValue([confirmed]);
    let release: (rows: unknown[]) => void = () => {};
    mockedAttendanceList.mockImplementation(() => new Promise(resolve => (release = resolve)));
    await openTimeline();

    expect(await screen.findByText('さくら 18:00–23:00')).toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: 'さくら 18:00–23:00 を削除' })
    ).not.toBeInTheDocument();
    expect(screen.queryByText('実績があるため削除できません')).not.toBeInTheDocument();

    // 未解決のまま残すと、後続のテストへ永久に解決しない promise が漏れる
    await act(async () => release([]));

    expect(
      await screen.findByRole('button', { name: 'さくら 18:00–23:00 を削除' })
    ).toBeInTheDocument();
  });

  it('版が古い（412）削除は警告を出して一覧を取り直すこと', async () => {
    mockedShiftList.mockResolvedValue([confirmed]);
    mockedShiftDelete.mockRejectedValueOnce(STALE_SHIFT);
    await openTimeline();
    const callsBefore = mockedShiftList.mock.calls.length;

    fireEvent.click(await screen.findByRole('button', { name: 'さくら 18:00–23:00 を削除' }));
    fireEvent.click(
      within(await screen.findByRole('alertdialog')).getByRole('button', { name: '削除する' })
    );

    await waitFor(() => expect(notify.warning).toHaveBeenCalled());
    await waitFor(() => expect(mockedShiftList.mock.calls.length).toBeGreaterThan(callsBefore));
    expect(notify.error).not.toHaveBeenCalled();
  });

  it('削除に失敗したら理由を名乗ること', async () => {
    mockedShiftList.mockResolvedValue([confirmed]);
    mockedShiftDelete.mockRejectedValue(new Error('boom'));
    await openTimeline();

    fireEvent.click(await screen.findByRole('button', { name: 'さくら 18:00–23:00 を削除' }));
    fireEvent.click(
      within(await screen.findByRole('alertdialog')).getByRole('button', { name: '削除する' })
    );

    await waitFor(() => expect(notify.error).toHaveBeenCalledWith('シフトの削除に失敗しました'));
  });
});

describe('当日実績の記録・訂正・取消', () => {
  const TODAY = toDateStr(new Date());
  const SAKURA = { id: 'c1', name: 'さくら' };
  const AOI = { id: 'c2', name: 'あおい' };

  /**
   * さくらの確定シフト 18:00–23:00。予定の暦日は後端が写した scheduled_* が正本で、勤務日
   * （営業日）とは別の日でありうる — ここではその区別が出るよう、わざと翌暦日に置いている。
   */
  const NEXT_CALENDAR_DAY = addDaysStr(TODAY, 1);
  const shift = {
    id: 's1',
    cast_id: 'c1',
    work_date: TODAY,
    start_time: '18:00:00',
    end_time: '23:00:00',
    scheduled_start_at: `${NEXT_CALENDAR_DAY}T18:00:00`,
    scheduled_end_at: `${NEXT_CALENDAR_DAY}T23:00:00`,
    status: 'CONFIRMED',
    published: true,
    version: 0,
  };
  /** 同じさくらの二枠目 20:00–23:00。実績は営業日に 1 行しか立たない。 */
  const secondSlot = { ...shift, id: 's2', start_time: '20:00:00' };
  /** 仮シフト（あおい）。確定していないシフトには実績を紐づけられない。 */
  const tentative = { ...shift, id: 's3', cast_id: 'c2', status: 'TENTATIVE' };

  /** s1 に紐づくさくらの実績。 */
  const attendance = {
    id: 'a1',
    cast_id: 'c1',
    shift_id: 's1',
    business_date: TODAY,
    actual_start_at: `${TODAY}T18:05:00`,
    actual_end_at: `${TODAY}T23:10:00`,
    waiting_place: '控室',
    version: 0,
  };

  beforeEach(() => {
    jest.clearAllMocks();
    mockedAttendanceList.mockResolvedValue([]);
    mockedAbsenceList.mockResolvedValue([]);
    mockedCastList.mockResolvedValue(castPage([SAKURA, AOI]));
    mockedShiftList.mockResolvedValue([]);
  });

  const openBoard = async () => {
    render(<ShiftsPage />);
    fireEvent.click(screen.getByRole('tab', { name: '当日実績' }));
    expect(await screen.findByText(`${TODAY} の実績`)).toBeInTheDocument();
  };

  /** Base UI の Item は pointerdown を経ていない click を無視する。 */
  const pickOption = async (optionName: string) => {
    fireEvent.click(screen.getByRole('combobox'));
    const option = await screen.findByRole('option', { name: optionName });
    fireEvent.pointerDown(option);
    fireEvent.click(option);
  };

  it('確定シフトから実績を起こすと、シフトとキャストを紐づけて記録されること', async () => {
    mockedShiftList.mockResolvedValue([shift]);
    mockedRecord.mockResolvedValue({});
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を記録する' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedRecord).toHaveBeenCalledTimes(1));
    expect(mockedRecord).toHaveBeenCalledWith({
      cast_id: 'c1',
      shift_id: 's1',
      // 勤務日＋開始時刻ではなく、後端が暦日へ写した予定開始を初期値に置く。営業日が
      // 日付変更時刻を跨ぐ帯では両者が 24 時間ずれる。空欄は「値なし」であって空文字ではない
      actual_start_at: `${NEXT_CALENDAR_DAY}T18:00`,
      actual_end_at: null,
      waiting_place: null,
    });
  });

  it('飛び込みはシフトを持たずに記録されること', async () => {
    mockedRecord.mockResolvedValue({});
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: '飛び込みを記録' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('飛び込み（予定なし）')).toBeInTheDocument();
    // 誰の実績かに既定値は置かない。選ばないまま保存しても送信は止まる
    fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
    expect(await screen.findByText('キャストを選択してください')).toBeInTheDocument();
    expect(mockedRecord).not.toHaveBeenCalled();

    await pickOption('さくら');
    fireEvent.change(within(dialog).getByLabelText('実際の開始'), {
      target: { value: `${TODAY}T21:00` },
    });
    fireEvent.change(within(dialog).getByLabelText('待機場所'), {
      target: { value: 'カウンター' },
    });
    fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedRecord).toHaveBeenCalledTimes(1));
    expect(mockedRecord).toHaveBeenCalledWith({
      cast_id: 'c1',
      shift_id: null,
      actual_start_at: `${TODAY}T21:00`,
      actual_end_at: null,
      waiting_place: 'カウンター',
    });
  });

  it('同じ営業日に実績を持つキャストの二枠目には記録の口を出さないこと', async () => {
    // 実績は（キャスト・営業日）に 1 行しか立たない。口を出せば必ず 409 になる
    mockedShiftList.mockResolvedValue([shift, secondSlot]);
    mockedAttendanceList.mockResolvedValue([attendance]);
    await openBoard();

    expect(await screen.findByText('同じ営業日の実績は 1 件にまとまります')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /記録する/ })).not.toBeInTheDocument();
  });

  it('飛び込みの記録でも実績を持つキャストは候補に出ないこと', async () => {
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockResolvedValue([attendance]);
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: '飛び込みを記録' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('combobox'));

    expect(await screen.findByRole('option', { name: 'あおい' })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: 'さくら' })).not.toBeInTheDocument();
  });

  it('仮シフトには記録の口を出さないこと', async () => {
    // 実績を指せるのは確定シフトだけ（ADR 0014）
    mockedShiftList.mockResolvedValue([tentative]);
    await openBoard();

    expect(await screen.findByText('確定すると実績を記録できます')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /記録する/ })).not.toBeInTheDocument();
  });

  it('訂正は帰属営業日を含む全項目を送り、空欄は値なしとして送ること', async () => {
    // 省略が「変更しない」なら、実終了と待機場所を空へ戻す訂正が表せない
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockResolvedValue([attendance]);
    mockedCorrect.mockResolvedValue({});
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を訂正' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() =>
      expect(within(dialog).getByLabelText('実際の開始')).toHaveValue(`${TODAY}T18:05`)
    );
    fireEvent.change(within(dialog).getByLabelText('実際の終了'), { target: { value: '' } });
    fireEvent.change(within(dialog).getByLabelText('待機場所'), { target: { value: '' } });
    fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedCorrect).toHaveBeenCalledTimes(1));
    expect(mockedCorrect).toHaveBeenCalledWith(
      'a1',
      {
        business_date: TODAY,
        actual_start_at: `${TODAY}T18:05:00`,
        actual_end_at: null,
        waiting_place: null,
      },
      0
    );
  });

  it('待機場所だけの訂正では開始・終了の秒と小数秒を保つこと', async () => {
    const precise = {
      ...attendance,
      actual_start_at: `${TODAY}T18:05:59.123456`,
      actual_end_at: `${TODAY}T22:05:59.123456`,
    };
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockResolvedValue([precise]);
    mockedCorrect.mockResolvedValue({});
    await openBoard();
    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を訂正' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('待機場所'), { target: { value: '別室' } });
    fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
    await waitFor(() =>
      expect(mockedCorrect).toHaveBeenCalledWith(
        'a1',
        expect.objectContaining({
          actual_start_at: precise.actual_start_at,
          actual_end_at: precise.actual_end_at,
          waiting_place: '別室',
        }),
        0
      )
    );
  });

  it('シフト紐づきの実績には帰属営業日の欄を出さないこと', async () => {
    // 営業日は勤務日の継承であって選択ではない。ずらせると予実が別の営業日へ割れる
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockResolvedValue([attendance]);
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を訂正' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).queryByLabelText('帰属営業日')).not.toBeInTheDocument();
  });

  it('飛び込みの訂正では帰属営業日を直せること', async () => {
    // 日付変更時刻の変更は不遡及。変更前の飛び込みを後から補記した誤帰属はここでしか直せない
    const walkIn = { ...attendance, id: 'a2', shift_id: undefined };
    mockedAttendanceList.mockResolvedValue([walkIn]);
    mockedCorrect.mockResolvedValue({});
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を訂正' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('帰属営業日'), {
      target: { value: '2026-01-31' },
    });
    fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedCorrect).toHaveBeenCalledTimes(1));
    expect(mockedCorrect.mock.calls[0][1].business_date).toBe('2026-01-31');
  });

  it('取消は理由が無ければ送らず、入力すれば理由を載せて送ること', async () => {
    // 取消は不可逆で、経緯を辿れる根拠は理由の一文しか残らない
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockResolvedValue([attendance]);
    mockedCancel.mockResolvedValue(undefined);
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を取消' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: '取り消す' }));

    expect(await screen.findByText('取消の理由を入力してください')).toBeInTheDocument();
    expect(mockedCancel).not.toHaveBeenCalled();

    fireEvent.change(within(dialog).getByLabelText('取消の理由'), {
      target: { value: '二重記録' },
    });
    fireEvent.click(within(dialog).getByRole('button', { name: '取り消す' }));

    await waitFor(() => expect(mockedCancel).toHaveBeenCalledWith('a1', '二重記録', 0));
  });

  const STALE_ATTENDANCE = {
    response: {
      status: 412,
      data: {
        error: '当日実績が他の操作で更新されています。最新の状態を取得してやり直してください',
      },
    },
  };

  it('取消の 412 は理由の入力を残して止め、自分では取り直さず、読み込んだ行の版で送ること', async () => {
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockResolvedValue([attendance]);
    mockedCancel.mockRejectedValueOnce(STALE_ATTENDANCE).mockResolvedValueOnce(undefined);
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を取消' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('取消の理由'), {
      target: { value: '二重記録' },
    });
    // 取り消す行を名乗る
    expect(within(dialog).getByText('さくら')).toBeInTheDocument();
    expect(within(dialog).getByText('18:05–23:10')).toBeInTheDocument();
    const callsBefore = mockedAttendanceList.mock.calls.length;
    mockedAttendanceList.mockResolvedValue([
      { ...attendance, actual_end_at: `${TODAY}T23:45:00`, version: 1 },
    ]);
    fireEvent.click(within(dialog).getByRole('button', { name: '取り消す' }));

    const load = await within(dialog).findByRole('button', { name: LOAD_LATEST_LABEL });
    expect(notify.warning).toHaveBeenCalled();
    expect(mockedAttendanceList.mock.calls.length).toBe(callsBefore);
    expect(within(dialog).getByLabelText('取消の理由')).toHaveValue('二重記録');
    expect(within(dialog).getByRole('button', { name: '取り消す' })).toBeDisabled();

    fireEvent.click(load);
    await waitFor(() =>
      expect(
        within(dialog).queryByRole('button', { name: LOAD_LATEST_LABEL })
      ).not.toBeInTheDocument()
    );
    // 読み込みは入力を破棄すると名乗っているので、理由も空に戻る
    await waitFor(() => expect(within(dialog).getByLabelText('取消の理由')).toHaveValue(''));
    // 送る版と同じ行の内容を名乗り直す
    expect(within(dialog).getByText('18:05–23:45')).toBeInTheDocument();
    fireEvent.change(within(dialog).getByLabelText('取消の理由'), {
      target: { value: '二重記録' },
    });
    const submit = within(dialog).getByRole('button', { name: '取り消す' });
    await waitFor(() => expect(submit).toBeEnabled());
    fireEvent.click(submit);
    await waitFor(() => expect(mockedCancel).toHaveBeenLastCalledWith('a1', '二重記録', 1));
  });

  it('閉じた後に届いた読み込みの結果を、次に開いた別の実績の取消へ持ち込まないこと', async () => {
    const walkIn = {
      id: 'a2',
      cast_id: 'c2',
      business_date: TODAY,
      actual_start_at: `${TODAY}T19:00:00`,
      version: 7,
    };
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockResolvedValue([attendance, walkIn]);
    mockedCancel.mockRejectedValueOnce(STALE_ATTENDANCE).mockResolvedValue(undefined);
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を取消' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('取消の理由'), {
      target: { value: '二重記録' },
    });
    fireEvent.click(within(dialog).getByRole('button', { name: '取り消す' }));
    const load = await within(dialog).findByRole('button', { name: LOAD_LATEST_LABEL });

    // 実績は先に届き、欠勤だけが閉じた後に届く
    const absences: Array<(rows: unknown[]) => void> = [];
    mockedAbsenceList.mockImplementation(() => new Promise(resolve => absences.push(resolve)));
    mockedAttendanceList.mockResolvedValue([{ ...attendance, version: 1 }, walkIn]);
    fireEvent.click(load);
    await waitFor(() => expect(absences).toHaveLength(1));
    fireEvent.click(within(dialog).getByRole('button', { name: 'キャンセル' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    // 閉じると競合を畳むための取り直しがもう一つ走る
    await waitFor(() => expect(absences).toHaveLength(2));
    mockedAbsenceList.mockResolvedValue([]);
    await act(async () => absences.forEach(resolve => resolve([])));

    fireEvent.click(await screen.findByRole('button', { name: 'あおいの実績を取消' }));
    const next = await screen.findByRole('dialog');
    fireEvent.change(within(next).getByLabelText('取消の理由'), { target: { value: '誤記録' } });
    const submit = within(next).getByRole('button', { name: '取り消す' });
    await waitFor(() => expect(submit).toBeEnabled());
    fireEvent.click(submit);
    await waitFor(() => expect(mockedCancel).toHaveBeenCalledTimes(2));
    expect(mockedCancel).toHaveBeenLastCalledWith('a2', '誤記録', 7);
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });

  it('訂正の 412 は入力を残して止め、読み込みで他人の実終了と新しい版に置き換えて送ること', async () => {
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockResolvedValue([attendance]);
    mockedCorrect.mockRejectedValueOnce(STALE_ATTENDANCE).mockResolvedValueOnce({});
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を訂正' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() =>
      expect(within(dialog).getByLabelText('実際の開始')).toHaveValue(`${TODAY}T18:05`)
    );
    fireEvent.change(within(dialog).getByLabelText('待機場所'), { target: { value: '別室' } });
    // 他人が実終了を直した行。読み込みを押すまでは届かない
    const callsBefore = mockedAttendanceList.mock.calls.length;
    mockedAttendanceList.mockResolvedValue([
      { ...attendance, actual_end_at: `${TODAY}T23:45:30`, version: 1 },
    ]);
    fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));

    const load = await within(dialog).findByRole('button', { name: LOAD_LATEST_LABEL });
    expect(mockedCorrect.mock.calls[0][2]).toBe(0);
    expect(mockedAttendanceList.mock.calls.length).toBe(callsBefore);
    expect(within(dialog).getByLabelText('待機場所')).toHaveValue('別室');
    expect(within(dialog).getByRole('button', { name: '保存する' })).toBeDisabled();

    fireEvent.click(load);
    await waitFor(() =>
      expect(within(dialog).getByLabelText('実際の終了')).toHaveValue(`${TODAY}T23:45`)
    );
    expect(within(dialog).getByLabelText('待機場所')).toHaveValue('控室');
    fireEvent.change(within(dialog).getByLabelText('待機場所'), { target: { value: '別室' } });
    const save = within(dialog).getByRole('button', { name: '保存する' });
    await waitFor(() => expect(save).toBeEnabled());
    fireEvent.click(save);

    await waitFor(() => expect(mockedCorrect).toHaveBeenCalledTimes(2));
    expect(mockedCorrect).toHaveBeenLastCalledWith(
      'a1',
      expect.objectContaining({
        actual_start_at: attendance.actual_start_at,
        actual_end_at: `${TODAY}T23:45:30`,
        waiting_place: '別室',
      }),
      1
    );
  });

  it('訂正の後の取消は、取り直した行の新しい版を送ること', async () => {
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList
      .mockResolvedValueOnce([attendance])
      .mockResolvedValue([{ ...attendance, waiting_place: '別室', version: 1 }]);
    mockedCorrect.mockResolvedValue({ ...attendance, waiting_place: '別室', version: 1 });
    mockedCancel.mockResolvedValue(undefined);
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を訂正' }));
    const edit = await screen.findByRole('dialog');
    fireEvent.change(within(edit).getByLabelText('待機場所'), { target: { value: '別室' } });
    fireEvent.click(within(edit).getByRole('button', { name: '保存する' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を取消' }));
    const cancel = await screen.findByRole('dialog');
    fireEvent.change(within(cancel).getByLabelText('取消の理由'), { target: { value: '誤記録' } });
    fireEvent.click(within(cancel).getByRole('button', { name: '取り消す' }));

    await waitFor(() => expect(mockedCancel).toHaveBeenCalledWith('a1', '誤記録', 1));
  });

  it('実績を書き換えたら欠勤の導出も取り直すこと', async () => {
    // 欠勤は実績の有無から導出される。取り直しの配線が切れても取消自体は成功するので症状が出ない
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockResolvedValue([attendance]);
    mockedCancel.mockResolvedValue(undefined);
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を取消' }));
    const dialog = await screen.findByRole('dialog');
    const absenceCallsBefore = mockedAbsenceList.mock.calls.length;
    fireEvent.change(within(dialog).getByLabelText('取消の理由'), { target: { value: '誤記録' } });
    fireEvent.click(within(dialog).getByRole('button', { name: '取り消す' }));

    await waitFor(() => expect(mockedCancel).toHaveBeenCalledTimes(1));
    await waitFor(() =>
      expect(mockedAbsenceList.mock.calls.length).toBeGreaterThan(absenceCallsBefore)
    );
  });

  it('導出された欠勤が行と件数に出ること', async () => {
    mockedShiftList.mockResolvedValue([shift]);
    mockedAbsenceList.mockResolvedValue([{ cast_id: 'c1', business_date: TODAY }]);
    await openBoard();

    expect(await screen.findByText('欠勤')).toBeInTheDocument();
    // 欠勤は未記録の部分集合。並べて置くと同じ人が二度数えられているように読める
    expect(screen.getByText('（うち欠勤 1件）')).toBeInTheDocument();
    expect(screen.getByText(/未記録 1件/)).toBeInTheDocument();
    // 欠勤と判った枠に記録の口は残さない
    expect(screen.queryByRole('button', { name: /記録する/ })).not.toBeInTheDocument();
  });

  it('実績が読めていなければ行を出さず、その場が失敗を名乗って再試行できること', async () => {
    // 読めていない実績を空として描くと、記録済みの枠まで「未記録」に化ける
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockRejectedValueOnce(new Error('boom'));
    await openBoard();

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('シフトと実績の取得に失敗しました')).toBeInTheDocument();
    expect(screen.queryByText('未記録')).not.toBeInTheDocument();

    fireEvent.click(within(region).getByRole('button', { name: '再試行' }));

    expect(await screen.findByText('未記録')).toBeInTheDocument();
  });

  it('欠勤だけが読めなければ、行は残したままそこが失敗を名乗ること', async () => {
    // 欠勤が読めていないのに行を素のまま出すと、画面が「誰も休んでいない」と言うことになる
    mockedShiftList.mockResolvedValue([shift]);
    mockedAbsenceList.mockRejectedValueOnce(new Error('boom'));
    await openBoard();

    const region = await screen.findByRole('alert');
    expect(within(region).getByText('欠勤の取得に失敗しました')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'さくらの実績を記録する' })).toBeInTheDocument();
  });

  it('飛び込みの実開始が現在時刻ではなく表示中の営業日に載ること', async () => {
    // 現在時刻だけで起こすと、別の日を見ている操作が黙って今日の営業日へ落ち、
    // 記録した行がその画面から消える
    mockedRecord.mockResolvedValue({});
    await openBoard();
    fireEvent.click(screen.getByRole('button', { name: '翌日' }));
    const tomorrow = addDaysStr(TODAY, 1);
    expect(await screen.findByText(`${tomorrow} の実績`)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: '飛び込みを記録' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() =>
      expect(
        (within(dialog).getByLabelText('実際の開始') as HTMLInputElement).value.startsWith(
          `${tomorrow}T`
        )
      ).toBe(true)
    );

    await pickOption('さくら');
    fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedRecord).toHaveBeenCalledTimes(1));
    expect(mockedRecord.mock.calls[0][0].actual_start_at.startsWith(`${tomorrow}T`)).toBe(true);
  });

  it('必須の欄が読み上げにも必須として届くこと', async () => {
    // rules は react-hook-form を設定するだけで markup には届かない。aria-required は
    // 原生属性（Input）と primitive への required（Select）からしか出ない
    const walkIn = { ...attendance, id: 'a2', shift_id: undefined };
    mockedAttendanceList.mockResolvedValue([walkIn]);
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: '飛び込みを記録' }));
    const record = await screen.findByRole('dialog');
    expect(within(record).getByRole('combobox')).toHaveAttribute('aria-required', 'true');
    expect(within(record).getByLabelText('実際の開始')).toBeRequired();
    fireEvent.click(within(record).getByRole('button', { name: 'キャンセル' }));

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を訂正' }));
    const correct = await screen.findByRole('dialog');
    expect(within(correct).getByLabelText('帰属営業日')).toBeRequired();
    fireEvent.click(within(correct).getByRole('button', { name: 'キャンセル' }));

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を取消' }));
    const cancel = await screen.findByRole('dialog');
    expect(within(cancel).getByLabelText('取消の理由')).toBeRequired();
  });

  it('欠勤がまだ届いていない間は行を出さないこと', async () => {
    // 欠勤だけ遅れて届く間に行を描くと、その姿は「誰も休んでいない」と読める
    mockedShiftList.mockResolvedValue([shift]);
    let release: (value: unknown[]) => void = () => {};
    mockedAbsenceList.mockReturnValue(
      new Promise<unknown[]>(resolve => {
        release = resolve;
      })
    );
    await openBoard();

    expect(await screen.findByText('読み込み中...')).toBeInTheDocument();
    expect(screen.queryByText('未記録')).not.toBeInTheDocument();

    release([]);

    expect(await screen.findByText('未記録')).toBeInTheDocument();
  });

  it('識別子を欠いた失敗は、汎用文言に潰さずそのまま名乗ること', async () => {
    // 識別子を欠いた要求はアダプタが組む前に止める（attendance-api.test.ts）。画面が負うのは
    // その失敗を「取消に失敗しました」へ潰さないことで、潰すと原因が画面側にあることまで消える
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockResolvedValue([{ ...attendance, id: undefined }]);
    mockedCancel.mockRejectedValue(
      new ClientDataError('当日実績の識別子が取得できていません。画面を読み直してください')
    );
    await openBoard();

    fireEvent.click(await screen.findByRole('button', { name: 'さくらの実績を取消' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('取消の理由'), { target: { value: '誤記録' } });
    fireEvent.click(within(dialog).getByRole('button', { name: '取り消す' }));

    await waitFor(() =>
      expect(notify.error).toHaveBeenCalledWith(
        expect.stringContaining('当日実績の識別子が取得できていません')
      )
    );
  });

  it('別の営業日の実績と欠勤は行にも件数にも入らないこと', async () => {
    // 取り直しは deps の変化を見た効果で始まるので、日を切り替えた最初のフレームには前の日の
    // 配列が残る。絞らないと前日の飛び込みが今日の見出しの下に並び、訂正・取消が前日の行を指す
    mockedShiftList.mockResolvedValue([shift]);
    mockedAttendanceList.mockResolvedValue([
      { ...attendance, id: 'a9', shift_id: undefined, business_date: '2020-01-01' },
    ]);
    mockedAbsenceList.mockResolvedValue([{ cast_id: 'c1', business_date: '2020-01-01' }]);
    await openBoard();

    expect(await screen.findByText('未記録')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'さくらの実績を訂正' })).not.toBeInTheDocument();
    expect(screen.queryByText('欠勤')).not.toBeInTheDocument();
    expect(screen.getByText('実績 0件')).toBeInTheDocument();
  });

  it('日付を動かすと実績と欠勤もその営業日で取り直すこと', async () => {
    await openBoard();
    await waitFor(() => expect(mockedAttendanceList).toHaveBeenCalledTimes(1));

    fireEvent.click(screen.getByRole('button', { name: '翌日' }));

    const tomorrow = addDaysStr(TODAY, 1);
    expect(await screen.findByText(`${tomorrow} の実績`)).toBeInTheDocument();
    await waitFor(() =>
      expect(mockedAttendanceList).toHaveBeenCalledWith({ business_date: tomorrow })
    );
    await waitFor(() =>
      expect(mockedAbsenceList).toHaveBeenCalledWith({ business_date: tomorrow })
    );
  });
});

describe('ダイアログが送る版と一覧の取り直し', () => {
  const TODAY = toDateStr(new Date());
  const shift = {
    id: 's1',
    cast_id: 'c1',
    work_date: TODAY,
    start_time: '18:00:00',
    end_time: '23:00:00',
    status: 'CONFIRMED',
    published: true,
    version: 0,
  };
  let rows = [shift];
  let approve: () => void = () => {};

  beforeEach(() => {
    jest.clearAllMocks();
    rows = [shift];
    mockedAttendanceList.mockResolvedValue([]);
    mockedAbsenceList.mockResolvedValue([]);
    mockedCastList.mockResolvedValue(castPage([{ id: 'c1', name: 'さくら' }]));
    mockedShiftList.mockImplementation(async () => rows);
    mockedRequestList.mockResolvedValue([
      {
        id: 'sr1',
        cast_id: 'c1',
        work_date: TODAY,
        start_time: '18:00:00',
        end_time: '23:00:00',
        status: 'PENDING',
        version: 1,
      },
    ]);
  });

  /** 出勤希望の承認を応答待ちのまま残して、タイムラインへ移る。承認の応答で一覧が裏で取り直される */
  const approveInBackground = async () => {
    mockedApprove.mockReturnValueOnce(new Promise<void>(resolve => (approve = resolve)));
    render(<ShiftsPage />);
    fireEvent.click(screen.getByRole('tab', { name: '出勤希望' }));
    fireEvent.click(await screen.findByRole('button', { name: '承認' }));
    await waitFor(() => expect(mockedApprove).toHaveBeenCalledTimes(1));
    fireEvent.click(screen.getByRole('tab', { name: 'タイムライン' }));
  };
  const finishApproval = async () => {
    rows = [{ ...shift, end_time: '23:30:00', version: 1 }];
    const before = mockedShiftList.mock.calls.length;
    await act(async () => approve());
    await waitFor(() => expect(mockedShiftList.mock.calls.length).toBeGreaterThan(before));
  };

  it('編集を開いた後に一覧が裏で取り直されても、開いた時点の行の版と値を送ること', async () => {
    mockedShiftUpdate.mockResolvedValue({});
    await approveInBackground();
    fireEvent.click(await screen.findByRole('button', { name: 'さくら 18:00–23:00 を編集' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(within(dialog).getByLabelText('終了')).toHaveValue('23:00'));
    fireEvent.change(within(dialog).getByLabelText('開始'), { target: { value: '18:30' } });

    await finishApproval();

    // 見ていない内容へ版だけを進めず、入力も置き換えない。実際にはこの送信が 412 になり、読み込みを促す
    expect(within(dialog).getByLabelText('終了')).toHaveValue('23:00');
    expect(within(dialog).getByLabelText('開始')).toHaveValue('18:30');
    const save = within(dialog).getByRole('button', { name: '保存する' });
    await waitFor(() => expect(save).toBeEnabled());
    fireEvent.click(save);
    await waitFor(() => expect(mockedShiftUpdate).toHaveBeenCalledTimes(1));
    expect(mockedShiftUpdate.mock.calls[0][1]).toEqual(
      expect.objectContaining({ start_time: '18:30:00', end_time: '23:00:00' })
    );
    expect(mockedShiftUpdate.mock.calls[0][2]).toBe(0);
  });

  it('削除の確認の後に一覧が裏で取り直されても、確認で名乗った行の版を送ること', async () => {
    mockedShiftDelete.mockResolvedValue(undefined);
    await approveInBackground();
    fireEvent.click(await screen.findByRole('button', { name: 'さくら 18:00–23:00 を削除' }));
    const confirm = await screen.findByRole('alertdialog');

    await finishApproval();

    fireEvent.click(within(confirm).getByRole('button', { name: '削除する' }));
    await waitFor(() => expect(mockedShiftDelete).toHaveBeenCalledTimes(1));
    expect(mockedShiftDelete.mock.calls[0][1]).toBe(0);
  });

  it('競合の案内を出したまま編集を閉じると取り直し、頁の公開切替が通ること', async () => {
    mockedShiftUpdate.mockRejectedValueOnce(STALE_SHIFT);
    mockedChangePublication.mockResolvedValue({ ...shift, published: false, version: 2 });
    render(<ShiftsPage />);
    fireEvent.click(screen.getByRole('tab', { name: 'タイムライン' }));
    fireEvent.click(await screen.findByRole('button', { name: 'さくら 18:00–23:00 を編集' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(within(dialog).getByLabelText('開始')).toHaveValue('18:00'));
    fireEvent.click(within(dialog).getByRole('button', { name: '保存する' }));
    await within(dialog).findByRole('button', { name: LOAD_LATEST_LABEL });

    rows = [{ ...shift, version: 1 }];
    const before = mockedShiftList.mock.calls.length;
    fireEvent.click(within(dialog).getByRole('button', { name: 'キャンセル' }));
    await waitFor(() => expect(mockedShiftList.mock.calls.length).toBeGreaterThan(before));

    const eye = await screen.findByRole('button', { name: 'さくら 18:00–23:00 を非公開にする' });
    await waitFor(() => expect(eye).toBeEnabled());
    fireEvent.click(eye);
    await waitFor(() => expect(mockedChangePublication).toHaveBeenCalledWith('s1', false, 1));
  });
});
