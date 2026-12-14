'use client';
import { startTransition, useState } from 'react';
import { useForm, useWatch } from 'react-hook-form';
import {
  useRemunerationOperation,
  type EditTarget,
  type EditValues,
  type Operation,
} from '../model/operation';
import { getApiErrorMessage, isPreconditionFailed } from '@/shared/lib';
import { notify } from '@/shared/notify';
import { yen } from './yen';
import {
  Button,
  Checkbox,
  ConfirmDialog,
  Dialog,
  DialogFrame,
  Form,
  FormControl,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  Input,
  KeyValueList,
  KeyValueRow,
  RegionError,
  VersionConflictNotice,
} from '@/shared/ui';

function defaultsOf(target: EditTarget): EditValues {
  return {
    date:
      target.kind === 'guarantee'
        ? (target.item?.effective_from ?? '')
        : (target.item?.award_date ?? ''),
    amount: target.kind === 'guarantee' ? target.item?.daily_amount : target.item?.amount,
    stopped: target.kind === 'guarantee' && target.item?.state === 'STOPPED',
    reason: target.cancel ? '' : (target.item?.reason ?? ''),
    correction_reason: '',
  };
}
/** 取消で名乗る行の日付と金額（停止中の条件は「停止」）。 */
function summaryOf(target: EditTarget) {
  if (!target.item) return null;
  if (target.kind === 'bonus')
    return {
      date: target.item.award_date,
      amount: yen(target.item.amount),
      reason: target.item.reason,
    };
  const { effective_from, state, daily_amount, reason } = target.item;
  return {
    date: effective_from,
    amount: state === 'STOPPED' ? '停止' : `日額 ${yen(daily_amount)}`,
    reason,
  };
}
// conflict: 訂正・取消の 412 で送信を止めた。refreshed: 登録の 412 で時間線の版を読み直した。
// unloaded: 登録の 412 の後に時間線の版を読めず、読めるまで送信を止める。
// gone: 読み直した一覧に、送信できる対象の記録が無い。
type Stale = 'conflict' | 'refreshed' | 'unloaded' | 'gone' | null;

