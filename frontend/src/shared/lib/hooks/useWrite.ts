'use client';

import { useRouter } from 'next/navigation';
import { startTransition, useEffect, useRef, useState } from 'react';
import { notify } from '@/shared/notify';
import {
  applyFieldErrors,
  captureFieldValues,
  getApiErrorMessage,
  type FieldErrorPeers,
  type FieldErrorTarget,
} from '../apiError';
import { leftSince, markTransitions, type TransitionMark } from './router-transitions';

/** 書き込みの後の遷移。replace は今の画面を履歴に残さない */
export type Destination = { push: string } | { replace: string };

export interface WriteOptions<R> {
  /** 省くと成功の案内を出さない */
  success?: string;
  /** サーバが理由を返さなかったときの文言。関数を渡すとエラーを受け取り、案内を任される。 */
  failure: string | ((error: unknown) => unknown);
  /** 成功応答の反映（取り直し・setData 等）。遷移はしない。promise を返したら、その完了まで busy が残る。 */
  onSuccess?: (result: R) => unknown;
  /** 失敗の後の反映（取り直し等）。遷移はしない。promise を返したら、その完了まで busy が残る。 */
  onFailure?: (error: unknown) => unknown;
  /** 成功の後の行き先。関数は結果から選び、null は移らない。送った後に利用者が別のパスへ移り始めていたら譲る */
  successTo?: Destination | ((result: R) => Destination | null);
  /** 失敗の後の行き先。null は移らない */
  failureTo?: (error: unknown) => Destination | null;
  /**
   * 渡すと、応答の details が名指した欄に誤りを出す。すべてを欄に出せたら failure の案内は出さない。
   * 応答を待つ間に値を書き換えた欄には出さない。
   */
  form?: FieldErrorTarget;
  fieldErrorPeers?: FieldErrorPeers;
}

/** 失敗の案内。文言ならサーバが返した理由を優先してエラーの案内を出し、関数なら案内を任せる。 */
export function announceFailure(failure: string | ((error: unknown) => unknown), error: unknown) {
  if (typeof failure === 'function') failure(error);
  else notify.error(getApiErrorMessage(error, failure));
}

const isThenable = (value: unknown): value is PromiseLike<unknown> =>
  typeof (value as PromiseLike<unknown> | null)?.then === 'function';

/**
 * 書き込みのライフサイクル。busy は応答で戻さず、行き先（successTo / failureTo）への遷移の反映、
 * または反映が返した promise の完了まで残す。応答の時点で戻すと、画面が外れるまでの間に同じ要求をもう一度送れる。
 * 遷移はフックだけが始め、送った後に利用者が別のパスへ移り始めていたら譲る。後の遷移が利用者の遷移を上書きする。
 * 案内は画面が外れた後も出すが、反映と遷移はしない。
 */
export function useWrite() {
  // busy は次の描画まで変わらず、同じフレームの二度目の呼び出しを止められないため、ref でも持つ
  const inFlight = useRef(false);
  const mounted = useRef(false);
  // 遷移を譲った後は、画面が外れるまで次の書き込みを受けない
  const yielded = useRef(false);
  const router = useRouter();
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  /**
   * 反映は同期の transition の中で呼び、返した promise は transition の外で待つ。React は進行中の非同期
   * transition が終わるまで他の transition を描かないので、中で待つとルータの遷移が完了まで止まる。
   * 遷移と busy を戻す更新は反映と同じ transition に入れ、同じ描画で戻す。遷移を譲ったら busy と inFlight は
   * 画面が外れるまで戻さない。戻すと、移動先の読み込みの間に同じ要求をもう一度送れる。
   */
  const settle = async (
    sentAt: TransitionMark,
    reflection: (() => unknown) | undefined,
    destinationOf: () => Destination | null | undefined
  ) => {
    if (!mounted.current) return;
    const destination = destinationOf();
    const yields = !!destination && leftSince(sentAt);
    if (yields) yielded.current = true;
    let returned: unknown;
    let thrown: { error: unknown } | undefined;
    startTransition(() => {
      // transition の中から投げると React が大域のエラーとして報告する。外へ運んで投げ直す
      try {
        returned = reflection?.();
      } catch (error) {
        thrown = { error };
        return;
      }
      if (destination && !yields) {
        if ('push' in destination) router.push(destination.push);
        else router.replace(destination.replace);
      }
      if (!yields && !isThenable(returned)) setBusy(false);
    });
    if (thrown) throw thrown.error;
    if (!isThenable(returned)) return;
    // 譲るのは遷移だけで、反映の完了と失敗は待って呼び出し元へ返す
    await returned;
    if (!yields) startTransition(() => setBusy(false));
  };

  const run = async <R>(
    send: () => Promise<R>,
    {
      success,
      failure,
      onSuccess,
      onFailure,
      successTo,
      failureTo,
      form,
      fieldErrorPeers,
    }: WriteOptions<R>
  ): Promise<'success' | 'failed'> => {
    const sent = form && captureFieldValues(form);
    const sentAt = markTransitions();
    let result: R;
    try {
      result = await send();
    } catch (error) {
      // 外れた画面の欄は誰にも見えないので、欄に出さずに案内する
      if (!(form && mounted.current && applyFieldErrors(error, form, sent, fieldErrorPeers)))
        announceFailure(failure, error);
      await settle(sentAt, onFailure && (() => onFailure(error)), () => failureTo?.(error));
      return 'failed';
    }
    // 反映は catch の外で行う。反映側の例外を書き込みの失敗として報告しない（サーバでは確定している）
    if (success) notify.success(success);
    await settle(sentAt, onSuccess && (() => onSuccess(result)), () =>
      typeof successTo === 'function' ? successTo(result) : successTo
    );
    return 'success';
  };

  /**
   * 送信中の呼び出しは送らずに refused を返す。反映側の例外は返す promise の reject で伝える。
   */
  const write = <R>(
    send: () => Promise<R>,
    options: WriteOptions<R>
  ): Promise<'success' | 'failed' | 'refused'> => {
    if (inFlight.current) return Promise.resolve('refused');
    inFlight.current = true;
    setBusy(true);
    return run(send, options)
      .catch(error => {
        // 案内や反映が投げると busy を戻す更新まで届かない。送信中のまま残さない
        if (!yielded.current) setBusy(false);
        throw error;
      })
      .finally(() => {
        if (!yielded.current) inFlight.current = false;
      });
  };

  return { busy, write };
}
