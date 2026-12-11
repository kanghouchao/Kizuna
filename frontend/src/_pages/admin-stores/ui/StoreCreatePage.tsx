'use client';

import { Loader2Icon } from 'lucide-react';
import { useForm } from 'react-hook-form';
import { useRouter } from 'next/navigation';
import {
  CreateStoreRequest,
  isStoreDomain,
  storeShortNameError,
  adminStoreApi,
} from '@/entities/store';
import { useStoreContext } from '@/entities/user';
import { useWrite } from '@/shared/lib';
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
} from '@/shared/ui';

const domainError = (value: string): string | null => {
  if (!value.trim()) return 'ドメインは必須です';
  const domain = value.toLowerCase();
  if (domain.startsWith('api.') || domain === 'api') return 'api 関連のドメインは使用できません';
  if (!isStoreDomain(value)) return 'ドメイン形式が正しくありません';
  return null;
};

export default function CreateStorePage() {
  const router = useRouter();
  const { reload: reloadStores } = useStoreContext();
  const { busy, write } = useWrite();
  const form = useForm<CreateStoreRequest>({
    defaultValues: { name: '', short_name: '', domain: '' },
  });
  const { control, handleSubmit } = form;

  const submit = async (values: CreateStoreRequest) => {
    await write(
      async () => {
        await adminStoreApi.create({ ...values, short_name: values.short_name.trim() });
        // 店舗一覧は画面をまたいで共有される。反映は画面を離れると呼ばれないので、応答の直後に取り直す
        void reloadStores();
      },
      {
        success: '店舗を作成しました。店舗一覧に戻ります',
        failure: '店舗作成に失敗しました。入力内容をご確認ください',
        onSuccess: () => router.push('/admin/stores'),
        form,
      }
    );
  };

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold text-foreground">店舗作成</h1>
        <p className="text-sm text-muted-foreground mt-1">
          新しい店舗の基本情報を入力してください。ドメインは独立サイトへのアクセスに使用されます。
        </p>
      </div>

      <Card>
        <CardContent>
          <Form {...form}>
            {/* handleSubmit の適用はイベント時まで遅らせる — 描画中の適用は react-hooks/refs が ref 読みとして拒む */}
            <form
              onSubmit={event => void handleSubmit(submit)(event)}
              noValidate
              className="space-y-6"
            >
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
                      <Input type="text" required placeholder="例：ABC株式会社" {...field} />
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
                      <Input type="text" required placeholder="例：新宿" {...field} />
                    </FormControl>
                    <FormMessage />
                    <FormDescription>
                      1〜3 文字で入力してください。店舗の切替ボタンに表示されます。
                    </FormDescription>
                  </FormItem>
                )}
              />

              <FormField
                control={control}
                name="domain"
                rules={{ validate: value => domainError(value) ?? true }}
                render={({ field }) => (
                  <FormItem>
                    <FormLabel>
                      ドメイン <span className="text-destructive-strong">*</span>
                    </FormLabel>
                    <FormControl>
                      <Input
                        type="text"
                        required
                        placeholder="example.com"
                        {...field}
                        onChange={e => field.onChange(e.target.value.toLowerCase())}
                      />
                    </FormControl>
                    <FormMessage />
                    <FormDescription>
                      完全なドメイン名を入力してください（例：company.shop.example.org）
                    </FormDescription>
                  </FormItem>
                )}
              />

              <div className="flex justify-end space-x-3">
                <Button
                  type="button"
                  variant="outline"
                  onClick={() => router.push('/admin/stores')}
                >
                  キャンセル
                </Button>
                <Button type="submit" disabled={busy}>
                  {busy ? (
                    <>
                      <Loader2Icon className="animate-spin" />
                      作成中...
                    </>
                  ) : (
                    '店舗を作成'
                  )}
                </Button>
              </div>
            </form>
          </Form>
        </CardContent>
      </Card>
    </div>
  );
}
