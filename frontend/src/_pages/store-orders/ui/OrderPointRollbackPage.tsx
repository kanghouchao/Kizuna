'use client';

import Link from 'next/link';
import { useParams } from 'next/navigation';
import {
  MePending,
  hasPermission,
  useCurrentStoreId,
  useMe,
  useStoreContext,
} from '@/entities/user';
import { useState } from 'react';
import { useForm } from 'react-hook-form';
import { OrderPointRollbackResult, orderApi } from '@/entities/order';
import {
  getApiErrorMessage,
  isConflict,
  isForbidden,
  isPreconditionFailed,
  storePath,
  useResource,
  useVersionedWrite,
} from '@/shared/lib';
import { notify } from '@/shared/notify';
import {
  Button,
  ConfirmDialog,
  Form,
  FormControl,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  RegionError,
  Textarea,
} from '@/shared/ui';
import { customerHeadingText } from '../lib/customerLabel';
import { DeniedPage } from '@/widgets/admin-shell';

interface RollbackFormValues {
  reason: string;
}

function Billing({ before, offset, after }: { before: number; offset: number; after: number }) {
  return (
    <dl className="grid grid-cols-3 gap-4 text-sm">
      <div>
        <dt>処置前の請求</dt>
        <dd>{before.toLocaleString()} 円</dd>
      </div>
      <div>
        <dt>システム相殺</dt>
        <dd>+{offset.toLocaleString()} 円</dd>
      </div>
      <div>
        <dt>処置後の請求</dt>
        <dd>{after.toLocaleString()} 円</dd>
      </div>
    </dl>
  );
}

export default function OrderPointRollbackPage() {
  const params = useParams();
  const storeId = useStoreContext().currentStoreId;
  const orderId = params.id as string;
  const { me } = useMe();
  if (me === null) return <MePending />;
  if (!hasPermission(me, 'ORDER_MANAGE') || !hasPermission(me, 'POINT_ADJUST'))
    return <DeniedPage />;
  return <RollbackPage key={`${storeId}:${orderId}`} orderId={orderId} />;
}

