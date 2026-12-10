'use client';

import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useForm } from 'react-hook-form';
import { CircleCheckIcon, SquarePenIcon, XIcon } from 'lucide-react';
import {
  ORDER_STATUS_LABELS,
  OrderWorkQueueRow,
  WEB_APPLICATION_ROUTE_LABELS,
  isWebApplicationRoute,
  orderApi,
} from '@/entities/order';
import { requireId, storePath, useVersionedWrite } from '@/shared/lib';
import { UNLINKED_NOTE, customerLabel } from '../lib/customerLabel';
import {
  Badge,
  Button,
  Form,
  FormControl,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  Textarea,
} from '@/shared/ui';
import { useCurrentStoreId } from '@/entities/user';
import { writeFromCard } from './orderCardWrite';

/** 取消の理由の上限。サーバ側の列長（500）と揃える。 */
const CANCEL_REASON_MAX_LENGTH = 500;

interface OrderQueueCardProps {
  order: OrderWorkQueueRow;
  /** 取消のように、この受注が群から外れる処理が終わったとき。promise を返すと、その完了まで操作を塞ぐ。 */
  onProcessed: (id: string) => unknown;
  /** 作業キューを取り直す。取消が送る版はキューの行が運ぶので、版の競合の後はここを通して取り直す。 */
  onReload: () => Promise<unknown>;
  /** 書きかけの取消の理由。入力を開いていない行では undefined。一覧の側が行ごとに持つ。 */
  reasonDraft?: string;
  /** 理由を書き換えた・入力を開いた（空文字）・やめた（null）とき。 */
  onReasonDraftChange: (reason: string | null) => void;
  /** 完了画面の URL（一覧の検索条件を持つ）。識別子の無い受注には無い。 */
  completionHref?: string;
}

function CustomerName({ order }: { order: OrderWorkQueueRow }) {
  const label = customerLabel(order);
  if (label === null) {
    return <span className="text-muted-foreground">お客様名なし</span>;
  }
  return (
    <>
      <span className="text-foreground font-medium">{label.name}</span>
      {label.unlinked && <span className="text-muted-foreground text-sm">{UNLINKED_NOTE}</span>}
    </>
  );
}

/** カードの 2 行目。時刻・指名・人数・コース・受付を 1 本の注記行に畳む。 */
function CardMeta({ order }: { order: OrderWorkQueueRow }) {
  const parts = [
    order.arrival_scheduled_start_time?.slice(0, 5) ?? '時刻未定',
    order.cast_name ? `指名 ${order.cast_name}` : 'フリー',
    order.pax != null ? `${order.pax} 名` : null,
    order?.course?.duration_minutes != null ? `${order?.course?.duration_minutes} 分` : null,
    order.receptionist_name ? `受付 ${order.receptionist_name}` : null,
  ].filter(Boolean);
  return <p className="text-muted-foreground text-sm">{parts.join(' ・ ')}</p>;
}

/**
 * 対応が要る受注 1 件のカード。取消をその場で担い、完了と編集は専用の頁へ送る（未処理の予約申請は受付箱のカードが受け持つ）。
 *
 * <p>取消はモーダルを開かず、カードがその場で理由入力に変わる（二段）。一覧の中で完結させるのが この画面の主張なので、確認だけを外へ出さない。
 */
