'use client';

import Link from 'next/link';
import { useForm } from 'react-hook-form';
import { CircleCheckIcon } from 'lucide-react';
import { OrderApplicationRow, orderApplicationApi } from '@/entities/order';
import { requireId, useVersionedWrite } from '@/shared/lib';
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
import { writeFromCard } from './orderCardWrite';

/** 謝絶の理由の上限。サーバ側の列長（500）と揃える。 */
const DECLINE_REASON_MAX_LENGTH = 500;

interface OrderApplicationCardProps {
  application: OrderApplicationRow;
  /** 謝絶が終わったとき。この申請はもう受付箱の対象ではないので手元から取り除く。promise を返すと、その完了まで操作を塞ぐ。 */
  onDeclined: (id: string) => unknown;
  /** 受付箱を取り直す。謝絶が送る版は受付箱の行が運ぶので、版の競合の後はここを通して取り直す。 */
  onReload: () => Promise<unknown>;
  /** 書きかけの謝絶の理由。入力を開いていない行では undefined。一覧の側が行ごとに持つ。 */
  reasonDraft?: string;
  /** 理由を書き換えた・入力を開いた（空文字）・やめた（null）とき。 */
  onReasonDraftChange: (reason: string | null) => void;
  /** 確定画面の URL。一覧の検索条件を運び、確定画面からの戻り先にする。識別子の無い行では出さない。 */
  confirmHref?: string;
}

/** カードの 2 行目。時刻・指名・人数を 1 本の注記行に畳む。 */
function CardMeta({ application }: { application: OrderApplicationRow }) {
  const parts = [
    application.arrival_scheduled_start_time?.slice(0, 5) ?? '時刻未定',
    application.cast_name ? `指名 ${application.cast_name}` : 'フリー',
    application.pax != null ? `${application.pax} 名` : null,
  ].filter(Boolean);
  return <p className="text-muted-foreground text-sm">{parts.join(' ・ ')}</p>;
}

/**
 * 未処理の予約申請 1 件のカード。確定（受注の作成）と謝絶を担う。
 *
 * <p>ここに出るのは申請原文で、確定時の調整は受注側にだけ現れる（原文は対照のため不変のまま残る）。
 *
 * <p>希望日を過ぎた申請は失効で、確定・謝絶はサーバ側でも拒否される。押せないボタンを出し続けない。
 */
export function OrderApplicationCard({
  application,
  onDeclined,
  onReload,
  reasonDraft,
  onReasonDraftChange,
  confirmHref,
}: OrderApplicationCardProps) {
  const writer = useVersionedWrite(onReload);
  const { busy } = writer;
  const declining = reasonDraft !== undefined;
  const declineForm = useForm<{ reason: string }>({
    defaultValues: { reason: reasonDraft ?? '' },
  });

  const decline = (reason: string) =>
    writeFromCard(
      writer,
      async () => {
        const id = requireId(application.id, '予約申請');
        await orderApplicationApi.decline(id, application.version, { reason });
        // 受付箱はカードより長く生きる。反映（onSuccess）に置くと、応答の前にカードが外れたとき呼ばれない
        await onDeclined(id);
      },
      {
        success: '予約申請を謝絶しました',
        conflict:
          '予約申請が他の操作で更新されていたため、謝絶していません。最新の内容を読み込みます',
        failure: '謝絶に失敗しました',
      }
    );

  return (
    <li className="bg-card space-y-3 rounded-lg border p-4 shadow-sm">
      <div className="flex items-start justify-between gap-4">
        <div className="min-w-0 space-y-1">
          <div className="flex flex-wrap items-center gap-2">
            {/* 名乗りの出所は入口で違う。会員は名乗った名前、ゲストは連絡先の氏名しか持たない */}
            {application.requester_declared_name || application.contact_snapshot?.name ? (
              <span className="text-foreground font-medium">
                {application.requester_declared_name ?? application.contact_snapshot?.name}
              </span>
            ) : (
              <span className="text-muted-foreground">お名前なし</span>
            )}
            {application.expired ? (
              <Badge
                variant="outline"
                className="border-transparent bg-muted text-muted-foreground"
              >
                失効
              </Badge>
            ) : (
              <Badge
                variant="outline"
                className="border-transparent bg-warning/10 text-warning-strong"
              >
                申請中
              </Badge>
            )}
            <span className="text-muted-foreground text-sm">{application.business_date}</span>
          </div>
          <CardMeta application={application} />
          {application.requester_member_code && (
            <p className="text-muted-foreground text-xs">
              会員コード: {application.requester_member_code}
            </p>
          )}
          {/* 確定は店舗の折返し連絡を経る操作なので、ゲスト申請では折返し先が行の必須情報になる */}
          {[
            application.contact_snapshot?.phone_number,
            application.contact_snapshot?.email,
            application.contact_snapshot?.line_id,
          ]
            .filter(Boolean)
            .map((value, index) => (
              <p key={index} className="break-all text-sm text-muted-foreground">
                連絡先: {value}
              </p>
            ))}
          {application.remarks && (
            <p className="text-muted-foreground text-xs">{application.remarks}</p>
          )}
        </div>

        {/* 失効した申請は操作を出さない — サーバも拒否する。行は導出のまま残り、期日が意味を持たない */}
        {!declining && !application.expired && (
          <div className="flex shrink-0 flex-wrap items-center justify-end gap-1">
            <Button
              type="button"
              variant="outline"
              size="sm"
              disabled={busy}
              onClick={() => onReasonDraftChange('')}
            >
              謝絶
            </Button>
            {confirmHref && (
              <Button size="sm" render={<Link href={confirmHref} />}>
                <CircleCheckIcon aria-hidden="true" />
                確定
              </Button>
            )}
          </div>
        )}
      </div>

      {declining && (
        <Form {...declineForm}>
          {/* native の検証が割り込むと、こちらの文言が描かれないまま送信が止まる */}
          <form
            noValidate
            onSubmit={declineForm.handleSubmit(values => decline(values.reason.trim()))}
            className="border-destructive/40 space-y-3 rounded-lg border p-3"
          >
            <p className="text-destructive-strong text-sm">
              謝絶した申請は元に戻せません。理由は記録に残ります。
            </p>
            <FormField
              control={declineForm.control}
              name="reason"
              // 理由は謝絶の根拠そのもの。空白だけは書いていないのと同じ（サーバも同じに撥ねる）
              rules={{
                validate: value => value.trim().length > 0 || '謝絶の理由を入力してください',
                maxLength: {
                  value: DECLINE_REASON_MAX_LENGTH,
                  message: `謝絶の理由は ${DECLINE_REASON_MAX_LENGTH} 文字以内です`,
                },
              }}
              render={({ field }) => (
                <FormItem>
                  <FormLabel>謝絶の理由</FormLabel>
                  <FormControl>
                    {/* required は検証ではなく支援技術への告知として残す（規則の側が enforcement） */}
                    <Textarea
                      rows={2}
                      required
                      maxLength={DECLINE_REASON_MAX_LENGTH}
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
                  declineForm.reset({ reason: '' });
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
                謝絶する
              </Button>
            </div>
          </form>
        </Form>
      )}
    </li>
  );
}
