'use client';

import { useSyncExternalStore } from 'react';
// 桶（@/shared/api）経由だと client.ts が @/shared/lib を読み、初期化の循環になる
import { getSessionUserId } from '@/shared/api/session';
import { ClientDataError } from '../apiError';
import { hasMemoryOperations, type OperationStore, type SavedOperation } from '../operation-store';
import { createUuid } from '../uuid';
import { announceFailure, useWrite, type WriteOptions } from './useWrite';

export interface PendingOperation<P> extends SavedOperation<P> {
  phase: 'submitting' | 'unknown';
}
interface Snapshot {
  pending: PendingOperation<unknown> | null;
  unreadable: boolean;
}
// replay は保持した内容を送るので、応答の誤りを今のフォームの欄に出すと別の値を指す。form は受けない
type OperationOptions<R> = Omit<WriteOptions<R>, 'form'>;
/** 操作の内容と重複排除のキーは別の引数で渡す。内容の型はキーを持たず、再送で内容とキーを変えない。 */
export type SendOperation<P, R> = (
  payload: P,
  key: string,
  config: { headers: { 'X-Store-ID': string } }
) => Promise<R>;

const NONE: Snapshot = { pending: null, unreadable: false };
const inFlight = new Set<string>();
const snapshots = new Map<string, Snapshot>();
const revisions = new Map<string, number>();
const listeners = new Set<() => void>();
const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
};
const preventUnload = (event: BeforeUnloadEvent) => {
  event.preventDefault();
  event.returnValue = '';
};

/**
 * 本人（このタブのトークンの利用者 ID）と、画面が表示している店舗。電子メールは再利用されうるので本人は ID で
 * 表す。店舗は画面の URL が名指す店舗。
 */
function slotOf(name: string, storeId: string | null | undefined) {
  if (typeof window === 'undefined') return null;
  const user = getSessionUserId();
  return user !== undefined && storeId ? JSON.stringify([name, user, storeId]) : null;
}
function read(slot: string, store: OperationStore): Snapshot {
  let snapshot = snapshots.get(slot);
  if (!snapshot) {
    try {
      const saved = store.read(slot);
      snapshot = {
        pending: saved && { ...saved, phase: inFlight.has(slot) ? 'submitting' : 'unknown' },
        unreadable: false,
      };
    } catch {
      snapshot = { pending: null, unreadable: true };
    }
    snapshots.set(slot, snapshot);
  }
  return snapshot;
}
function changed(slot: string) {
  snapshots.delete(slot);
  revisions.set(slot, (revisions.get(slot) ?? 0) + 1);
  window.removeEventListener('beforeunload', preventUnload);
  if (inFlight.size || hasMemoryOperations())
    window.addEventListener('beforeunload', preventUnload);
  listeners.forEach(listener => listener());
}

// 業務拒否と版の食い違い（412）は受領の照会の後に起きるので、初回でも再送でも初回の不成立を確定する。
// If-Match の欠落（428）は要求そのものの不備で、同じ内容の初回も成立していない。
// 認可拒否は照会の前に起きるので、初回が成立したかについて何も語らない（初回送信でだけ忘れてよい）。
// ロック待ちの打ち切り（423）は何も確定しないので、同じキーで送り直すまで忘れない。
const rejected = [400, 404, 409, 412, 422, 428];
const unauthorized = [401, 403];

async function execute<P, R>(
  name: string,
  storeId: string | null | undefined,
  slot: string | null,
  store: OperationStore,
  send: SendOperation<P, R>,
  created?: { payload: P }
): Promise<{ value: R } | null> {
  if (!slot || inFlight.has(slot)) return null;
  const existing = store.read(slot) as SavedOperation<P> | null;
  const replay = !created;
  if (replay ? !existing : existing) return null;
  // 起こした後に本人か画面の店舗が変わったら、送らずに止める。
  if (slotOf(name, storeId) !== slot)
    throw new ClientDataError(
      'ログイン中のアカウントか店舗が変わりました。画面を開き直してください。'
    );
  // 再送は保持した内容とキーをそのまま送る。内容を変えた送信は再送ではない。
  const saved = existing ?? { key: createUuid(), payload: created!.payload };
  // 保存できなければ送らない。応答を失っても同じキー・同じ内容で回復できる状態でだけ送る。
  store.write(slot, saved);
  inFlight.add(slot);
  changed(slot);
  try {
    const value = await send(saved.payload, saved.key, { headers: { 'X-Store-ID': storeId! } });
    store.remove(slot);
    return { value };
  } catch (error) {
    const status = (error as { response?: { status?: number } } | null)?.response?.status;
    if (
      status !== undefined &&
      (rejected.includes(status) || (!replay && unauthorized.includes(status)))
    )
      store.remove(slot);
    throw error;
  } finally {
    inFlight.delete(slot);
    changed(slot);
  }
}

/**
 * 応答を失いうる書き込みを一つの操作として扱う。キーは操作を起こしたときに一度だけ採番し、結果不明の操作は
 * 同じ本人・同じ店舗の作用域で、保持した内容のまま再送するまで忘れない（GLOSSARY「操作の受領」）。
 * 案内・反映・遷移は useWrite と同じ。送らなかった呼び出し（送信中・結果不明・保持なし・本人か店舗が未確定）は
 * refused で、案内も反映も遷移もしない。
 */
export function useOperation<P, R>(
  name: string,
  {
    storeId,
    store,
    send,
  }: { storeId: string | null | undefined; store: OperationStore; send: SendOperation<P, R> }
) {
  const slot = slotOf(name, storeId);
  const snapshot = useSyncExternalStore(
    subscribe,
    () => (slot ? read(slot, store) : NONE),
    () => NONE
  );
  const base = useWrite();

  const run = async (
    created: { payload: P } | undefined,
    { success, failure, onSuccess, onFailure, successTo, failureTo }: OperationOptions<R>
  ): Promise<'success' | 'failed' | 'refused'> => {
    // execute が送らなかったことは失敗として受けて黙らせる。成功として受けると成功の案内が出る
    let refused = false;
    const outcome = await base.write(
      async () => {
        const done = await execute(name, storeId, slot, store, send, created);
        if (done) return done.value;
        refused = true;
        throw new Error('refused');
      },
      {
        success,
        failure: error => {
          if (!refused) announceFailure(failure, error);
        },
        onSuccess,
        onFailure: onFailure && (error => (refused ? undefined : onFailure(error))),
        successTo,
        failureTo: failureTo && (error => (refused ? null : failureTo(error))),
      }
    );
    return refused ? 'refused' : outcome;
  };

  return {
    /** 本人と店舗が確定している。確定するまで操作は起こせない。 */
    ready: slot !== null,
    pending: snapshot.pending as PendingOperation<P> | null,
    unreadable: snapshot.unreadable,
    /**
     * 反映が終わるまで、または同じ操作を別の箇所が送っている間は true。
     * 結果不明の間（pending が残る間）は含まないので、新しい操作の入口は pending と併せて塞ぐ。
     */
    busy: base.busy || snapshot.pending?.phase === 'submitting',
    start: (payload: P, options: OperationOptions<R>) => run({ payload }, options),
    replay: (options: OperationOptions<R>) => run(undefined, options),
  };
}

/** 操作の状態が変わるたびに増える。操作を起こさない画面が、操作の後に読み直すために使う。 */
export function useOperationRevision(name: string, storeId: string | null | undefined) {
  const slot = slotOf(name, storeId);
  return useSyncExternalStore(
    subscribe,
    () => (slot ? (revisions.get(slot) ?? 0) : 0),
    () => 0
  );
}