export function OrderQueueCard({
  order,
  onProcessed,
  onReload,
  reasonDraft,
  onReasonDraftChange,
  completionHref,
}: OrderQueueCardProps) {
  const storeId = useCurrentStoreId();
  const router = useRouter();
  const writer = useVersionedWrite(onReload);
  const { busy } = writer;
  const cancelling = reasonDraft !== undefined;
  const cancelForm = useForm<{ reason: string }>({
    defaultValues: { reason: reasonDraft ?? '' },
  });

  // 取消した受注はもう「対応が要る」群の対象ではないので、手元から取り除く。群から外す行を名指すのに
  // 確かな識別子が要るので、名指せないなら送る前に止める
  const cancel = (reason: string) =>
    writeFromCard(
      writer,
      async () => {
        const id = requireId(order.id, '受注');
        await orderApi.cancel(id, order.version, { reason });
        // 一覧はカードより長く生きる。反映（onSuccess）に置くと、応答の前にカードが外れたとき呼ばれない
        await onProcessed(id);
      },
      {
        success: '受注を取消しました',
        conflict: '受注が他の操作で更新されていたため、取消していません。最新の内容を読み込みます',
        failure: '取消に失敗しました',
      }
    );

  return (
    <li className="bg-card space-y-3 rounded-lg border p-4 shadow-sm">
      <div className="flex items-start justify-between gap-4">
        <div className="min-w-0 space-y-1">
          <div className="flex flex-wrap items-center gap-2">
            <CustomerName order={order} />
            <Badge
              variant="outline"
              className="border-transparent bg-success/10 text-success-strong"
            >
              {ORDER_STATUS_LABELS[order.status ?? 'CONFIRMED']}
            </Badge>
            {/* 表示を持つ経路だけを出す。「電話でない」で選ると、経路が増えた日に名札の無い値が入り込む */}
            {order.reception_route && isWebApplicationRoute(order.reception_route) && (
              <Badge
                variant="outline"
                className="border-transparent bg-primary/10 text-primary-strong"
              >
                {WEB_APPLICATION_ROUTE_LABELS[order.reception_route]}
              </Badge>
            )}
            <span className="text-muted-foreground text-sm">{order.business_date}</span>
          </div>
          {order.requires_attention && (
            <p role="alert" className="text-destructive-strong">
              特殊サービスの本人拒否・要対応（{order.unresolved_special_service_count}
              件）。編集から修復してください。
            </p>
          )}
          <CardMeta order={order} />
          <p>予定報酬: ¥{order.total_remuneration.toLocaleString()}</p>
          {order.remarks && <p className="text-muted-foreground text-xs">{order.remarks}</p>}
        </div>

        {!cancelling && (
          <div className="flex shrink-0 flex-wrap items-center justify-end gap-1">
            {/* 要対応の受注はサーバも完了を拒む。編集で直すまで完了画面へ送らない */}
            {completionHref && !order.requires_attention && (
              <Button variant="outline" size="sm" render={<Link href={completionHref} />}>
                <CircleCheckIcon aria-hidden="true" />
                完了
              </Button>
            )}
            <Button
              type="button"
              variant="ghost"
              size="sm"
              disabled={busy}
              onClick={() => router.push(storePath(storeId, `/orders/${order.id}/edit`))}
            >
              <SquarePenIcon aria-hidden="true" />
              編集
            </Button>
            <Button
              type="button"
              variant="ghost"
              size="sm"
              className="text-destructive-strong"
              disabled={busy}
              onClick={() => onReasonDraftChange('')}
            >
              <XIcon aria-hidden="true" />
              取消
            </Button>
          </div>
        )}
      </div>

      {cancelling && (
        <Form {...cancelForm}>
          {/* native の検証が割り込むと、こちらの文言が描かれないまま送信が止まる */}
          <form
            noValidate
            onSubmit={cancelForm.handleSubmit(values => cancel(values.reason.trim()))}
            className="border-destructive/40 space-y-3 rounded-lg border p-3"
          >
            <p className="text-destructive-strong text-sm">
              取消した受注は元に戻せません。理由は記録に残ります。
            </p>
            <FormField
              control={cancelForm.control}
              name="reason"
              // 理由は取消の根拠そのもの。空白だけは書いていないのと同じ（サーバも同じに撥ねる）
              rules={{
                validate: value => value.trim().length > 0 || '取消の理由を入力してください',
                maxLength: {
                  value: CANCEL_REASON_MAX_LENGTH,
                  message: `取消の理由は ${CANCEL_REASON_MAX_LENGTH} 文字以内です`,
                },
              }}
              render={({ field }) => (
                <FormItem>
                  <FormLabel>取消の理由</FormLabel>
                  <FormControl>
                    {/* required は検証ではなく支援技術への告知として残す（規則の側が enforcement） */}
                    <Textarea
                      rows={2}
                      required
                      maxLength={CANCEL_REASON_MAX_LENGTH}
                      {...field}
                      onChange={event => {
                        field.onChange(event);
                        onReasonDraftChange(event.target.value);
                      }}
                    />
                  </FormControl>
                  <FormMessage />
                </FormItem>
              )}
            />
            <div className="flex justify-end gap-2">
              <Button
                type="button"
                variant="outline"
                size="sm"
                disabled={busy}
                onClick={() => {
                  cancelForm.reset({ reason: '' });
                  onReasonDraftChange(null);
                }}
              >
                やめる
              </Button>
              {/* 検証では塞がない — 灰色のボタンは何が足りないかを言わない。押せば欄の傍が言う */}
              <Button
                type="submit"
                variant="destructive"
                size="sm"
                disabled={busy || writer.conflict}
              >
                取消する
              </Button>
            </div>
          </form>
        </Form>
      )}
    </li>
  );
}
