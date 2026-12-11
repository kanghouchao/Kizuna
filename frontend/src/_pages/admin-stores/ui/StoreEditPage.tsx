'use client';

import { useForm } from 'react-hook-form';
import { useParams, useRouter } from 'next/navigation';
import { Store, UpdateStoreRequest, adminStoreApi, storeShortNameError } from '@/entities/store';
import { useStoreContext } from '@/entities/user';
import { useResource, useVersionedWrite } from '@/shared/lib';
import {
  Button,
  Card,
  CardContent,
  Form,
  FormControl,
  FormDescription,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  Input,
  RegionError,
  VersionConflictNotice,
} from '@/shared/ui';

export default function EditStorePage() {
  const id = useParams<{ id: string }>()?.id;
  const {
    data: store,
    isLoading: loading,
    failure,
    reload: reloadStore,
  } = useResource(id ? () => adminStoreApi.getById(id) : null, [id]);
  // id を持たない URL で開かれた＝指せる店舗が無い。取りに行けないので再試行も置けない
  const loadFailure = id ? failure : 'notFound';
  // 欄は取り直しの読み込み中に外れるので、書き込みの状態（競合の標識）は頁が持つ
  const writer = useVersionedWrite(reloadStore);

  if (loading) {
    return <div className="p-8 text-center text-muted-foreground">読み込み中...</div>;
  }

  // 取得できなかったこの頁自身が失敗を名乗るので、一覧へは送り返さない
  if (loadFailure !== null) {
    return (
      <div className="space-y-6">
        <h1 className="text-2xl font-bold text-foreground">店舗編集</h1>
        {loadFailure === 'notFound' ? (
          // 404 は何度押しても取れない。再試行ではなく一覧への導線だけを出す
          <RegionError
            message="この店舗は見つかりませんでした"
            fallback={{ href: '/admin/stores', label: '店舗一覧へ' }}
          />
        ) : (
          <RegionError
            message="店舗情報の取得に失敗しました"
            onRetry={() => void writer.reload()}
          />
        )}
      </div>
    );
  }

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold text-foreground">店舗編集</h1>
        <p className="text-sm text-muted-foreground mt-1">
          店舗の基本情報を編集します。ドメインは現在変更できません。
        </p>
      </div>

      <Card>
        <CardContent>
          {/* 欄は届いた店舗を初期値にして立てる。別の店舗が届いたら key で立て直す */}
          {store && <StoreEditForm key={store.id} store={store} writer={writer} />}
          {writer.conflict && (
            <VersionConflictNotice
              className="mt-6"
              busy={writer.busy}
              onLoad={() => void writer.reload()}
            />
          )}
        </CardContent>
      </Card>
    </div>
  );
}

function StoreEditForm({
  store,
  writer,
}: {
  store: Store;
  writer: ReturnType<typeof useVersionedWrite>;
}) {
  const router = useRouter();
  const { reload: reloadStores } = useStoreContext();
  const saving = writer.busy;
  const form = useForm<UpdateStoreRequest>({
    defaultValues: { name: store.name, short_name: store.short_name },
  });
  const { control, handleSubmit } = form;

  const submit = async (values: UpdateStoreRequest) => {
    await writer.write(
      async () => {
        await adminStoreApi.update(
          store.id,
          { ...values, short_name: values.short_name.trim() },
          store.version
        );
        // 店舗一覧は画面をまたいで共有される。反映は画面を離れると呼ばれないので、応答の直後に取り直す
        void reloadStores();
      },
      {
        success: '店舗情報を更新しました',
        failure: '更新に失敗しました。入力内容をご確認ください',
        onSuccess: () => router.push('/admin/stores'),
        form,
      }
    );
  };

  return (
    <Form {...form}>
      {/* handleSubmit の適用はイベント時まで遅らせる — 描画中の適用は react-hooks/refs が ref 読みとして拒む */}
      <form onSubmit={event => void handleSubmit(submit)(event)} noValidate className="space-y-6">
        <FormField
          control={control}
          name="name"
          rules={{ validate: value => value.trim().length > 0 || '店舗名は必須です' }}
          render={({ field }) => (
            <FormItem>
              <FormLabel>
                店舗名 <span className="text-destructive-strong">*</span>
              </FormLabel>
              <FormControl>
                <Input type="text" required {...field} />
              </FormControl>
              <FormMessage />
            </FormItem>
          )}
        />

        <FormField
          control={control}
          name="short_name"
          rules={{ validate: value => storeShortNameError(value) ?? true }}
          render={({ field }) => (
            <FormItem>
              <FormLabel>
                略称 <span className="text-destructive-strong">*</span>
              </FormLabel>
              <FormControl>
                <Input type="text" required {...field} />
              </FormControl>
              <FormMessage />
              <FormDescription>
                1〜3 文字で入力してください。店舗の切替ボタンに表示されます。
              </FormDescription>
            </FormItem>
          )}
        />

        <div className="rounded-lg border p-4">
          <h2 className="text-sm font-medium text-foreground mb-2">ドメイン</h2>
          <p className="text-sm text-foreground break-all">{store.domain}</p>
        </div>

        <div className="flex justify-end space-x-3">
          <Button type="button" variant="outline" onClick={() => router.push('/admin/stores')}>
            キャンセル
          </Button>
          <Button type="submit" disabled={saving || writer.conflict}>
            {saving ? '保存中...' : '保存'}
          </Button>
        </div>
      </form>
    </Form>
  );
}