export function RemunerationEditor({
  target,
  open,
  personId,
  personName,
  storeId,
  recovery,
  onLatest,
  onClose,
  onSaved,
}: {
  target: EditTarget;
  open: boolean;
  personId: number;
  personName: string;
  storeId: string | undefined;
  recovery?: Operation;
  /** 一覧を取り直し、同じ対象の最新の行（登録なら時間線の版）を返す。送信できる対象が無ければ null。 */
  onLatest: (target: EditTarget) => Promise<EditTarget | null>;
  onClose: () => void;
  onSaved: () => void;
}) {
  const [confirm, setConfirm] = useState(false);
  const [pending, setPending] = useState<EditValues | null>(null);
  const [current, setCurrent] = useState(target);
  const [stale, setStale] = useState<Stale>(null);
  const [loading, setLoading] = useState(false);
  const operation = useRemunerationOperation(storeId);
  const outstanding = operation.pending;
  // 応答の後も閉じるまで送信中として扱い、応答と反映の間に閉じさせない
  const sending = operation.busy;
  const locked = outstanding !== null;
  const halted = loading || stale === 'conflict' || stale === 'unloaded' || stale === 'gone';
  const correcting = !!current.item;
  const form = useForm<EditValues>({ defaultValues: recovery?.values ?? defaultsOf(current) });
  // 訂正・取消の入力は読み込みで初めて最新の行に置き換える。登録は入力を残し、版だけを替える。
  // 書き込みの失敗の反映から呼ぶときは show に startTransition を渡し、busy が戻るのと同じ描画で見せる。
  const loadLatest = async (target: EditTarget, show = (update: () => void) => update()) => {
    show(() => setLoading(true));
    try {
      const latest = await onLatest(target);
      show(() => {
        if (!latest) return setStale('gone');
        setCurrent(latest);
        if (latest.item) form.reset(defaultsOf(latest));
        setStale(latest.item ? null : 'refreshed');
      });
    } catch (error) {
      // 訂正・取消は conflict のまま止まる。登録は古い版で送らないよう、読めるまで止めて領域で名乗る
      if (!target.item) show(() => setStale('unloaded'));
      else notify.error(getApiErrorMessage(error, LOAD_FAILURE));
    } finally {
      show(() => setLoading(false));
    }
  };
  const stopped = useWatch({ control: form.control, name: 'stopped' });
  const save = (values?: EditValues) => {
    const options = {
      success: current.cancel ? '記録を取り消しました' : '記録を保存しました',
      // 版の競合は画面が続きの操作を示すので、失敗ではなく警告として知らせる
      failure: (error: unknown) => {
        const message = getApiErrorMessage(error, SAVE_FAILURE);
        if (isPreconditionFailed(error)) notify.warning(message);
        else notify.error(message);
      },
      onSuccess: () => {
        onSaved();
        onClose();
      },
      onFailure: (error: unknown) => {
        if (!isPreconditionFailed(error)) return;
        if (current.item) startTransition(() => setStale('conflict'));
        else return loadLatest(current, startTransition);
      },
    };
    // 結果不明の操作は保持した元の内容で再送する。フォームの値は送らない。
    return outstanding
      ? operation.replay(options)
      : operation.start(
          {
            personId,
            personName,
            target: {
              ...current,
              ...(current.item ? { item: { ...current.item } } : {}),
            } as EditTarget,
            values: { ...values! },
          },
          options
        );
  };
  const submit = form.handleSubmit(async values => {
    if (locked || halted) return;
    if (current.cancel) {
      setPending(values);
      setConfirm(true);
    } else await save(values);
  });
  // 取消は欄を出さないので、送る版と同じ行の中身をここで名乗る。読み込んだら読み込んだ行に替わる
  const cancelling = current.cancel ? summaryOf(current) : null;
  const title = `${current.kind === 'guarantee' ? '日額保証' : 'ボーナス'}${current.cancel ? 'の取消' : correcting ? 'の訂正' : 'の登録'}`;
  return (
    <>
      <Dialog
        open={open}
        onOpenChange={open => {
          if (!open && !sending) onClose();
        }}
      >
        <Form {...form}>
          <DialogFrame
            size="sm"
            title={title}
            form={{
              noValidate: true,
              onSubmit: event => {
                event.stopPropagation();
                void submit(event);
              },
            }}
            footer={
              <>
                <Button type="button" variant="outline" disabled={sending} onClick={onClose}>
                  閉じる
                </Button>
                {outstanding ? (
                  <Button type="button" disabled={sending} onClick={() => void save()}>
                    {sending ? '送信中...' : '元の内容で結果を確認'}
                  </Button>
                ) : (
                  <Button type="submit" disabled={sending || halted}>
                    {current.cancel ? '取消内容を確認' : '保存する'}
                  </Button>
                )}
              </>
            }
          >
            {outstanding?.phase === 'unknown' && (
              <div role="alert" className="space-y-2 rounded-lg border p-4">
                <p>送信結果が未確認です。{personName} の元の内容を保持しています。</p>
                <p>
                  重複を防ぐため編集と新しい登録を止めています。結果確認後に続けてください。ページの再読み込みや終了は避けてください。
                </p>
              </div>
            )}
            {cancelling && (
              <KeyValueList>
                <KeyValueRow label={current.kind === 'guarantee' ? '適用開始日' : '帰属日'}>
                  {cancelling.date}
                </KeyValueRow>
                <KeyValueRow label={current.kind === 'guarantee' ? '条件' : '付与額'} money>
                  {cancelling.amount}
                </KeyValueRow>
                <KeyValueRow label="理由・説明" long>
                  {cancelling.reason}
                </KeyValueRow>
              </KeyValueList>
            )}
            <fieldset disabled={locked} className="space-y-6">
              {!current.cancel && (
                <>
                  <FormField
                    control={form.control}
                    name="date"
                    rules={{ required: '日付を入力してください' }}
                    render={({ field }) => (
                      <FormItem>
                        <FormLabel>
                          {current.kind === 'guarantee' ? '適用開始日' : '帰属日'}
                        </FormLabel>
                        <FormControl>
                          <Input type="date" required {...field} />
                        </FormControl>
                        <FormMessage />
                      </FormItem>
                    )}
                  />
                  {current.kind === 'guarantee' && (
                    <FormField
                      control={form.control}
                      name="stopped"
                      render={({ field }) => (
                        <FormItem className="flex items-center gap-3">
                          <FormControl>
                            <Checkbox
                              checked={field.value}
                              onCheckedChange={field.onChange}
                              ref={field.ref}
                            />
                          </FormControl>
                          <FormLabel>この日から保証を停止する</FormLabel>
                        </FormItem>
                      )}
                    />
                  )}
                  {!(current.kind === 'guarantee' && stopped) && (
                    <FormField
                      control={form.control}
                      name="amount"
                      rules={{
                        validate: value =>
                          (Number.isSafeInteger(value) &&
                            value !== undefined &&
                            value >= (current.kind === 'guarantee' ? 0 : 1)) ||
                          '金額を整数の円で入力してください',
                      }}
                      render={({ field }) => (
                        <FormItem>
                          <FormLabel>
                            {current.kind === 'guarantee' ? '日額（円）' : '付与額（円）'}
                          </FormLabel>
                          <FormControl>
                            <Input
                              type="number"
                              min={current.kind === 'guarantee' ? 0 : 1}
                              step="1"
                              required
                              {...field}
                              value={field.value ?? ''}
                              onChange={event =>
                                field.onChange(
                                  Number.isNaN(event.target.valueAsNumber)
                                    ? undefined
                                    : event.target.valueAsNumber
                                )
                              }
                            />
                          </FormControl>
                          <FormMessage />
                        </FormItem>
                      )}
                    />
                  )}
                </>
              )}
              <FormField
                control={form.control}
                name="reason"
                rules={{
                  required: '理由を入力してください',
                  maxLength: { value: 500, message: '理由は500文字以内にしてください' },
                  validate: value => !!value.trim() || '理由を入力してください',
                }}
                render={({ field }) => (
                  <FormItem>
                    <FormLabel>{current.cancel ? '取消理由' : '理由・説明'}</FormLabel>
                    <FormControl>
                      <Input required maxLength={500} {...field} />
                    </FormControl>
                    <FormMessage />
                  </FormItem>
                )}
              />
              {correcting && !current.cancel && (
                <FormField
                  control={form.control}
                  name="correction_reason"
                  rules={{
                    required: '訂正理由を入力してください',
                    maxLength: { value: 500, message: '訂正理由は500文字以内にしてください' },
                    validate: value => !!value.trim() || '訂正理由を入力してください',
                  }}
                  render={({ field }) => (
                    <FormItem>
                      <FormLabel>訂正理由（内部記録）</FormLabel>
                      <FormControl>
                        <Input required maxLength={500} {...field} />
                      </FormControl>
                      <FormMessage />
                    </FormItem>
                  )}
                />
              )}
              {current.kind === 'guarantee' && (
                <p className="text-sm text-muted-foreground">
                  適用開始日から次の条件まで有効です。過去条件の訂正・取消は原月の明細にも反映されます。
                </p>
              )}
            </fieldset>
            {stale === 'conflict' && (
              <VersionConflictNotice busy={loading} onLoad={() => void loadLatest(current)} />
            )}
            {stale === 'refreshed' && (
              <p role="alert" className="text-sm">
                他の操作で保証条件が更新されたため、最新の保証条件を読み込みました。入力内容を確認して保存し直してください。
              </p>
            )}
            {stale === 'unloaded' && !loading && (
              <RegionError
                message="最新の保証条件を読み込めませんでした。入力は残しています。"
                onRetry={() => void loadLatest(current)}
              />
            )}
            {stale === 'gone' && (
              <p role="alert" className="text-sm">
                対象の記録は取り消されたか一覧に見つかりません。閉じて一覧を確認してください。
              </p>
            )}
          </DialogFrame>
        </Form>
      </Dialog>
      <ConfirmDialog
        open={confirm}
        title="記録を取り消しますか？"
        description={`${cancelling ? `${cancelling.date} の ${cancelling.amount} を取り消します。` : ''}${
          current.kind === 'guarantee'
            ? 'この条件を除いて再計算します。直前の条件が次の条件まで延長される場合があります。'
            : '付与額は集計から除外され、取消の履歴は残ります。'
        }`}
        confirmLabel="取り消す"
        onClose={() => setConfirm(false)}
        onConfirm={() => {
          if (pending && !halted) void save(pending);
        }}
      />
    </>
  );
}
const SAVE_FAILURE = '保存結果を確認できませんでした。元の内容で結果を確認してください。';
const LOAD_FAILURE = '最新の記録を読み込めませんでした。通信状態を確認してもう一度お試しください。';
