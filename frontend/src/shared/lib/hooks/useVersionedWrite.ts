'use client';

import { useRef, useState } from 'react';
import {
  isConflict,
  isForbidden,
  isNotFound,
  isPreconditionFailed,
  type FieldErrorPeers,
  type FieldErrorTarget,
} from '../apiError';
import { announceFailure, useWrite, type Destination, type WriteOptions } from './useWrite';

/** 失敗の種類。画面は状態コードを自分で見分けず、これで案内と表示を選ぶ。 */
export type WriteFailure = 'conflict' | 'notFound' | 'forbidden' | 'failed';

/**
 * 書き込みの結末。表示（案内・ダイアログ・行の取り直し）は呼び出し側がこれで選ぶ。
 * refused は送らずに黙って返る。確認ダイアログのように押した時点で閉じる入口は、送らなかったことを
 * 呼び出し側が知らせる — 黙って捨てると、押した操作が消える。
 */
export type WriteOutcome = 'success' | WriteFailure | 'refused';

export interface VersionedWriteOptions<R, T = unknown> {
  /** 省くと成功の案内を出さない */
  success?: string;
  /** サーバが理由を返さなかったときの文言。関数を渡すとエラーと種類を受け取り、案内を任される。 */
  failure: string | ((error: unknown, kind: WriteFailure) => unknown);
  /** 成功応答の反映（setData・行の差し替え等）。遷移はしない。busy の残り方は useWrite に従う */
  onSuccess?: (result: R) => unknown;
  /**
   * 競合の標識・404 の取り直しの後に呼ぶ、失敗の反映。busy の残り方は useWrite に従う。
   * reloaded は 404 で取り直した結果で、他の種類では undefined。
   */
  onFailure?: (error: unknown, kind: WriteFailure, reloaded?: T) => unknown;
  /** useWrite と同じ。成功の後の行き先 */
  successTo?: WriteOptions<R>['successTo'];
  /** useWrite と同じ。失敗の後の行き先を、エラーと種類から選ぶ */
  failureTo?: (error: unknown, kind: WriteFailure) => Destination | null;
  /** useWrite と同じ。すべてを欄に出せた失敗は 'failed' で、競合を立てない。 */
  form?: FieldErrorTarget;
  /** useWrite と同じ。組で一つの誤りを出す欄の、組の他の欄 */
  fieldErrorPeers?: FieldErrorPeers;
}

const failureKind = (error: unknown): WriteFailure => {
  if (isPreconditionFailed(error) || isConflict(error)) return 'conflict';
  if (isNotFound(error)) return 'notFound';
  return isForbidden(error) ? 'forbidden' : 'failed';
};

/**
 * version を往復する書き込みのライフサイクル。412（If-Match の版が古い）と、版を本文で送るモジュールの
 * 409 は「表示中の対象が古いかもしれない」合図で、競合フラグを立て、取り直す（reload）まで次を送らない。
 * details をすべて form の欄に出せた 409（値の重複等）は対象が古い合図ではないので除く。404 は即座に取り直す。
 * useOperation の 409（受領内容の不一致）は確定した結果で取り直さない。別物として扱う。
 */
export function useVersionedWrite<T = void>(reloadTarget: () => T | Promise<T>) {
  const conflictRef = useRef(false);
  const latestReload = useRef(0);
  const base = useWrite();
  const [conflict, setConflict] = useState(false);

  const markConflict = (value: boolean) => {
    conflictRef.current = value;
    setConflict(value);
  };

  const write = async <R>(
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
    }: VersionedWriteOptions<R, T>
  ): Promise<WriteOutcome> => {
    if (conflictRef.current) return 'refused';
    // すべてを欄に出せた失敗では failure が呼ばれず、種類は failed のまま残る
    let failedAs: WriteFailure = 'failed';
    const outcome = await base.write(send, {
      success,
      failure: error => {
        failedAs = failureKind(error);
        announceFailure(
          typeof failure === 'function' ? cause => failure(cause, failedAs) : failure,
          error
        );
      },
      onSuccess,
      successTo,
      failureTo: failureTo && (error => failureTo(error, failedAs)),
      form,
      fieldErrorPeers,
      onFailure: error => {
        // 競合は busy が戻るのと同じ描画で見せる。先に見せると、押しても送信中として捨てられる案内が出る。
        // 反映は transition の中で呼ばれるので、ここで立てれば同じ描画になる
        if (failedAs === 'conflict') markConflict(true);
        const reflect = (reloaded?: T) => onFailure?.(error, failedAs, reloaded);
        if (failedAs !== 'notFound') return reflect();
        // 取り直しが終わるまで送信中のまま。終わる前に次を受けると古い版で送る
        return Promise.resolve(reloadTarget()).then(reflect);
      },
    });
    return outcome === 'failed' ? failedAs : outcome;
  };

  /**
   * 取り直してから競合を畳む。取り直しはすべてこれを通す。畳むのが先だと取得中に古い版で送れる。
   * 重なったときは最後に始めた取り直しの完了で畳む。先のものは無効化されて反映されず、終わる順も決まらない。
   */
  const reload = async (): Promise<T> => {
    const own = ++latestReload.current;
    try {
      return await reloadTarget();
    } finally {
      if (own === latestReload.current) markConflict(false);
    }
  };

  return { busy: base.busy, conflict, write, reload };
}