function RollbackPage({ orderId }: { orderId: string }) {
  const storeId = useCurrentStoreId();
  // 開いた後に権限が外れた場合は、取得・送信の 403 で閉じる。
  const [allowed, setAllowed] = useState(true);
  const { data, isLoading, failure, reload } = useResource(
    allowed
      ? async () => {
          try {
            const order = await orderApi.get(orderId);
            const preview =
              order.status === 'COMPLETED' ? await orderApi.pointRollbackPreview(orderId) : null;
            return { denied: false as const, order, preview };
          } catch (error) {
            if (isForbidden(error)) return { denied: true as const };
            throw error;
          }
        }
      : null,
    [allowed, orderId]
  );
  const form = useForm<RollbackFormValues>({ defaultValues: { reason: '' } });
  const [confirmationOpen, setConfirmationOpen] = useState(false);
  const [confirmation, setConfirmation] = useState<RollbackFormValues | null>(null);
  const writer = useVersionedWrite(reload);
  const { busy } = writer;
  const [result, setResult] = useState<OrderPointRollbackResult | null>(null);
  const order = data && !data.denied ? data.order : null;
  const preview = data && !data.denied ? data.preview : null;
  const history = result ?? preview?.rollback;
  // 版の競合（412）も相殺額の変化・巻き戻し済み（409）も、下見を取り直して新しい金額を確かめさせる。
  // 取り直しは理由の欄を播き直さないので、書いた理由は残る
  const submit = async () => {
    if (!confirmation || !preview) return;
    const request = {
      reason: confirmation.reason.trim(),
      expected_offset_amount: preview.offset_amount,
    };
    setConfirmationOpen(false);
    const outcome = await writer.write(
      () => orderApi.pointRollback(orderId, preview.version, request),
      {
        success: 'ポイントを巻き戻しました',
        failure: (error, kind) => {
          if (kind === 'forbidden') return;
          // 412 の後は画面が自分で取り直す。読み直しを促すサーバの文言は、済んだ操作を求めることになる
          if (isPreconditionFailed(error))
            notify.warning(
              '受注が他の操作で更新されていたため、巻き戻していません。最新の内容を読み込みます'
            );
          else if (isConflict(error))
            notify.warning(getApiErrorMessage(error, '内容が変わりました。再確認してください'));
          else notify.error(getApiErrorMessage(error, 'ポイントの巻き戻しに失敗しました'));
        },
        onSuccess: response => {
          setResult(response);
          return writer.reload();
        },
        onFailure: (error, kind) => {
          if (kind === 'forbidden') setAllowed(false);
          // 409 は下見の金額か巻き戻しの有無が変わった合図。送信中のまま下見を取り直す
          if (isConflict(error)) return writer.reload();
        },
      }
    );
    if (outcome === 'conflict') await writer.reload();
  };

  if (!allowed || data?.denied)
    return (
      <RegionError
        message="受注管理（ORDER_MANAGE）と POINT_ADJUST を持つポイント救済担当者へ依頼してください。この画面が専用のポイント巻き戻し入口です。"
        fallback={{ href: storePath(storeId, '/orders'), label: 'オーダー一覧へ' }}
      />
    );

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-foreground text-2xl font-bold">ポイントの巻き戻し</h1>
        {order && (
          <p className="text-muted-foreground mt-1 text-sm">
            {customerHeadingText(order)} ・ {order.business_date}
          </p>
        )}
      </div>
      {isLoading && <p className="text-muted-foreground text-sm">読み込み中...</p>}
      {failure === 'error' && (
        <RegionError message="受注を取得できませんでした。" onRetry={() => void reload()} />
      )}
      {failure === 'notFound' && (
        <RegionError
          message="この受注は見つかりませんでした。"
          fallback={{ href: storePath(storeId, '/orders'), label: 'オーダー一覧へ' }}
        />
      )}
      {order && order.status !== 'COMPLETED' && (
        <RegionError
          message="完了した受注だけがポイントを巻き戻せます。"
          fallback={{ href: storePath(storeId, '/orders'), label: 'オーダー一覧へ' }}
        />
      )}
      {history && (
        <section className="bg-card space-y-4 rounded-xl border p-6 shadow-sm">
          <h2 className="text-foreground font-medium">
            {result ? '巻き戻しました' : '巻き戻し履歴'}
          </h2>
          <Billing
            before={history.before_total_fee}
            offset={history.offset_amount}
            after={history.after_total_fee}
          />
          <p>
            取消付与 {history.cancelled_points.toLocaleString()} pt ・ 返還利用{' '}
            {history.restored_points.toLocaleString()} pt
          </p>
          <p>
            {history.restored_points > 0
              ? '戻した利用は元のロットへ期限そのまま返っています。'
              : history.cancelled_points > 0
                ? '未消費の付与を取り消しました。逆転する利用はありませんでした。'
                : '台帳に打ち消す対象はありませんでした。'}
          </p>
          <p>理由：{history.reason}</p>
          <p>
            操作者：{history.actor_user_id} ・ {history.created_at}
          </p>
          <p className="text-muted-foreground text-sm">
            操作記録：{history.id}。この受注は以後、伝票の申領を受け付けません。
          </p>
        </section>
      )}
      {preview && order?.status === 'COMPLETED' && !isLoading && !failure && (
        <>
          {preview.already_rolled_back || result ? (
            <div className="space-y-3">
              <p>この受注は既に巻き戻し済みです。二度目は受け付けません。</p>
              <Button
                render={
                  <Link href={storePath(storeId, `/orders/${orderId}/completion-invalidation`)} />
                }
              >
                誤完了の無効化へ
              </Button>
            </div>
          ) : (
            <>
              <section className="bg-card space-y-4 rounded-xl border p-6 shadow-sm">
                <h2 className="font-medium">この操作で動くポイントと請求</h2>
                <dl className="grid grid-cols-2 gap-4 text-sm">
                  <div>
                    <dt>取り消す付与</dt>
                    <dd>{preview.cancellable_points.toLocaleString()} pt</dd>
                  </div>
                  <div>
                    <dt>利用者へ戻る利用</dt>
                    <dd>{preview.reversible_used_points.toLocaleString()} pt</dd>
                  </div>
                </dl>
                <Billing
                  before={preview.current_total_fee}
                  offset={preview.offset_amount}
                  after={preview.resulting_total_fee}
                />
                <p className="text-muted-foreground text-sm">
                  {preview.member_code === undefined
                    ? 'この受注は会員に帰属していません。'
                    : `この受注は会員コード ${preview.member_code} へ帰属しています。`}
                  巻き戻すと伝票の申領は受け付けなくなります。元の利用明細は保持されます。
                </p>
              </section>
              <Form {...form}>
                <form
                  noValidate
                  onSubmit={form.handleSubmit(values => {
                    setConfirmation(values);
                    setConfirmationOpen(true);
                  })}
                  className="space-y-6"
                >
                  <FormField
                    control={form.control}
                    name="reason"
                    rules={{
                      validate: value =>
                        value.trim() === ''
                          ? '巻き戻しの理由を入力してください'
                          : value.trim().length <= 500 ||
                            '巻き戻しの理由は 500 文字以内で入力してください',
                    }}
                    render={({ field }) => (
                      <FormItem>
                        <FormLabel>理由</FormLabel>
                        <FormControl>
                          <Textarea {...field} rows={3} required />
                        </FormControl>
                        <FormMessage />
                      </FormItem>
                    )}
                  />
                  <p className="text-muted-foreground text-sm">
                    消費済みの付与は取り戻せません。誤った会員への帰属は会員帰属の訂正で扱います。
                  </p>
                  <div className="flex justify-end">
                    <Button type="submit" disabled={busy || writer.conflict}>
                      {busy ? '巻き戻し中...' : '巻き戻す'}
                    </Button>
                  </div>
                </form>
              </Form>
            </>
          )}
        </>
      )}
      <Button variant="outline" render={<Link href={storePath(storeId, '/orders')} />}>
        オーダー一覧へ
      </Button>
      <ConfirmDialog
        open={confirmationOpen}
        onClose={() => setConfirmationOpen(false)}
        title="ポイントを巻き戻しますか？"
        description={
          preview
            ? `請求は ${preview.current_total_fee.toLocaleString()} 円から ${preview.resulting_total_fee.toLocaleString()} 円になります。この受注は以後、伝票の申領を受け付けません。`
            : ''
        }
        confirmLabel="実行する"
        onConfirm={() => void submit()}
      />
    </div>
  );
}
