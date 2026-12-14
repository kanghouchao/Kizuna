'use client';

import { startTransition, useId, useState } from 'react';
import { notify } from '@/shared/notify';
import { StoreProfileUpdateRequest, storeProfileApi } from '@/entities/store-profile';
import { useStoreContext } from '@/entities/user';
import { useResource, useVersionedWrite } from '@/shared/lib';
import { Badge, Button, ConfirmDialog, RegionError, VersionConflictNotice } from '@/shared/ui';
import { StoreProfileForm } from './StoreProfileForm';

/** 現在店舗の稼働状態。準備中の店舗だけ稼働中へ移す操作を持つ（逆向きの操作は無い）。 */
function StoreActivationSection() {
  const headingId = useId();
  const { currentStore, loadFailed, reload } = useStoreContext();
  const [confirming, setConfirming] = useState(false);
  // 送る版は店舗コンテキストが持つ現在店舗の版。取り直しは新しい版が届いてから終わる
  const writer = useVersionedWrite(reload);
  // 成立した稼働と 412 の版は使い切り。取り直しの失敗では店舗コンテキストが直前の一覧を残すので、
  // 新しい版が届くまで止めておかないと、古い版の 412 や成立済みの稼働を送り直せてしまう
  const [spentVersion, setSpentVersion] = useState<number | null>(null);
  const stale = currentStore !== undefined && currentStore.version === spentVersion;
  const status = currentStore?.status;

  const activate = async () => {
    if (!currentStore) return;
    const version = currentStore.version;
    const outcome = await writer.write(
      async () => {
        await storeProfileApi.activate(version);
        // 稼働状態は店舗コンテキストが持つ授権店舗一覧の値で、他の画面も読む。画面を離れた後でも
        // 取り直し、稼働中が届いてボタンが消えるまで送信中のままにして、成立した操作を送り直させない
        await reload();
      },
      {
        success: '店舗を稼働中にしました',
        failure: '稼働状態の変更に失敗しました',
        onSuccess: () => setSpentVersion(version),
        onFailure: (_error, kind) => {
          if (kind === 'conflict') startTransition(() => setSpentVersion(version));
        },
      }
    );
    // 412 は表示中の店舗の版が古い合図。失う入力が無いのでその場で取り直し、新しい版で押し直せる
    if (outcome === 'conflict') await writer.reload();
  };

  return (
    <section
      aria-labelledby={headingId}
      className="mb-8 bg-card text-card-foreground p-8 rounded-xl shadow-sm border"
    >
      <h2
        id={headingId}
        className="text-lg font-semibold text-foreground mb-4 border-l-4 border-primary pl-3"
      >
        稼働状態
      </h2>
      <div className="flex items-center gap-4">
        {/* 準備中は素の outline、稼働中は肯定側の tint（DESIGN.md のステータスピル） */}
        {status === 'PREPARING' && <Badge variant="outline">準備中</Badge>}
        {status === 'ACTIVE' && (
          <Badge variant="outline" className="border-transparent bg-success/10 text-success-strong">
            稼働中
          </Badge>
        )}
        {status === 'PREPARING' && (
          <Button
            type="button"
            onClick={() => setConfirming(true)}
            disabled={writer.busy || writer.conflict || stale}
          >
            稼働中にする
          </Button>
        )}
      </div>
      {loadFailed && (
        <RegionError
          message="店舗の稼働状態の取得に失敗しました"
          onRetry={() => void writer.reload()}
          className="mt-4"
        />
      )}
      <ConfirmDialog
        open={confirming}
        title="店舗を稼働中にしますか？"
        description="稼働中にした店舗は準備中へ戻せません。"
        confirmLabel="稼働中にする"
        onConfirm={() => void activate()}
        onClose={() => setConfirming(false)}
      />
    </section>
  );
}

export default function StoreProfilePage() {
  const {
    data: config,
    setData: setConfig,
    isLoading,
    failure,
    reload: loadConfig,
  } = useResource(() => storeProfileApi.get());
  // 稼働の版（店舗）とは別の資源なので書き込みも別に持つ。次の保存は応答で差し替えた版を送る
  const writer = useVersionedWrite(loadConfig);

  const handleSubmit = async (data: StoreProfileUpdateRequest) => {
    if (!config) return;
    await writer.write(() => storeProfileApi.update(data, config.version), {
      success: '設定を保存しました',
      failure: (_error, kind) =>
        kind === 'conflict'
          ? notify.warning(
              '他の操作で更新されたため保存できませんでした。入力中の内容は画面に残しています'
            )
          : notify.error('設定の保存に失敗しました'),
      onSuccess: setConfig,
    });
  };

  if (isLoading) {
    return (
      <div className="flex items-center justify-center min-h-100">
        <div className="text-muted-foreground">読み込み中...</div>
      </div>
    );
  }

  // 取れなかった設定でフォームを描くと、保存がその古い値を本当にしてしまう。出口の無い
  // 赤字ではなく、頁自身が失敗を名乗って再試行を持つ。`!config` は型の絞り込み — 中身の
  // 無い応答はフックが失敗へ倒すので、ここには失敗の姿として届く
  if (failure !== null || !config) {
    return (
      <div className="space-y-6">
        <h1 className="text-2xl font-bold text-foreground">店舗情報</h1>
        <RegionError message="店舗情報の取得に失敗しました" onRetry={() => void writer.reload()} />
      </div>
    );
  }

  return (
    <div>
      <div className="mb-8">
        <h1 className="text-2xl font-bold text-foreground">店舗情報</h1>
        <p className="text-sm text-muted-foreground mt-1">店舗サイトの外観をカスタマイズします。</p>
      </div>
      <StoreActivationSection />
      <StoreProfileForm
        initialData={config}
        onSubmit={handleSubmit}
        busy={writer.busy}
        locked={writer.conflict}
      />
      {writer.conflict && (
        <VersionConflictNotice
          className="mt-6"
          busy={writer.busy}
          onLoad={() => void writer.reload()}
        />
      )}
    </div>
  );
}
