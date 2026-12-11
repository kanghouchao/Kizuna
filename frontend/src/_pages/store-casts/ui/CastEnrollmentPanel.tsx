'use client';

import { type ReactNode, useState } from 'react';
import {
  CastEnrollmentStatus,
  CastEnrollmentStatusResponse,
  CastResponse,
  castApi,
} from '@/entities/cast';
import { getApiErrorMessage, useListPage, type useVersionedWrite } from '@/shared/lib';
import { Button, ConfirmDialog, Pager, RegionError } from '@/shared/ui';
import { notify } from '@/shared/notify';

const statusLabels: Record<CastEnrollmentStatus, string> = {
  ENROLLED: '在籍中',
  SUSPENDED: '在籍停止',
  WITHDRAWN: '退店',
};

/** 在籍の状態操作と履歴。書き込みは編集画面と同じ在籍の版を送るので、版の競合は画面全体で一つの書き込みが受け持つ。 */
export function CastEnrollmentPanel({
  cast,
  writer,
  onPress,
  conflictNotice,
  onChanged,
}: {
  cast: CastResponse;
  writer: Pick<ReturnType<typeof useVersionedWrite>, 'busy' | 'conflict' | 'write'>;
  /** 押した操作の場所を画面に知らせる。競合の案内はそこに出る */
  onPress: () => void;
  conflictNotice: ReactNode;
  onChanged: (result: CastEnrollmentStatusResponse) => void;
}) {
  const { status, ended_at: endedAt } = cast;
  const locked = writer.busy || writer.conflict;
  const [confirming, setConfirming] = useState(false);
  const history = useListPage(page => castApi.statusHistories(cast.id!, page));
  const snapshots = useListPage(page => castApi.snapshots(cast.id!, page));

  function change(action: 'suspend' | 'resume' | 'withdraw') {
    const castId = cast.id;
    if (!castId) return;
    onPress();
    return writer.write(() => castApi[action](castId, cast.version), {
      success: '在籍状態を更新しました',
      failure: (error, kind) => {
        if (kind === 'conflict')
          notify.warning(
            getApiErrorMessage(error, '他の操作で更新されたため在籍状態を変えられませんでした')
          );
        else notify.error(getApiErrorMessage(error, '在籍状態の更新に失敗しました'));
      },
      onSuccess: result => {
        void history.reload();
        onChanged(result);
      },
    });
  }

  return (
    <div className="space-y-6">
      <section aria-label="在籍操作" className="space-y-3 rounded-xl border bg-card p-6">
        <h2 className="text-lg font-semibold">在籍</h2>
        <p>在籍状態: {status ? statusLabels[status] : '不明'}</p>
        <p>入店日: {cast.started_on ?? '-'}</p>
        {endedAt && <p>退店日時: {new Date(endedAt).toLocaleString('ja-JP')}</p>}
        <div className="flex gap-3">
          {status === 'ENROLLED' && (
            <Button
              type="button"
              variant="outline"
              disabled={locked}
              onClick={() => void change('suspend')}
            >
              停止する
            </Button>
          )}
          {status === 'SUSPENDED' && (
            <Button
              type="button"
              variant="outline"
              disabled={locked}
              onClick={() => void change('resume')}
            >
              再開する
            </Button>
          )}
          {status && status !== 'WITHDRAWN' && (
            <Button
              type="button"
              variant="destructive"
              disabled={locked}
              onClick={() => setConfirming(true)}
            >
              退店する
            </Button>
          )}
        </div>
        {conflictNotice}
      </section>
      <section aria-label="在籍履歴" className="space-y-3 rounded-xl border bg-card p-6">
        <details className="space-y-3">
          <summary className="cursor-pointer rounded-sm text-lg font-semibold focus-visible:outline-2 focus-visible:outline-ring">
            <h2 className="inline">在籍履歴</h2>
          </summary>
          {history.failed ? (
            <RegionError
              message="在籍履歴の取得に失敗しました"
              onRetry={() => void history.reload()}
            />
          ) : (
            <>
              {!history.isLoading && history.rows.length === 0 && (
                <p className="text-muted-foreground">在籍履歴はありません</p>
              )}
              <ul className="space-y-2">
                {history.rows.map(row => (
                  <li key={row.id} className="rounded-md border p-3">
                    <p>
                      {row.previous_status
                        ? `${statusLabels[row.previous_status]} → ${statusLabels[row.new_status]}`
                        : `入店（${statusLabels[row.new_status]}）`}
                    </p>
                    <p className="text-sm text-muted-foreground">
                      {new Date(row.recorded_at).toLocaleString('ja-JP')} · 実行者 ID:{' '}
                      {row.actor_id}
                    </p>
                  </li>
                ))}
              </ul>
              {history.isLoading && <p role="status">読み込み中...</p>}
              <Pager
                page={history.page}
                pageCount={history.pageCount}
                total={history.total}
                rowCount={history.rows.length}
                disabled={history.isLoading}
                onPageChange={page => void history.onPageChange(page)}
              />
            </>
          )}
        </details>
      </section>
      <section aria-label="内部情報の編集履歴" className="space-y-3 rounded-xl border bg-card p-6">
        <details className="space-y-3">
          <summary className="cursor-pointer rounded-sm text-lg font-semibold focus-visible:outline-2 focus-visible:outline-ring">
            <h2 className="inline">内部情報の編集履歴</h2>
          </summary>
          <p className="text-sm text-muted-foreground">各変更の直前の値を表示します。</p>
          {snapshots.failed ? (
            <RegionError
              message="内部情報履歴の取得に失敗しました"
              onRetry={() => void snapshots.reload()}
            />
          ) : (
            <>
              {!snapshots.isLoading && snapshots.rows.length === 0 && (
                <p className="text-muted-foreground">内部情報の編集履歴はありません</p>
              )}
              <ul className="space-y-2">
                {snapshots.rows.map(row => (
                  <li key={row.id} className="rounded-md border p-3">
                    <p className="text-sm text-muted-foreground">
                      {new Date(row.recorded_at).toLocaleString('ja-JP')} · 実行者 ID:{' '}
                      {row.actor_id}
                    </p>
                    {Object.keys(row.custom_fields).length === 0 ? (
                      <p>未入力</p>
                    ) : (
                      <dl>
                        {Object.entries(row.custom_fields).map(([key, value]) => (
                          <div key={key} className="grid grid-cols-2 gap-3">
                            <dt className="break-all">{key}</dt>
                            <dd className="whitespace-pre-wrap break-all">{value ?? '未入力'}</dd>
                          </div>
                        ))}
                      </dl>
                    )}
                  </li>
                ))}
              </ul>
              {snapshots.isLoading && <p role="status">読み込み中...</p>}
              <Pager
                page={snapshots.page}
                pageCount={snapshots.pageCount}
                total={snapshots.total}
                rowCount={snapshots.rows.length}
                disabled={snapshots.isLoading}
                onPageChange={page => void snapshots.onPageChange(page)}
              />
            </>
          )}
        </details>
      </section>
      <ConfirmDialog
        open={confirming}
        title="退店しますか？"
        description="退店は元に戻せません。再入店には新しい在籍と招待が必要です。"
        confirmLabel="退店する"
        onConfirm={() => void change('withdraw')}
        onClose={() => setConfirming(false)}
      />
    </div>
  );
}
