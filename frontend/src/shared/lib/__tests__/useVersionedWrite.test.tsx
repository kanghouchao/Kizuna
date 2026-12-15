import { startTransition, useState } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { notify } from '@/shared/notify';
import { useResource, useVersionedWrite } from '@/shared/lib';
import { duplicate, formWith } from '../hooks/testing/field-error-test-support';

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));
const mockRouter = { push: jest.fn(), replace: jest.fn() };
jest.mock('next/navigation', () => ({ useRouter: () => mockRouter }));

const messages = { success: '保存しました', failure: '保存に失敗しました' };
const rejectWith = (status: number, error?: string) => () =>
  Promise.reject({ response: { status, data: error ? { error } : {} } });

/** 取り直しの結果。404 の反映へ三つ目の引数で渡る */
const RELOADED = ['取り直した一覧'];

const setup = () => {
  const reloadTarget = jest.fn(async () => RELOADED);
  const rendered = renderHook(() => useVersionedWrite(reloadTarget));
  return { ...rendered, reloadTarget };
};

describe('useVersionedWrite', () => {
  beforeEach(() => jest.clearAllMocks());

  it('成功は応答を反映して成功文言を出し、取り直さない', async () => {
    const { result, reloadTarget } = setup();
    const onSuccess = jest.fn();

    let outcome;
    await act(async () => {
      outcome = await result.current.write(async () => ({ version: 2 }), {
        ...messages,
        onSuccess,
      });
    });

    expect(outcome).toBe('success');
    expect(onSuccess).toHaveBeenCalledWith({ version: 2 });
    expect(notify.success).toHaveBeenCalledWith('保存しました');
    expect(reloadTarget).not.toHaveBeenCalled();
    expect(result.current.busy).toBe(false);
  });

  it('412 は競合を立てて取り直すまで次を送らず、reload が競合を畳む', async () => {
    const { result, reloadTarget } = setup();

    let outcome;
    await act(async () => {
      outcome = await result.current.write(rejectWith(412, '更新されています'), messages);
    });
    expect(outcome).toBe('conflict');
    expect(result.current.conflict).toBe(true);
    expect(notify.error).toHaveBeenCalledWith('更新されています');
    expect(reloadTarget).not.toHaveBeenCalled();

    const send = jest.fn(async () => null);
    await act(async () => {
      outcome = await result.current.write(send, messages);
    });
    expect(outcome).toBe('refused');
    expect(send).not.toHaveBeenCalled();

    await act(async () => {
      await result.current.reload();
    });
    expect(reloadTarget).toHaveBeenCalledTimes(1);
    expect(result.current.conflict).toBe(false);
    await act(async () => {
      outcome = await result.current.write(send, messages);
    });
    expect(outcome).toBe('success');
  });

  it('409 はサーバの文言を出し、競合を立てず取り直さず、もう一度送れる', async () => {
    const { result, reloadTarget } = setup();
    const send = jest
      .fn()
      .mockRejectedValueOnce({ response: { status: 409, data: { error: '授与中です' } } })
      .mockResolvedValueOnce(undefined);

    let first;
    await act(async () => {
      first = await result.current.write(send, messages);
    });
    expect(result.current.conflict).toBe(false);
    let second;
    await act(async () => {
      second = await result.current.write(send, messages);
    });

    expect(first).toBe('failed');
    expect(notify.error).toHaveBeenCalledWith('授与中です');
    expect(reloadTarget).not.toHaveBeenCalled();
    expect(second).toBe('success');
  });

  it('競合は busy が戻るのと同じ描画で立てる', async () => {
    const reloadTarget = jest.fn(async () => {});
    const renders: { busy: boolean; conflict: boolean }[] = [];
    const { result } = renderHook(() => {
      const writer = useVersionedWrite(reloadTarget);
      renders.push({ busy: writer.busy, conflict: writer.conflict });
      return writer;
    });

    await act(async () => {
      await result.current.write(rejectWith(412), messages);
    });

    expect(result.current.conflict).toBe(true);
    // 送信中のまま競合の案内を出すと、案内の「読み込む」を押しても画面が送信中として捨てる
    expect(renders).not.toContainEqual({ busy: true, conflict: true });
  });

  it('404 は失敗文言を出して対象を取り直し、競合は立てない', async () => {
    const { result, reloadTarget } = setup();

    let outcome;
    await act(async () => {
      outcome = await result.current.write(rejectWith(404), messages);
    });

    expect(outcome).toBe('notFound');
    expect(notify.error).toHaveBeenCalledWith('保存に失敗しました');
    expect(reloadTarget).toHaveBeenCalledTimes(1);
    expect(result.current.conflict).toBe(false);
  });

  it('その他の失敗は文言だけを出し、取り直さない', async () => {
    const { result, reloadTarget } = setup();

    let outcome;
    await act(async () => {
      outcome = await result.current.write(rejectWith(400, '入力が不正です'), messages);
    });

    expect(outcome).toBe('failed');
    expect(notify.error).toHaveBeenCalledWith('入力が不正です');
    expect(reloadTarget).not.toHaveBeenCalled();
    expect(result.current.conflict).toBe(false);
  });

  it('423 はサーバの文言を出し、競合を立てず取り直さず、もう一度送れる', async () => {
    const { result, reloadTarget } = setup();
    const send = jest
      .fn()
      .mockRejectedValueOnce({ response: { status: 423, data: { error: '処理中です' } } })
      .mockResolvedValueOnce(undefined);

    let first;
    await act(async () => {
      first = await result.current.write(send, messages);
    });
    let second;
    await act(async () => {
      second = await result.current.write(send, messages);
    });

    expect(first).toBe('failed');
    expect(notify.error).toHaveBeenCalledWith('処理中です');
    expect(reloadTarget).not.toHaveBeenCalled();
    expect(second).toBe('success');
    expect(send).toHaveBeenCalledTimes(2);
  });

  it.each([
    [412, 'conflict', true],
    [409, 'failed', false],
    [404, 'notFound', false],
    [403, 'forbidden', false],
    [428, 'failed', false],
    [400, 'failed', false],
  ])(
    'failure に関数を渡すと %i のエラーと種類 %s を受け取り、案内は出さない（404 の反映は取り直した結果も受け取る）',
    async (status, kind, conflict) => {
      const { result, reloadTarget } = setup();
      const failure = jest.fn();
      const onFailure = jest.fn();
      const error = { response: { status, data: { error: 'サーバの文言' } } };

      let outcome;
      await act(async () => {
        outcome = await result.current.write(() => Promise.reject(error), { failure, onFailure });
      });

      expect(outcome).toBe(kind);
      expect(failure).toHaveBeenCalledWith(error, kind);
      expect(onFailure).toHaveBeenCalledWith(error, kind, status === 404 ? RELOADED : undefined);
      expect(notify.error).not.toHaveBeenCalled();
      expect(notify.success).not.toHaveBeenCalled();
      expect(result.current.conflict).toBe(conflict);
      expect(reloadTarget).toHaveBeenCalledTimes(status === 404 ? 1 : 0);
    }
  );

  it('403 は文言の案内を出し、forbidden を返して取り直さない', async () => {
    const { result, reloadTarget } = setup();

    let outcome;
    await act(async () => {
      outcome = await result.current.write(rejectWith(403), messages);
    });

    expect(outcome).toBe('forbidden');
    expect(notify.error).toHaveBeenCalledWith('保存に失敗しました');
    expect(reloadTarget).not.toHaveBeenCalled();
    expect(result.current.conflict).toBe(false);
  });

  it('onFailure は 404 の取り直しが終わってから呼び、返した promise の完了まで busy を残す', async () => {
    const order: string[] = [];
    const reloadTarget = jest.fn(async () => {
      order.push('reload');
    });
    const { result } = renderHook(() => useVersionedWrite(reloadTarget));
    let finish: () => void = () => {};
    const onFailure = jest.fn(() => {
      order.push('onFailure');
      return new Promise<void>(resolve => (finish = resolve));
    });

    let pending: Promise<unknown> = Promise.resolve();
    act(() => {
      pending = result.current.write(rejectWith(404), { ...messages, onFailure });
    });
    await waitFor(() => expect(onFailure).toHaveBeenCalled());
    expect(order).toEqual(['reload', 'onFailure']);
    expect(result.current.busy).toBe(true);

    await act(async () => {
      finish();
      await pending;
    });
    expect(result.current.busy).toBe(false);
  });

  it('404 の取り直しを待つ間も、画面遷移の transition は描かれる', async () => {
    let finish: () => void = () => {};
    const reloadTarget = jest.fn(() => new Promise<void>(resolve => (finish = resolve)));
    const { result } = renderHook(() => {
      const [left, setLeft] = useState(false);
      return { left, setLeft, ...useVersionedWrite(reloadTarget) };
    });

    let pending: Promise<unknown> = Promise.resolve();
    await act(async () => {
      pending = result.current.write(rejectWith(404), messages);
    });
    expect(reloadTarget).toHaveBeenCalledTimes(1);
    // ルータの遷移と同じく、transition の中で画面を進める
    await act(async () => {
      startTransition(() => result.current.setLeft(true));
    });

    expect(result.current.left).toBe(true);
    expect(result.current.busy).toBe(true);

    await act(async () => {
      finish();
      await pending;
    });
    expect(result.current.busy).toBe(false);
  });

  it('reload は取り直しの結果を返す', async () => {
    const { result } = renderHook(() => useVersionedWrite(async () => 'latest'));

    let reloaded;
    await act(async () => {
      reloaded = await result.current.reload();
    });

    expect(reloaded).toBe('latest');
  });

  it('412 の結末を受けてから始めた取り直しは、取得中の表示を描く', async () => {
    let finishFetch: (value: string) => void = () => {};
    const fetcher = jest
      .fn<Promise<string>, []>()
      .mockResolvedValueOnce('古い内容')
      .mockImplementationOnce(() => new Promise(resolve => (finishFetch = resolve)));
    const { result } = renderHook(() => {
      const resource = useResource(fetcher);
      return { resource, writer: useVersionedWrite(resource.reload) };
    });
    await waitFor(() => expect(result.current.resource.data).toBe('古い内容'));

    let reloading: Promise<unknown> = Promise.resolve();
    await act(async () => {
      const outcome = await result.current.writer.write(rejectWith(412), messages);
      if (outcome === 'conflict') reloading = result.current.writer.reload();
    });
    expect(result.current.resource.isLoading).toBe(true);
    // 取得中は busy が戻っていても、競合の標識が次の書き込みを止める
    expect(result.current.writer.busy).toBe(false);
    const send = jest.fn(async () => null);
    expect(await act(() => result.current.writer.write(send, messages))).toBe('refused');

    await act(async () => {
      finishFetch('最新の内容');
      await reloading;
    });
    expect(result.current.resource.isLoading).toBe(false);
    expect(result.current.resource.data).toBe('最新の内容');
    expect(result.current.writer.conflict).toBe(false);
    expect(send).not.toHaveBeenCalled();
  });

  it('取り直しが終わるまでは、412 の後も 404 の後も次を送らない', async () => {
    let finishReload: () => void = () => {};
    const reloadTarget = jest.fn(() => new Promise<void>(resolve => (finishReload = resolve)));
    const { result } = renderHook(() => useVersionedWrite(reloadTarget));
    const send = jest.fn(async () => null);

    await act(async () => {
      await result.current.write(rejectWith(412), messages);
    });
    let reloading: Promise<void> = Promise.resolve();
    act(() => {
      reloading = result.current.reload();
    });
    expect(await act(() => result.current.write(send, messages))).toBe('refused');
    await act(async () => {
      finishReload();
      await reloading;
    });
    expect(result.current.conflict).toBe(false);

    let notFound: Promise<unknown> = Promise.resolve();
    act(() => {
      notFound = result.current.write(rejectWith(404), messages);
    });
    await waitFor(() => expect(reloadTarget).toHaveBeenCalledTimes(2));
    expect(await act(() => result.current.write(send, messages))).toBe('refused');
    expect(result.current.busy).toBe(true);
    await act(async () => {
      finishReload();
      await notFound;
    });
    expect(result.current.busy).toBe(false);
    expect(send).not.toHaveBeenCalled();
  });

  it.each([
    ['先に始めた方が先に終わる', [0, 1]],
    ['後に始めた方が先に終わる', [1, 0]],
  ])('重なった取り直しは、最後に始めたものの完了で競合を畳む（%s）', async (_, order) => {
    const finishes: (() => void)[] = [];
    const reloadTarget = jest.fn(() => new Promise<void>(resolve => finishes.push(resolve)));
    const { result } = renderHook(() => useVersionedWrite(reloadTarget));

    await act(async () => {
      await result.current.write(rejectWith(412), messages);
    });
    const reloads: Promise<void>[] = [];
    act(() => {
      reloads.push(result.current.reload(), result.current.reload());
    });
    await act(async () => {
      finishes[order[0]]();
      await reloads[order[0]];
    });
    expect(result.current.conflict).toBe(order[0] === 0);
    await act(async () => {
      finishes[order[1]]();
      await reloads[order[1]];
    });
    expect(result.current.conflict).toBe(false);
  });

  it('successTo へ移る場合は、遷移が反映されるまで busy を残す', async () => {
    const { result } = setup();
    let arrive: () => void = () => {};
    const navigating = new Promise<void>(resolve => (arrive = resolve));
    // router.push と同じく何も返さず、自分の transition の中で画面を進める
    mockRouter.push.mockImplementationOnce(() => {
      startTransition(async () => {
        await navigating;
      });
    });

    let outcome;
    await act(async () => {
      outcome = await result.current.write(async () => null, {
        ...messages,
        successTo: { push: '/list' },
      });
    });
    expect(outcome).toBe('success');
    expect(mockRouter.push).toHaveBeenCalledWith('/list');
    expect(result.current.busy).toBe(true);

    await act(async () => {
      arrive();
    });
    expect(result.current.busy).toBe(false);
  });

  it('failureTo はエラーと失敗の種類から行き先を選ぶ', async () => {
    const { result } = setup();
    const failureTo = jest.fn(() => ({ replace: '/list' }));

    await act(async () => {
      await result.current.write(rejectWith(404), { ...messages, failureTo });
    });

    expect(failureTo).toHaveBeenCalledWith({ response: { status: 404, data: {} } }, 'notFound');
    expect(mockRouter.replace).toHaveBeenCalledWith('/list');
  });

  it('送信中の二度目は同じ描画の中でも送らない', async () => {
    const { result } = setup();
    let finish: (value: null) => void = () => {};
    const first = jest.fn(() => new Promise<null>(resolve => (finish = resolve)));
    const second = jest.fn(async () => null);

    let pending: Promise<unknown> = Promise.resolve();
    let outcome;
    await act(async () => {
      pending = result.current.write(first, messages);
      outcome = await result.current.write(second, messages);
    });
    expect(outcome).toBe('refused');
    expect(second).not.toHaveBeenCalled();
    expect(result.current.busy).toBe(true);

    await act(async () => {
      finish(null);
      await pending;
    });
    expect(result.current.busy).toBe(false);
  });

  it('form の欄に details を出せた 409 は案内を出さず、次を送る', async () => {
    const { result, reloadTarget } = setup();
    const form = formWith('name');
    const onFailure = jest.fn();
    const error = duplicate('name');

    let outcome;
    await act(async () => {
      outcome = await result.current.write(() => Promise.reject(error), {
        ...messages,
        onFailure,
        form,
      });
    });

    expect(outcome).toBe('failed');
    expect(result.current.conflict).toBe(false);
    expect(reloadTarget).not.toHaveBeenCalled();
    expect(notify.error).not.toHaveBeenCalled();
    expect(onFailure).toHaveBeenCalledWith(error, 'failed', undefined);
    expect(form.errors.name?.message).toBe('同じ名前が既に登録されています');

    const send = jest.fn(async () => null);
    await act(async () => {
      outcome = await result.current.write(send, { ...messages, form });
    });
    expect(outcome).toBe('success');
  });

  it('form に欄の無い details の 409 は、案内を出して競合は立てない', async () => {
    const { result } = setup();
    const form = formWith('name');

    let outcome;
    await act(async () => {
      outcome = await result.current.write(() => Promise.reject(duplicate('code')), {
        ...messages,
        form,
      });
    });

    expect(outcome).toBe('failed');
    expect(result.current.conflict).toBe(false);
    expect(notify.error).toHaveBeenCalledWith('同じ名前が既に登録されています');
  });

  it('応答を待つ間に書き換えた欄を名指す 409 は、欄に出さずに案内を出す', async () => {
    const { result } = setup();
    const form = formWith('name');
    let reject: (reason: unknown) => void = () => {};

    let pending: Promise<unknown> = Promise.resolve();
    act(() => {
      pending = result.current.write(() => new Promise((_, rej) => (reject = rej)), {
        ...messages,
        form,
      });
    });
    form.values.name = '別の名前';
    let outcome;
    await act(async () => {
      reject(duplicate('name'));
      outcome = await pending;
    });

    expect(outcome).toBe('failed');
    expect(form.errors).toEqual({});
    expect(notify.error).toHaveBeenCalledWith('同じ名前が既に登録されています');
  });

  it('details の一部しか欄に出せない 409 は、出せた欄に誤りを残して案内も出す', async () => {
    const { result } = setup();
    const form = formWith('name');
    const error = {
      response: {
        status: 409,
        data: {
          error: '値が重複しています',
          details: { name: '名前の重複', code: 'コードの重複' },
        },
      },
    };

    let outcome;
    await act(async () => {
      outcome = await result.current.write(() => Promise.reject(error), { ...messages, form });
    });

    expect(outcome).toBe('failed');
    expect(result.current.conflict).toBe(false);
    expect(form.errors.name?.message).toBe('名前の重複');
    expect(notify.error).toHaveBeenCalledWith('値が重複しています');
  });

  it('fieldErrorPeers の組の欄を応答を待つ間に書き換えた 409 は、名指された欄に出さない', async () => {
    const { result } = setup();
    const form = formWith('start_time', 'work_date');
    let reject: (reason: unknown) => void = () => {};

    let pending: Promise<unknown> = Promise.resolve();
    act(() => {
      pending = result.current.write(() => new Promise((_, rej) => (reject = rej)), {
        ...messages,
        form,
        fieldErrorPeers: { start_time: ['work_date'] },
      });
    });
    form.values.work_date = '2030-01-03';
    await act(async () => {
      reject(duplicate('start_time'));
      await pending;
    });

    expect(form.errors).toEqual({});
  });
});
