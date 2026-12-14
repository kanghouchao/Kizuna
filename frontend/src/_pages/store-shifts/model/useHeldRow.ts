'use client';

import { startTransition, useEffect, useState } from 'react';
import { isPreconditionFailed, type useVersionedWrite, type WriteFailure } from '@/shared/lib';
import { notify } from '@/shared/notify';

/** 一覧を取り直し、取り直した行を返す書き込み。版を送る相手は一覧の行。 */
export type RowWriter<R> = Pick<
  ReturnType<typeof useVersionedWrite<R[] | null>>,
  'busy' | 'conflict' | 'write' | 'reload'
>;

/** conflict: 版の競合で送信を止めた。gone: 行が一覧に無い（削除・取消・別の営業日へ訂正）。 */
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

  useEffect(() => {
    if (open) return;
    setLatest(null);
    setLoss(null);
  }, [open]);

  const row = latest ?? opened;

  const load = async () => {
    if (row === null) return;
    setLoading(true);
    try {
      const rows = await writer.reload();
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
      setLoading(false);
    }
  };

  return {
    row,
    loss,
    loading,
    load,
    /**
     * 書き込みの onFailure から返す。止めるのは版が古い 412 だけで、busy が戻るのと同じ描画で見せる。
     * 業務の 409（枠の重複等）は読み込んでも直らないので、入力も写しも残したまま競合だけを畳む。
     */
    reflectFailure: (error: unknown, kind: WriteFailure) => {
      if (kind === 'notFound') startTransition(() => setLoss('gone'));
      else if (kind === 'conflict' && isPreconditionFailed(error))
        startTransition(() => setLoss('conflict'));
      else if (kind === 'conflict') return writer.reload();
    },
    /** 閉じる前に呼ぶ。書き込みは頁と共有なので、競合を残すと頁の書き込みが黙って断られ続ける */
    leave: () => {
      if (writer.conflict) void writer.reload();
    },
  };
}
