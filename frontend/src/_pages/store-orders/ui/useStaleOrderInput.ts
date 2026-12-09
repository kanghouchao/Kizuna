'use client';

import { useState } from 'react';
import type { Order } from '@/entities/order';
import {
  isConflict,
  isPreconditionFailed,
  useVersionedWrite,
  type FieldErrorTarget,
  type KeyedResource,
} from '@/shared/lib';
import { notify } from '@/shared/notify';
import { INPUT_KEPT_MESSAGE, LATEST_LOADED_MESSAGE, STALE_MESSAGE } from './orderStaleMessages';
import { StaleOrderError } from './useOrderConfirmation';

type OrderWriter = Pick<ReturnType<typeof useVersionedWrite>, 'write'>;
type OrderReload = KeyedResource<Order>['reload'];

interface OrderWriteOptions<R> {
  success?: string;
  /** 412 以外の失敗の案内。サーバが対処の分かる文言を返すので、画面ごとの文言で受ける */
  failure: (error: unknown) => unknown;
  onSuccess?: (result: R) => unknown;
  /** 412 以外の失敗の反映 */
  onFailure?: (error: unknown) => unknown;
  form?: FieldErrorTarget;
}

/**
 * 受注の書き込み。版の食い違い（412）は操作者の読み込みを待ち（onStale）、業務の競合（409）は入力を残したまま
 * 取り直す（onReload）。412 の案内は onStale が持つので、failure / onFailure へは渡さない。
 * 振り分けは書き込みが戻った後に行う。反映の中は transition で、取り直しの読み込み表示が描かれない。
 */
export async function writeOrder<R>(
  writer: OrderWriter,
  send: () => Promise<R>,
  { failure, onFailure, ...options }: OrderWriteOptions<R>,
  { onStale, onReload }: { onStale: () => void; onReload: () => unknown }
): Promise<void> {
  // 欄にすべて出せた 409 では failure が呼ばれないので、onFailure でも受ける
  let cause: unknown;
  await writer.write(send, {
    ...options,
    failure: error => {
      cause = error;
      if (!isPreconditionFailed(error)) failure(error);
    },
    onFailure: error => {
      cause = error;
      if (!isPreconditionFailed(error)) return onFailure?.(error);
    },
  });
  if (isPreconditionFailed(cause)) onStale();
  else if (isConflict(cause)) await onReload();
}

/** 試算が版の食い違いで止まった後の始末。操作者がその場で選んだなら読み込み、そうでなければ入力を残して促す。 */
export async function settleStalePreview(
  error: unknown,
  { onStale, onLoadLatest }: { onStale: () => void; onLoadLatest: () => Promise<void> }
): Promise<void> {
  if (error instanceof StaleOrderError && error.reloadNow) await onLoadLatest();
  else onStale();
}

/**
 * 入力を持つ受注の画面の、版の食い違いと取り直し。次の播種で入力を残すかと、版が食い違ったかを対象ごとに持つ。
 * 対象を名乗らせるので、画面を作り直さずに別の受注へ移っても漏れない。播種の中で seeded を呼んで畳む。
 * announces が偽を返す受注（播き直さない終端など）では、取り直しの後の案内を出さない。
 */
export function useStaleOrderInput(
  scope: string,
  writer: OrderWriter & { reload: OrderReload },
  announces: (order: Order) => boolean = () => true
) {
  const [keepInputFor, setKeepInputFor] = useState<string | null>(null);
  const keepingInput = keepInputFor === scope;
  const [staleFor, setStaleFor] = useState<string | null>(null);

  // 取り直しを始める操作はここを通し、入力を残すか置き換えるかを決める。
  // 取得失敗の再試行は直前の決定を引き継ぐ（入力を残す取り直しの失敗で入力を失わない）
  const reloadOrder = (keep: boolean) => {
    setKeepInputFor(keep ? scope : null);
    return writer.reload();
  };
  const reloadAnnouncing = async (keep: boolean, message: string) => {
    const result = await reloadOrder(keep);
    if (result.status === 'success' && result.isCurrent() && announces(result.data)) {
      notify.success(message);
    }
    return result;
  };
  // 通知は消えるので、画面にも止めている理由を残す（押せなくなった操作のそばの案内）
  const markStale = () => {
    setStaleFor(scope);
    notify.warning(STALE_MESSAGE);
  };
  const loadLatest = async () => {
    await reloadAnnouncing(false, LATEST_LOADED_MESSAGE);
  };
  const reloadKeepingInput = () => reloadAnnouncing(true, INPUT_KEPT_MESSAGE);

  return {
    stale: staleFor === scope,
    keepingInput,
    keepInput: () => setKeepInputFor(scope),
    seeded: () => {
      setKeepInputFor(null);
      if (!keepingInput) setStaleFor(null);
    },
    reloadOrder,
    markStale,
    loadLatest,
    reloadKeepingInput,
    write: <R>(send: () => Promise<R>, options: OrderWriteOptions<R>) =>
      writeOrder(writer, send, options, { onStale: markStale, onReload: reloadKeepingInput }),
    settleStalePreview: (error: unknown) =>
      settleStalePreview(error, { onStale: markStale, onLoadLatest: loadLatest }),
  };
}
