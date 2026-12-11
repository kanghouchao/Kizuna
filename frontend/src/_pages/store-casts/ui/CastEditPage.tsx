'use client';

import { useState } from 'react';
import { useRouter, useParams } from 'next/navigation';
import { CastForm, type CastFormData } from '@/features/cast-form';
import { CastEnrollmentPanel } from './CastEnrollmentPanel';
import { CastUpdateRequest, castApi } from '@/entities/cast';
import { notify } from '@/shared/notify';
import {
  getApiErrorMessage,
  storePath,
  useResource,
  useVersionedWrite,
  type WriteFailure,
} from '@/shared/lib';
import { RegionError, Button, VersionConflictNotice } from '@/shared/ui';
import { useCurrentStoreId } from '@/entities/user';

type Entry = 'publication' | 'enrollment' | 'profile';

/** キャスト編集ページ */
export default function CastEditPage() {
  const storeId = useCurrentStoreId();
  const params = useParams();
  const id = params.id as string;
  const router = useRouter();
  const {
    data: cast,
    setData: setCast,
    isLoading,
    failure,
    reload: reloadCast,
  } = useResource(() => castApi.get(id), [id]);
  // 公開切替・在籍操作・保存はどれも在籍の版を送るので、一つの書き込みで競合を共有する
  const writer = useVersionedWrite(reloadCast);
  const locked = writer.busy || writer.conflict;
  // 競合の案内は押した操作のそばに出す
  const [pressed, setPressed] = useState<Entry | null>(null);
  const conflictNotice = (entry: Entry) =>
    writer.conflict &&
    pressed === entry && (
      <VersionConflictNotice busy={writer.busy} onLoad={() => void writer.reload()} />
    );
  const failWith =
    (fallback: string) =>
    (error: unknown, kind: WriteFailure): void => {
      if (kind === 'conflict')
        notify.warning(getApiErrorMessage(error, '他の操作で更新されたため保存できませんでした'));
      else notify.error(getApiErrorMessage(error, fallback));
    };
  const publication = cast?.publication_status;
  const changePublication = () => {
    if (!cast) return;
    setPressed('publication');
    return writer.write(
      () =>
        castApi.changePublication(
          id,
          publication === 'PUBLISHED' ? 'UNPUBLISHED' : 'PUBLISHED',
          cast.version
        ),
      {
        success: '公開状態を更新しました',
        failure: failWith('公開状態の更新に失敗しました'),
        onSuccess: result =>
          setCast(current =>
            current?.id === id
              ? {
                  ...current,
                  publication_status: result.publication_status,
                  version: result.version,
                }
              : current
          ),
      }
    );
  };

  const handleSubmit = (data: CastFormData) => {
    if (!cast) return;
    const requestData: CastUpdateRequest = {
      name: data.name,
      photo_url: data.photo_url,
      introduction: data.introduction,
      age: data.age ?? undefined,
      height: data.height ?? undefined,
      bust: data.bust ?? undefined,
      waist: data.waist ?? undefined,
      hip: data.hip ?? undefined,
      display_order: data.display_order ?? undefined,
      custom_fields: data.custom_fields,
    };
    setPressed('profile');
    return writer.write(() => castApi.update(id, requestData, cast.version), {
      success: 'キャスト情報を更新しました',
      failure: failWith('キャスト情報の更新に失敗しました'),
      onSuccess: () => router.push(storePath(storeId, '/casts')),
    });
  };

  if (isLoading) {
    return <div className="p-8 text-center text-muted-foreground">読み込み中...</div>;
  }

  // 取得できなかったこの頁自身が失敗を名乗るので、一覧へ送り返さない — 離脱すると説明責任が
  // 着地先へ移り、開いていた頁で再試行できなくなる。`!cast` は型の絞り込み — 中身の無い
  // 応答はフックが失敗へ倒すので、ここには失敗の姿として届く
  if (failure !== null || !cast) {
    return (
      <div className="space-y-6">
        <h1 className="text-2xl font-bold text-foreground">キャスト編集</h1>
        {failure === 'notFound' ? (
          // 404 は何度押しても取れない。再試行ではなく一覧への導線だけを出す
          <RegionError
            message="このキャストは見つかりませんでした"
            fallback={{ href: storePath(storeId, '/casts'), label: 'キャスト一覧へ' }}
          />
        ) : (
          <RegionError
            message="キャスト情報の取得に失敗しました"
            onRetry={() => void writer.reload()}
          />
        )}
      </div>
    );
  }

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold text-foreground">キャスト編集</h1>
        <p className="text-sm text-muted-foreground mt-1">「{cast.name}」の情報を編集します。</p>
      </div>
      <section aria-label="公開状態" className="space-y-3 rounded-xl border bg-card p-6">
        <h2 className="text-lg font-semibold">公開状態</h2>
        <p className="text-sm text-muted-foreground">
          公開中かつ在籍中の場合のみ、公開サイトに表示されます。在籍停止・退店では表示されません。
        </p>
        <div className="flex items-center gap-3">
          <span>公開状態: {publication === 'PUBLISHED' ? '公開' : '非公開'}</span>
          <Button
            type="button"
            variant="outline"
            disabled={locked}
            onClick={() => void changePublication()}
          >
            {publication === 'PUBLISHED' ? '非公開にする' : '公開する'}
          </Button>
        </div>
        {conflictNotice('publication')}
      </section>
      <CastEnrollmentPanel
        key={id}
        cast={cast}
        writer={writer}
        onPress={() => setPressed('enrollment')}
        conflictNotice={conflictNotice('enrollment')}
        onChanged={result => setCast(current => (current ? { ...current, ...result } : current))}
      />
      <CastForm
        initialData={{
          name: cast.name,
          photo_url: cast.photo_url || '',
          introduction: cast.introduction || '',
          age: cast.age ?? null,
          height: cast.height ?? null,
          bust: cast.bust ?? null,
          waist: cast.waist ?? null,
          hip: cast.hip ?? null,
          display_order: cast.display_order ?? 0,
        }}
        existingCustomFields={cast.custom_fields}
        onSubmit={handleSubmit}
        busy={writer.busy}
        locked={writer.conflict}
      />
      {conflictNotice('profile')}
    </div>
  );
}
