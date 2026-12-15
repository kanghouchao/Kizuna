import { startTransition, useState } from 'react';
import { act, renderHook } from '@testing-library/react';
import { notify } from '@/shared/notify';
import { useWrite } from '@/shared/lib';
import { recordTransitionStart } from '../hooks/router-transitions';
import type { WriteOptions } from '../hooks/useWrite';
import { duplicate, formWith } from '../hooks/testing/field-error-test-support';

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));
const mockRouter = { push: jest.fn(), replace: jest.fn() };
jest.mock('next/navigation', () => ({ useRouter: () => mockRouter }));

const failure = '保存に失敗しました';
const rejectWith = (status: number, error?: string) => () =>
  Promise.reject({ response: { status, data: error ? { error } : {} } });

function deferred<T = void>() {
  let resolve: (value: T) => void = () => {};
  let reject: (reason: unknown) => void = () => {};
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

describe('useWrite', () => {
  beforeEach(() => jest.clearAllMocks());

  it('成功は成功文言を出して応答を反映し、busy を戻す', async () => {
    const { result } = renderHook(() => useWrite());
    const onSuccess = jest.fn();

    let outcome;
    await act(async () => {
      outcome = await result.current.write(async () => ({ id: 1 }), {
        success: '保存しました',
        failure,
        onSuccess,
      });
    });

    expect(outcome).toBe('success');
    expect(notify.success).toHaveBeenCalledWith('保存しました');
    expect(onSuccess).toHaveBeenCalledWith({ id: 1 });
    expect(notify.error).not.toHaveBeenCalled();
    expect(result.current.busy).toBe(false);
  });

  it('success を省くと成功の案内を出さない', async () => {
    const { result } = renderHook(() => useWrite());
    const onSuccess = jest.fn();

    await act(async () => {
      await result.current.write(async () => null, { failure, onSuccess });
    });

    expect(onSuccess).toHaveBeenCalled();
    expect(notify.success).not.toHaveBeenCalled();
  });

  it.each([
    ['サーバの理由', rejectWith(400, '入力が不正です'), '入力が不正です'],
    ['既定の文言', rejectWith(500), failure],
  ])('failure が文言の失敗は%sを error で出し、反映しない', async (_, send, message) => {
    const { result } = renderHook(() => useWrite());
    const onSuccess = jest.fn();

    let outcome;
    await act(async () => {
      outcome = await result.current.write(send, { success: '保存しました', failure, onSuccess });
    });

    expect(outcome).toBe('failed');
    expect(notify.error).toHaveBeenCalledWith(message);
    expect(notify.success).not.toHaveBeenCalled();
    expect(onSuccess).not.toHaveBeenCalled();
    expect(result.current.busy).toBe(false);
  });

  it('failure が関数ならエラーを渡して案内を任せる', async () => {
    const { result } = renderHook(() => useWrite());
    const error = { response: { status: 409, data: {} } };
    const present = jest.fn();

    let outcome;
    await act(async () => {
      outcome = await result.current.write(() => Promise.reject(error), { failure: present });
    });

    expect(outcome).toBe('failed');
    expect(present).toHaveBeenCalledWith(error);
    expect(notify.error).not.toHaveBeenCalled();
  });

  it('onFailure にエラーを渡し、返した promise が終わるまで busy を残す', async () => {
    const { result } = renderHook(() => useWrite());
    const error = { response: { status: 404, data: {} } };
    const reloading = deferred();
    const onFailure = jest.fn(() => reloading.promise);

    let pending: Promise<unknown> = Promise.resolve();
    await act(async () => {
      pending = result.current.write(() => Promise.reject(error), { failure, onFailure });
    });

    expect(onFailure).toHaveBeenCalledWith(error);
    expect(notify.error).toHaveBeenCalledWith(failure);
    expect(result.current.busy).toBe(true);

    await act(async () => {
      reloading.resolve();
      await pending;
    });
    expect(await pending).toBe('failed');
    expect(result.current.busy).toBe(false);
  });

  it('同じフレームの二度目の呼び出しは送らない', async () => {
    const { result } = renderHook(() => useWrite());
    const response = deferred<null>();
    const send = jest.fn(() => response.promise);

    let pending: Promise<unknown> = Promise.resolve();
    let second;
    await act(async () => {
      pending = result.current.write(send, { failure });
      second = await result.current.write(send, { failure });
    });

    expect(second).toBe('refused');
    expect(send).toHaveBeenCalledTimes(1);
    expect(result.current.busy).toBe(true);

    await act(async () => {
      response.resolve(null);
      await pending;
    });
    expect(result.current.busy).toBe(false);
  });

  it('応答を待つ間も、画面遷移の transition は描かれる', async () => {
    const { result } = renderHook(() => {
      const [left, setLeft] = useState(false);
      return { left, setLeft, ...useWrite() };
    });
    const response = deferred<null>();

    let pending: Promise<unknown> = Promise.resolve();
    await act(async () => {
      pending = result.current.write(() => response.promise, { failure });
    });
    // ルータの遷移と同じく、transition の中で画面を進める
    await act(async () => {
      startTransition(() => result.current.setLeft(true));
    });

    expect(result.current.left).toBe(true);
    expect(result.current.busy).toBe(true);

    await act(async () => {
      response.resolve(null);
      await pending;
    });
    expect(result.current.busy).toBe(false);
  });

  it('onSuccess が返した promise が終わるまで busy を残す', async () => {
    const { result } = renderHook(() => useWrite());
    const reloading = deferred();

    let pending: Promise<unknown> = Promise.resolve();
    await act(async () => {
      pending = result.current.write(async () => null, {
        failure,
        onSuccess: () => reloading.promise,
      });
    });
    expect(result.current.busy).toBe(true);

    await act(async () => {
      reloading.resolve();
      await pending;
    });
    expect(result.current.busy).toBe(false);
  });

  it('successTo への遷移が反映されるまで busy を残す', async () => {
    const { result } = renderHook(() => useWrite());
    const navigating = deferred();
    // router.push と同じく何も返さず、自分の transition の中で画面を進める
    mockRouter.push.mockImplementationOnce(() => {
      startTransition(async () => {
        await navigating.promise;
      });
    });

    await act(async () => {
      await result.current.write(async () => null, { failure, successTo: { push: '/list' } });
    });
    expect(result.current.busy).toBe(true);

    await act(async () => {
      navigating.resolve();
    });
    expect(result.current.busy).toBe(false);
  });

  it('onSuccess が同期に出した更新は、返した promise を待つ間に描かれる', async () => {
    const reloading = deferred();
    const { result } = renderHook(() => {
      const [closed, setClosed] = useState(false);
      return { closed, setClosed, ...useWrite() };
    });

    let pending: Promise<unknown> = Promise.resolve();
    await act(async () => {
      pending = result.current.write(async () => null, {
        failure,
        onSuccess: () => {
          result.current.setClosed(true);
          return reloading.promise;
        },
      });
    });
    expect(result.current.closed).toBe(true);
    expect(result.current.busy).toBe(true);

    await act(async () => {
      reloading.resolve();
      await pending;
    });
    expect(result.current.busy).toBe(false);
  });

  it.each([
    ['onSuccess', async () => null],
    ['onFailure', rejectWith(500)],
  ])(
    '%s が返した promise を待つ間も、画面遷移の transition は描かれる',
    async (reflection, send) => {
      const { result } = renderHook(() => {
        const [left, setLeft] = useState(false);
        return { left, setLeft, ...useWrite() };
      });
      const reloading = deferred();

      let pending: Promise<unknown> = Promise.resolve();
      await act(async () => {
        pending = result.current.write(send, { failure, [reflection]: () => reloading.promise });
      });
      // ルータの遷移と同じく、transition の中で画面を進める
      await act(async () => {
        startTransition(() => result.current.setLeft(true));
      });

      expect(result.current.left).toBe(true);
      expect(result.current.busy).toBe(true);

      await act(async () => {
        reloading.resolve();
        await pending;
      });
      expect(result.current.busy).toBe(false);
    }
  );

  it('返した promise の中で await の後に出した状態は、busy が戻るより後には描かれない', async () => {
    const renders: { busy: boolean; shown: boolean }[] = [];
    const { result } = renderHook(() => {
      const [shown, setShown] = useState(false);
      const writer = useWrite();
      renders.push({ busy: writer.busy, shown });
      return { setShown, ...writer };
    });
    const lookup = deferred();

    let pending: Promise<unknown> = Promise.resolve();
    await act(async () => {
      pending = result.current.write(rejectWith(404), {
        failure,
        onFailure: async () => {
          await lookup.promise;
          result.current.setShown(true);
        },
      });
    });
    await act(async () => {
      lookup.resolve();
      await pending;
    });

    expect(renders.at(-1)).toEqual({ busy: false, shown: true });
    // 状態が出る前に busy が戻ると、失敗の表示が無いまま押せる描画ができる
    expect(renders.slice(1)).not.toContainEqual({ busy: false, shown: false });
  });

  it('返した promise の中で await の後に始めた遷移も、反映されるまで busy を残す', async () => {
    const { result } = renderHook(() => useWrite());
    const reloading = deferred();
    const navigating = deferred();

    let pending: Promise<unknown> = Promise.resolve();
    await act(async () => {
      pending = result.current.write(async () => null, {
        failure,
        onSuccess: async () => {
          await reloading.promise;
          // router.push と同じく、自分の transition の中で画面を進める
          startTransition(async () => {
            await navigating.promise;
          });
        },
      });
    });
    await act(async () => {
      reloading.resolve();
      await pending;
    });
    expect(result.current.busy).toBe(true);

    await act(async () => {
      navigating.resolve();
    });
    expect(result.current.busy).toBe(false);
  });

  it('onSuccess が返した promise の reject は呼び出し元へ返して busy を戻す', async () => {
    const { result } = renderHook(() => useWrite());
    const broken = new Error('取り直しに失敗');

    let thrown;
    await act(async () => {
      thrown = await result.current
        .write(async () => null, { failure, onSuccess: () => Promise.reject(broken) })
        .catch(error => error);
    });

    expect(thrown).toBe(broken);
    expect(notify.error).not.toHaveBeenCalled();
    expect(result.current.busy).toBe(false);
  });

  it('onSuccess の例外は失敗として案内せず、呼び出し元へ返して busy を戻す', async () => {
    const { result } = renderHook(() => useWrite());
    const broken = new Error('反映に失敗');

    let thrown;
    await act(async () => {
      thrown = await result.current
        .write(async () => null, {
          success: '保存しました',
          failure,
          onSuccess: () => {
            throw broken;
          },
        })
        .catch(error => error);
    });

    expect(thrown).toBe(broken);
    expect(notify.success).toHaveBeenCalledWith('保存しました');
    expect(notify.error).not.toHaveBeenCalled();
    expect(result.current.busy).toBe(false);

    const send = jest.fn(async () => null);
    await act(async () => {
      await result.current.write(send, { failure });
    });
    expect(send).toHaveBeenCalledTimes(1);
  });

  it('failure の案内が投げた例外は呼び出し元へ返して busy を戻す', async () => {
    const { result } = renderHook(() => useWrite());
    const broken = new Error('案内に失敗');

    let thrown;
    await act(async () => {
      thrown = await result.current
        .write(rejectWith(500), {
          failure: () => {
            throw broken;
          },
        })
        .catch(error => error);
    });

    expect(thrown).toBe(broken);
    expect(result.current.busy).toBe(false);

    const send = jest.fn(async () => null);
    await act(async () => {
      await result.current.write(send, { failure });
    });
    expect(send).toHaveBeenCalledTimes(1);
  });

  it('画面が外れた後の応答は、案内だけを出して反映しない', async () => {
    const { result, unmount } = renderHook(() => useWrite());
    const response = deferred<null>();
    const onSuccess = jest.fn();

    let pending: Promise<unknown> = Promise.resolve();
    act(() => {
      pending = result.current.write(() => response.promise, {
        success: '保存しました',
        failure,
        onSuccess,
      });
    });
    unmount();
    await act(async () => {
      response.resolve(null);
      await pending;
    });

    expect(notify.success).toHaveBeenCalledWith('保存しました');
    expect(onSuccess).not.toHaveBeenCalled();
  });

  it('画面が外れた後の失敗は、案内だけを出して反映しない', async () => {
    const { result, unmount } = renderHook(() => useWrite());
    const response = deferred<null>();
    const onFailure = jest.fn();

    let pending: Promise<unknown> = Promise.resolve();
    act(() => {
      pending = result.current.write(() => response.promise, { failure, onFailure });
    });
    unmount();
    await act(async () => {
      response.reject({ response: { status: 500, data: {} } });
      await pending;
    });

    expect(notify.error).toHaveBeenCalledWith(failure);
    expect(onFailure).not.toHaveBeenCalled();
  });

  it('form の欄に details を出せた失敗は案内を出さず、onFailure を呼ぶ', async () => {
    const { result } = renderHook(() => useWrite());
    const form = formWith('name');
    const onFailure = jest.fn();
    const error = duplicate('name');

    let outcome;
    await act(async () => {
      outcome = await result.current.write(() => Promise.reject(error), {
        failure,
        onFailure,
        form,
      });
    });

    expect(outcome).toBe('failed');
    expect(form.errors.name?.message).toBe('同じ名前が既に登録されています');
    expect(notify.error).not.toHaveBeenCalled();
    expect(onFailure).toHaveBeenCalledWith(error);
  });

  it('応答を待つ間に書き換えた欄には details を出さず、サーバの理由を案内する', async () => {
    const { result } = renderHook(() => useWrite());
    const form = formWith('email');
    form.values.email = 'a@example.com';
    const response = deferred<null>();

    let pending: Promise<unknown> = Promise.resolve();
    act(() => {
      pending = result.current.write(() => response.promise, { failure, form });
    });
    form.values.email = 'b@example.com';
    await act(async () => {
      response.reject(duplicate('email'));
      await pending;
    });

    expect(form.errors).toEqual({});
    expect(notify.error).toHaveBeenCalledWith('同じ名前が既に登録されています');
  });

  it('form に欄の無い details は今までどおりサーバの理由を案内する', async () => {
    const { result } = renderHook(() => useWrite());
    const form = formWith('name');

    await act(async () => {
      await result.current.write(() => Promise.reject(duplicate('code')), { failure, form });
    });

    expect(form.errors).toEqual({});
    expect(notify.error).toHaveBeenCalledWith('同じ名前が既に登録されています');
  });

  it('details の一部しか欄に出せない失敗は、出せた欄に誤りを残してサーバの理由も案内する', async () => {
    const { result } = renderHook(() => useWrite());
    const form = formWith('name');
    const onFailure = jest.fn();
    const error = {
      response: {
        status: 409,
        data: {
          error: '値が重複しています',
          details: { name: '名前の重複', code: 'コードの重複' },
        },
      },
    };

    await act(async () => {
      await result.current.write(() => Promise.reject(error), { failure, onFailure, form });
    });

    expect(form.errors.name?.message).toBe('名前の重複');
    expect(form.errors.code).toBeUndefined();
    expect(notify.error).toHaveBeenCalledWith('値が重複しています');
    expect(onFailure).toHaveBeenCalledWith(error);
  });

  it('画面が外れた後の失敗は、form の欄に出さずに案内する', async () => {
    const { result, unmount } = renderHook(() => useWrite());
    const response = deferred<null>();
    const form = formWith('name');

    let pending: Promise<unknown> = Promise.resolve();
    act(() => {
      pending = result.current.write(() => response.promise, { failure, form });
    });
    unmount();
    await act(async () => {
      response.reject(duplicate('name'));
      await pending;
    });

    expect(form.errors).toEqual({});
    expect(notify.error).toHaveBeenCalledWith('同じ名前が既に登録されています');
  });
  describe('行き先', () => {
    // 応答を待つ間に利用者が遷移を始めたことは、instrumentation-client が呼ぶ記録の関数で起こす
    const respondAfter = async (
      options: WriteOptions<{ id: number }>,
      during: () => void,
      outcome: 'resolve' | 'reject' = 'resolve'
    ) => {
      const { result } = renderHook(() => useWrite());
      const response = deferred<{ id: number }>();
      let pending: Promise<unknown> = Promise.resolve();
      await act(async () => {
        pending = result.current.write(() => response.promise, options);
      });
      during();
      await act(async () => {
        if (outcome === 'resolve') response.resolve({ id: 7 });
        else response.reject({ response: { status: 404, data: {} } });
        await pending;
      });
      return result;
    };

    it.each([
      ['push', { push: '/list' }],
      ['replace', { replace: '/list' }],
    ] as const)('成功の後に successTo へ %s で移る', async (method, successTo) => {
      const result = await respondAfter({ failure, successTo }, () => {});

      expect(mockRouter[method]).toHaveBeenCalledWith('/list');
      expect(result.current.busy).toBe(false);
    });

    it('関数の successTo は結果を受け取り、null なら移らない', async () => {
      const successTo = jest.fn(({ id }: { id: number }) =>
        id === 7 ? { push: `/items/${id}` } : null
      );
      await respondAfter({ failure, successTo }, () => {});
      expect(successTo).toHaveBeenCalledWith({ id: 7 });
      expect(mockRouter.push).toHaveBeenCalledWith('/items/7');

      jest.clearAllMocks();
      const result = await respondAfter({ failure, successTo: () => null }, () => {});
      expect(mockRouter.push).not.toHaveBeenCalled();
      expect(mockRouter.replace).not.toHaveBeenCalled();
      expect(result.current.busy).toBe(false);
    });

    it('応答を待つ間に別のパスへの遷移が始まったら移らず、反映は呼び、busy を残して次を送らない', async () => {
      const onSuccess = jest.fn();
      const result = await respondAfter({ failure, successTo: { push: '/list' }, onSuccess }, () =>
        recordTransitionStart('/dashboard')
      );

      expect(mockRouter.push).not.toHaveBeenCalled();
      expect(onSuccess).toHaveBeenCalledWith({ id: 7 });
      expect(result.current.busy).toBe(true);
      const send = jest.fn(async () => null);
      let second;
      await act(async () => {
        second = await result.current.write(send, { failure });
      });
      expect(second).toBe('refused');
      expect(send).not.toHaveBeenCalled();
    });

    it('遷移を譲った後は、onSuccess が返した promise が終わっても busy を残す', async () => {
      const result = await respondAfter(
        { failure, successTo: { push: '/list' }, onSuccess: () => Promise.resolve() },
        () => recordTransitionStart('/dashboard')
      );

      expect(mockRouter.push).not.toHaveBeenCalled();
      expect(result.current.busy).toBe(true);
    });

    it.each([
      ['onSuccess', 'resolve'],
      ['onFailure', 'reject'],
    ] as const)(
      '遷移を譲った後も、%s が返した promise の reject は呼び出し元へ返す',
      async (reflection, outcome) => {
        const broken = new Error('取り直しに失敗');
        const options: WriteOptions<{ id: number }> = {
          failure,
          successTo: { push: '/list' },
          failureTo: () => ({ push: '/list' }),
          [reflection]: () => Promise.reject(broken),
        };

        await expect(
          respondAfter(options, () => recordTransitionStart('/dashboard'), outcome)
        ).rejects.toBe(broken);
        expect(mockRouter.push).not.toHaveBeenCalled();
      }
    );

    it.each([
      ['クエリだけを変える遷移', () => recordTransitionStart('/?status=open')],
      [
        '別のパスへ移って元のパスへ戻る遷移',
        () => {
          recordTransitionStart('/dashboard');
          recordTransitionStart('http://localhost/');
        },
      ],
    ])('応答を待つ間の%sは離れた扱いにせず、successTo へ移る', async (_, during) => {
      const result = await respondAfter({ failure, successTo: { push: '/list' } }, during);

      expect(mockRouter.push).toHaveBeenCalledWith('/list');
      expect(result.current.busy).toBe(false);
    });

    it('失敗の後に failureTo がエラーから返した行き先へ移る', async () => {
      const failureTo = jest.fn(() => ({ push: '/auth/login' }));
      const result = await respondAfter({ failure, failureTo }, () => {}, 'reject');

      expect(failureTo).toHaveBeenCalledWith({ response: { status: 404, data: {} } });
      expect(mockRouter.push).toHaveBeenCalledWith('/auth/login');
      expect(result.current.busy).toBe(false);
    });

    it('失敗の応答を待つ間に別のパスへの遷移が始まったら移らず、onFailure は呼び、busy を残す', async () => {
      const onFailure = jest.fn();
      const result = await respondAfter(
        { failure, failureTo: () => ({ push: '/auth/login' }), onFailure },
        () => recordTransitionStart('/dashboard'),
        'reject'
      );

      expect(mockRouter.push).not.toHaveBeenCalled();
      expect(onFailure).toHaveBeenCalled();
      expect(result.current.busy).toBe(true);
    });

    it('行き先が無ければ、応答を待つ間に離れても busy を戻す', async () => {
      const result = await respondAfter({ failure, successTo: () => null }, () =>
        recordTransitionStart('/dashboard')
      );

      expect(result.current.busy).toBe(false);
    });
  });
});
