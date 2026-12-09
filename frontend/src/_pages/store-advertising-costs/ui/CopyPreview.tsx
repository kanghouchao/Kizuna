import { useId, useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { advertisingApi, previousMonth, type Mutation } from '../api/advertising';
import { useResource } from '@/shared/lib';
import {
  Button,
  DialogFrameActions,
  RegionError,
  Form,
  FormField,
  FormItem,
  FormLabel,
  FormControl,
  FormMessage,
  Textarea,
  TableCard,
} from '@/shared/ui';
import { CostTable } from './CostTable';
export function CopyPreview({
  month,
  refresh = 0,
  disabled,
  onSubmit,
}: {
  month: string;
  /** 増えるたびにコピー内容を読み直す。版の食い違いで送れなかった後に、最新の版で確認し直させる。 */
  refresh?: number;
  disabled: boolean;
  onSubmit: (m: Mutation) => void;
}) {
  const source = previousMonth(month);
  // 確認のやり直し（親の読み直し・再試行）ごとに先頭のページから。ページはやり直しの回に紐づけて持ち、
  // 回が替わった描画で 0 に戻すので、古いページで取りに行く描画を挟まない。
  const [retry, setRetry] = useState(0);
  const round = `${refresh}:${retry}`;
  const [paging, setPaging] = useState({ round, page: 0 });
  const page = paging.round === round ? paging.page : 0;
  const setPage = (next: number) => setPaging({ round, page: next });
  const expected = useRef<number | null>(null);
  const read = useRef(round);
  const preview = useResource(
    source
      ? async () => {
          // やり直しは前月の版が進んだ後にも来るので、前に見た版との突き合わせを最初からやり直す
          if (read.current !== round) {
            read.current = round;
            expected.current = null;
          }
          const before = await advertisingApi.month(source);
          const [rows, target] = await Promise.all([
            advertisingApi.list(source, page),
            advertisingApi.month(month),
          ]);
          const after = await advertisingApi.month(source);
          // 件数があるのに行の無いページは、確認できる金額を一行も見せずに送らせることになる
          if (
            before.version !== after.version ||
            (expected.current !== null && expected.current !== after.version) ||
            (after.entry_count > 0 && rows.content.length === 0)
          )
            throw new Error('前月が更新されています。再確認してください。');
          expected.current = after.version;
          return { source: after, target, rows };
        }
      : null,
    [source, month, page, round]
  );
  const form = useForm<{ reason: string }>({ defaultValues: { reason: '' } });
  const formId = useId();
  const data = preview.data;
  if (!source) return <p role="alert">この月には前月がありません。</p>;
  return (
    <div className="space-y-4">
      <p>
        {source} → {month}
        。区分・媒体（停止中の媒体を含む）・広告会社・プラン・金額を全件コピーします。問い合わせ人数は未計測に戻します。
      </p>
      {preview.isLoading ? (
        <p>コピー内容を読み込み中...</p>
      ) : preview.failure ? (
        <RegionError
          message="前月が更新されたか、取得に失敗しました。先頭から再確認してください。"
          onRetry={() => setRetry(v => v + 1)}
        />
      ) : (
        data && (
          <>
            <p>
              前月：{data.source.entry_count}行 ／{' '}
              {data.source.recorded_total_amount.toLocaleString()}円
            </p>
            <TableCard>
              <CostTable rows={data.rows.content} />
            </TableCard>
            <div className="flex items-center gap-3">
              <Button variant="outline" disabled={page === 0} onClick={() => setPage(page - 1)}>
                前のページ
              </Button>
              <span>
                {page + 1} / {Math.max(1, data.rows.page.total_pages)}
              </span>
              <Button
                variant="outline"
                disabled={page + 1 >= data.rows.page.total_pages}
                onClick={() => setPage(page + 1)}
              >
                次のページ
              </Button>
            </div>
            {data.target.entry_count > 0 ? (
              <p role="alert">対象月に広告費があります。空の月にだけコピーできます。</p>
            ) : !data.source.entry_count ? (
              <p>前月にコピーできる広告費はありません。</p>
            ) : (
              <Form {...form}>
                <form
                  id={formId}
                  noValidate
                  onSubmit={form.handleSubmit(v => {
                    onSubmit({
                      kind: 'copy',
                      source_version: data.source.version,
                      target_version: data.target.version,
                      reason: v.reason.trim(),
                    });
                  })}
                  className="space-y-3"
                >
                  <FormField
                    control={form.control}
                    name="reason"
                    rules={{
                      validate: v => !!v.trim() || '理由を入力してください',
                      maxLength: { value: 500, message: '500文字以内で入力してください' },
                    }}
                    render={({ field }) => (
                      <FormItem>
                        <FormLabel>コピー理由</FormLabel>
                        <FormControl>
                          <Textarea {...field} maxLength={500} required disabled={disabled} />
                        </FormControl>
                        <FormMessage />
                      </FormItem>
                    )}
                  />
                </form>
                <DialogFrameActions>
                  <Button type="submit" form={formId} disabled={disabled}>
                    金額を確認してコピー
                  </Button>
                </DialogFrameActions>
              </Form>
            )}
          </>
        )
      )}
    </div>
  );
}
