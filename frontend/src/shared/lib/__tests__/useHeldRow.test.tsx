import { act, renderHook } from '@testing-library/react';
import { notify } from '@/shared/notify';
import { type RowWriter, useHeldRow } from '@/shared/lib';

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

interface Row {
  id: string;
  version: number;
}

const A: Row = { id: 'a', version: 1 };
const B: Row = { id: 'b', version: 5 };
const stale = { response: { status: 412, data: {} } };

const writerOf = (reload: () => Promise<Row[] | null>, conflict = false): RowWriter<Row> => ({
  busy: false,
  conflict,
  write: jest.fn(),
  reload: jest.fn(reload),
});

const setup = (writer: RowWriter<Row>, opened: Row | null = A) =>
  renderHook(
    ({ open, row, w }: { open: boolean; row: Row | null; w: RowWriter<Row> }) =>
      useHeldRow(open, row, w),
    { initialProps: { open: true, row: opened, w: writer } }
  );

describe('useHeldRow', () => {
  beforeEach(() => jest.clearAllMocks());

  it('一覧が裏で取り直されても、開いた時点の行を持ち続ける', () => {
    const { result, rerender } = setup(writerOf(async () => [{ ...A, version: 2 }]));
    rerender({ open: true, row: A, w: writerOf(async () => [{ ...A, version: 3 }]) });
    expect(result.current.row).toBe(A);
  });

  it('412 で止め、最新を読み込むと同じ id の新しい行に替える', async () => {
    const fresh = { ...A, version: 2 };
    const { result } = setup(writerOf(async () => [B, fresh]));
    act(() => void result.current.reflectFailure(stale, 'conflict'));
    expect(result.current.loss).toBe('conflict');

    await act(async () => result.current.load());
    expect(result.current.row).toBe(fresh);
    expect(result.current.loss).toBeNull();
    expect(result.current.loading).toBe(false);
  });

  it('読み込んだ一覧に行が無ければ gone にする', async () => {
    const { result } = setup(writerOf(async () => [B]));
    await act(async () => result.current.load());
    expect(result.current.loss).toBe('gone');
    expect(result.current.row).toBe(A);
  });

  it('読み込めなければ競合のまま残して知らせ、もう一度読み込める', async () => {
    const fresh = { ...A, version: 2 };
    const reload = jest
      .fn<Promise<Row[] | null>, []>()
      .mockResolvedValueOnce(null)
      .mockResolvedValueOnce([fresh]);
    const { result } = setup(writerOf(reload));
    act(() => void result.current.reflectFailure(stale, 'conflict'));

    await act(async () => result.current.load());
    expect(result.current.loss).toBe('conflict');
    expect(result.current.row).toBe(A);
    expect(notify.error).toHaveBeenCalledTimes(1);

    await act(async () => result.current.load());
    expect(result.current.loss).toBeNull();
    expect(result.current.row).toBe(fresh);
  });

  it('閉じて開き直した後に届いた前の回の読み込みは、行にも状態にも反映しない', async () => {
    let release: (rows: Row[] | null) => void = () => {};
    const writer = writerOf(() => new Promise(resolve => (release = resolve)));
    const { result, rerender } = setup(writer);
    act(() => void result.current.reflectFailure(stale, 'conflict'));
    let pending: Promise<void> = Promise.resolve();
    act(() => {
      pending = result.current.load();
    });
    expect(result.current.loading).toBe(true);

    rerender({ open: false, row: A, w: writer });
    expect(result.current.loading).toBe(false);
    rerender({ open: true, row: B, w: writer });
    await act(async () => {
      release([{ ...A, version: 2 }]);
      await pending;
    });
    expect(result.current.row).toBe(B);
    expect(result.current.loss).toBeNull();
    expect(result.current.loading).toBe(false);

    // 同じ行を開き直しても、前の回の結果は持ち込まない
    const again = writerOf(() => new Promise(resolve => (release = resolve)));
    rerender({ open: true, row: A, w: again });
    act(() => {
      pending = result.current.load();
    });
    rerender({ open: false, row: A, w: again });
    rerender({ open: true, row: A, w: again });
    await act(async () => {
      release(null);
      await pending;
    });
    expect(result.current.row).toBe(A);
    expect(notify.error).not.toHaveBeenCalled();
  });

  it('閉じる前の leave は、競合が残っているときだけ取り直す', () => {
    const calm = writerOf(async () => [A]);
    setup(calm).result.current.leave();
    expect(calm.reload).not.toHaveBeenCalled();

    const halted = writerOf(async () => [A], true);
    setup(halted).result.current.leave();
    expect(halted.reload).toHaveBeenCalledTimes(1);
  });
});
