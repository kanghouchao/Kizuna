'use client';

import { startTransition, useEffect, useRef, useState } from 'react';
import { notify } from '@/shared/notify';
import { isPreconditionFailed } from '../apiError';
import type { useVersionedWrite, VersionedWriteOptions } from './useVersionedWrite';

/** 一覧を取り直し、取り直した行を返す書き込み。版を送る相手は一覧の行。 */
export type RowWriter<R> = Pick<
  ReturnType<typeof useVersionedWrite<R[] | null>>,
  'busy' | 'conflict' | 'write' | 'reload'
>;

/** conflict: 版の競合で送信を止めた。gone: 行が一覧に無い（削除・取消・別の営業日へ訂正等）。 */
export type HeldRowLoss = 'conflict' | 'gone' | null;

/**
 * ダイアログが欄の値と送る版を取る行。開いた時点の行を持ち続け、一覧が裏で取り直されても変えない。
 * 差し替えるのは利用者が最新の内容を読み込んだときだけ — 見ていない内容へ版だけが進むと、
 * 他人の変更を 412 なしで上書きする。
 */
export function useHeldRow<R extends { id?: string }>(
  open: boolean,
  opened: R | null,
  writer: RowWriter<R>
) {
  const [latest, setLatest] = useState<R | null>(null);
  const [loss, setLoss] = useState<HeldRowLoss>(null);
  const [loading, setLoading] = useState(false);
  // 開き直し・宛先の替わりで進む番号。前の回に始めた読み込みの結果は、届いても捨てる
  const opening = useRef(0);
  const openedId = opened?.id;

  useEffect(() => {
    opening.current += 1;
    setLatest(null);
    setLoss(null);
    setLoading(false);
  }, [open, openedId]);

  // 別の行の写しは持たない。読み込みが後から届いても、開いた行と id が違えば使われない
  const row =
    latest !== null && opened !== null && openedId !== undefined && latest.id === openedId
      ? latest
      : opened;

  const load = async () => {
    if (row === null) return;
    const own = opening.current;
    setLoading(true);
    try {
      const rows = await writer.reload();
      if (own !== opening.current) return;
      // 読めなかったときは止めたまま残し、もう一度読み込ませる
      if (rows === null) {
        notify.error('最新の内容を読み込めませんでした。もう一度お試しください');
        return;
      }
      const fresh = rows.find(r => r.id === row.id);
      if (fresh === undefined) return setLoss('gone');
      setLatest(fresh);
      setLoss(null);
    } finally {
      if (own === opening.current) setLoading(false);
    }
  };

  return {
    row,
    loss,
    loading,
    load,
    /**
     * 開いた行の書き込み。止めるのは版が古い 412 だけで、busy が戻るのと同じ描画で見せる。業務の 409（枠の
     * 重複等）は読み込んでも直らないので、入力も写しも残し、write が返った後の取り直しで競合だけを畳む。
     * 404 は付け替え先が無いこと等もあるので、取り直した一覧に行が無いときだけ gone にする。
     */
    write: async <S>(
      send: () => Promise<S>,
      options: Omit<VersionedWriteOptions<S, R[] | null>, 'onFailure'>
    ) => {
      const sent = row;
      let businessConflict = false;
      const outcome = await writer.write(send, {
        ...options,
        onFailure: (error, kind, reloaded) => {
          if (kind === 'conflict' && isPreconditionFailed(error))
            startTransition(() => setLoss('conflict'));
          else if (kind === 'conflict') businessConflict = true;
          else if (kind === 'notFound' && reloaded && !reloaded.some(r => r.id === sent?.id))
            startTransition(() => setLoss('gone'));
        },
      });
      if (businessConflict) await writer.reload();
      return outcome;
    },
    /**
     * 閉じる前に呼ぶ。書き込みは頁と共有なので、競合を残すと頁の書き込みが黙って断られ続ける。
     * 呼ぶ側は送信中に閉じさせない。閉じた後に競合が返ると、案内の無いまま頁の書き込みが止まる。
     */
    leave: () => {
      if (writer.conflict) void writer.reload();
    },
  };
}
