'use client';

import { useState } from 'react';
import { useForm, useWatch } from 'react-hook-form';
import { memberApi } from '@/entities/member';
import { useAuth } from '@/entities/user';
import { getApiErrorMessage, useResource, useVersionedWrite } from '@/shared/lib';
import { notify } from '@/shared/notify';
import {
  Button,
  Card,
  CardContent,
  CardHeader,
  CardTitle,
  Checkbox,
  Form,
  FormControl,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  Label,
  RegionError,
  Textarea,
  VersionConflictNotice,
} from '@/shared/ui';

interface WithdrawalFormValues {
  reason: string;
  /** 影響を読んだことの印。実行ボタンを開くためだけに使い、送信はしない。 */
  understood: boolean;
}

/**
 * 会員ポータルの退会画面。退会で起きることを先に読ませ、理由を必須で受け、「理解しました」に印を付けるまで実行ボタンを開かない。
 *
 * 実行ボタンの無効化は DESIGN.md の「validation 未完了を理由に submit を disabled にしない」の例外で、取り消せない終端操作の
 * 誤操作防止のため。理由の必須検証は通常どおり押してから入力横に出す。
 * 成功後は旧トークンが失効しているため、通知は出さずログアウトしてログイン画面に理由コードで名乗らせる。
 */
export function MemberWithdrawalPage() {
  const { logout } = useAuth();
  // 開いた時点の GET は、未ログインを 401 の経路でログインへ送る唯一の入口（退会の POST は未ログインだと
  // CSRF の 403 で止まり、そこへ届かない）で、退会の If-Match に送る会員行の版の出どころでもある。
  // 名前は表示しない — 退会の対象は送信時のトークンの本人で、開いた時点の本人を名乗るとタブ間で食い違いうる。
  const home = useResource(() => memberApi.home());
  const form = useForm<WithdrawalFormValues>({
    defaultValues: { reason: '', understood: false },
  });
  const { control, handleSubmit } = form;
  const writer = useVersionedWrite(home.reload);
  const busy = writer.busy;
  // 退会は成立すると取り消せない。ログアウトに失敗して画面が残っても、同じ手続きを送り直させない
  const [withdrawn, setWithdrawn] = useState(false);
  const understood = useWatch({ control, name: 'understood' });
  const pending = busy || withdrawn;
  // 一度読めた後は、取り直しに失敗しても手続きを隠さず失敗を並べる。入力は残し、版が読めるまで送らせない
  const [loaded, setLoaded] = useState(false);
  if (home.data && !loaded) setLoaded(true);

  const submit = (values: WithdrawalFormValues) => {
    if (!home.data) return;
    const version = home.data.version;
    return writer.write(
      async () => {
        await memberApi.withdraw({ reason: values.reason }, version);
        // ログアウトは送信に含める。反映は画面を離れた後には呼ばれず、退会だけ成立してセッションが残る
        await logout('member-withdrawn');
      },
      {
        failure: (error, kind) => {
          if (kind === 'conflict') {
            notify.warning(
              getApiErrorMessage(error, '会員情報が更新されたため退会できませんでした')
            );
          } else {
            notify.error(getApiErrorMessage(error, '退会の手続きに失敗しました'));
          }
        },
        onSuccess: () => setWithdrawn(true),
      }
    );
  };

  return (
    <div>
      <Card>
        <CardHeader>
          <CardTitle role="heading" aria-level={2}>
            退会すると
          </CardTitle>
        </CardHeader>
        <CardContent>
          <ul className="list-disc space-y-2 pl-5 text-foreground">
            <li>保有しているポイントはすべて消去され、元に戻せません。</li>
            <li>店舗との紐づけは解除され、申請中の予約は取り下げられます。</li>
            <li>退会の取り消しや再入会はできません。</li>
            <li>
              同じメールアドレスで再び登録できますが、新しい会員として始まります（会員コード・ポイント・ランクは引き継がれません）。
            </li>
          </ul>
        </CardContent>
      </Card>
      {home.failure !== null && (
        <RegionError
          className="mt-4"
          message="会員情報を取得できませんでした"
          onRetry={() => void writer.reload()}
        />
      )}
      {(home.failure === null || loaded) && (
        <Form {...form}>
          {/* noValidate: 原生制約が生きている限りブラウザが submit の手前で止め、我々の文言が描かれない。執行は rules が担う */}
          <form onSubmit={handleSubmit(submit)} noValidate>
            <Card className="mt-4">
              <CardHeader>
                <CardTitle role="heading" aria-level={2}>
                  退会の手続き
                </CardTitle>
              </CardHeader>
              <CardContent className="space-y-6">
                <FormField
                  control={control}
                  name="reason"
                  rules={{
                    required: '退会理由を入力してください',
                    maxLength: { value: 500, message: '退会理由は500文字以内で入力してください' },
                  }}
                  render={({ field }) => (
                    <FormItem>
                      <FormLabel className="text-lg">退会理由</FormLabel>
                      <FormControl>
                        <Textarea rows={3} required className="text-lg md:text-lg" {...field} />
                      </FormControl>
                      <FormMessage />
                    </FormItem>
                  )}
                />
                <FormField
                  control={control}
                  name="understood"
                  render={({ field }) => (
                    <Label className="flex min-h-12 items-center gap-3 text-lg font-normal">
                      <Checkbox
                        className="size-6"
                        checked={field.value}
                        onCheckedChange={field.onChange}
                      />
                      上記の内容を理解しました
                    </Label>
                  )}
                />
                <Button
                  type="submit"
                  variant="destructive"
                  className="h-12 w-full text-lg"
                  disabled={!understood || pending || !home.data || writer.conflict}
                >
                  {pending ? '手続き中...' : '退会する'}
                </Button>
                {writer.conflict && (
                  <VersionConflictNotice busy={busy} onLoad={() => void writer.reload()} />
                )}
              </CardContent>
            </Card>
          </form>
        </Form>
      )}
    </div>
  );
}
