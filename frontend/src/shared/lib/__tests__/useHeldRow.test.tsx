import { act, renderHook } from '@testing-library/react';
import { notify } from '@/shared/notify';
import {
  type RowWriter,
  type WriteFailure,
  useHeldRow,
  useManagedList,
  useVersionedWrite,
} from '@/shared/lib';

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

interface Failure {
  error: unknown;
  kind: WriteFailure;
  reloaded?: Row[] | null;
}
const STALE: Failure = { error: stale, kind: 'conflict' };

/** write は送らずに failure の失敗として反映を呼ぶ。useVersionedWrite と同じく、404 では取り直した一覧を渡す */
const writerOf = (
  reload: () => Promise<Row[] | null>,
  conflict = false,
  failure: Failure = STALE
): RowWriter<Row> => ({
  busy: false,
  conflict,
  write: jest.fn(async (_send, options) => {
    await options.onFailure?.(failure.error, failure.kind, failure.reloaded);
    return failure.kind;
  }) as RowWriter<Row>['write'],
  reload: jest.fn(reload),
});

const send = async () => undefined;
const writeThrough = (held: { write: ReturnType<typeof useHeldRow<Row>>['write'] }) =>
  act(async () => {
    await held.write(send, { failure: '' });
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
    await writeThrough(result.current);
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
    await writeThrough(result.current);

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
    await writeThrough(result.current);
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

  it('業務の 409 は止めず写しも残し、write が返った後に取り直して競合を畳む', async () => {
    const business: Failure = { error: { response: { status: 409, data: {} } }, kind: 'conflict' };
    const writer = writerOf(async () => [{ ...A, version: 2 }], true, business);
    let reloadedInsideWrite = false;
    (writer.write as jest.Mock).mockImplementation(async (_send, options) => {
      await options.onFailure?.(business.error, business.kind);
      reloadedInsideWrite = (writer.reload as jest.Mock).mock.calls.length > 0;
      return business.kind;
    });
    const { result } = setup(writer);

    await writeThrough(result.current);

    expect(reloadedInsideWrite).toBe(false);
    expect(writer.reload).toHaveBeenCalledTimes(1);
    expect(result.current.loss).toBeNull();
    expect(result.current.row).toBe(A);
  });

  it('404 は取り直した一覧に行が無いときだけ gone にし、行が残るか読めなかったときは止めない', async () => {
    const notFound = { response: { status: 404, data: {} } };
    const gone = setup(
      writerOf(async () => [B], false, { error: notFound, kind: 'notFound', reloaded: [B] })
    );
    await writeThrough(gone.result.current);
    expect(gone.result.current.loss).toBe('gone');

    for (const reloaded of [[B, { ...A, version: 2 }], null]) {
      const kept = setup(
        writerOf(async () => [], false, { error: notFound, kind: 'notFound', reloaded })
      );
      await writeThrough(kept.result.current);
      expect(kept.result.current.loss).toBeNull();
      expect(kept.result.current.row).toBe(A);
    }
  });

  it('閉じる前の leave は、競合が残っているときだけ取り直す', () => {
    const calm = writerOf(async () => [A]);
    setup(calm).result.current.leave();
    expect(calm.reload).not.toHaveBeenCalled();

    const halted = writerOf(async () => [A], true);
    setup(halted).result.current.leave();
    expect(halted.reload).toHaveBeenCalledTimes(1);
  });
  it('読み込みが同じ一覧の後の取り直しに追い越されても、失敗とせず追い越した側の行を持つ', async () => {
    const resolvers: Array<(rows: Row[]) => void> = [];
    const fetcher = () => new Promise<Row[]>(resolve => resolvers.push(resolve));
    const { result } = renderHook(() => {
      const list = useManagedList(fetcher);
      const writer = useVersionedWrite(list.refetch);
      return { list, writer, held: useHeldRow(true, A, writer) };
    });
    await act(async () => resolvers[0]([A]));
    await act(async () => {
      await result.current.held.write(() => Promise.reject(stale), { failure: () => undefined });
    });

    let loading: Promise<void> = Promise.resolve();
    act(() => {
      loading = result.current.held.load();
    });
    act(() => void result.current.list.refetch());
    const fresh = { ...A, version: 3 };
    await act(async () => {
      resolvers[1]([{ ...A, version: 2 }]);
      resolvers[2]([fresh]);
      await loading;
    });

    expect(notify.error).not.toHaveBeenCalled();
    expect(result.current.held.row).toEqual(fresh);
    expect(result.current.held.loss).toBeNull();
    expect(result.current.held.loading).toBe(false);
  });
});
