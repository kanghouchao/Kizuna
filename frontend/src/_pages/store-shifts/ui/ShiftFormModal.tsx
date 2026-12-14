'use client';

import { useEffect, useMemo } from 'react';
import { useForm } from 'react-hook-form';
import { CastResponse } from '@/entities/cast';
import { ShiftResponse, shiftApi } from '@/entities/shift';
import { getApiErrorMessage, useWrite } from '@/shared/lib';
import { notify } from '@/shared/notify';
import { SELECT_NONE, castValue } from '../lib/cast-select';
import { hhmm } from '../lib/datetime';
import { RowWriter, useHeldRow } from '../model/useHeldRow';
import { ShiftDialogShell } from './ShiftDialogShell';
import {
  Button,
  Form,
  FormControl,
  FormDescription,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  Input,
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
  Switch,
  VersionConflictNotice,
} from '@/shared/ui';

interface ShiftFormValues {
  cast_id: string;
  work_date: string;
  start_time: string;
  end_time: string;
  status: string;
  published: boolean;
}

interface ShiftFormModalProps {
  open: boolean;
  onClose: () => void;
  casts: CastResponse[];
  /** 編集対象（開いた時点の写し）。null なら新規作成。送る版もこの行から取る */
  editing: ShiftResponse | null;
  /** シフトの版を送る書き込み。公開切替・削除と共有し、競合を一つで受け持つ */
  writer: RowWriter<ShiftResponse>;
  /**
   * 編集対象に未取消の当日実績が付いているか。実績は記録時に営業日とキャストを物化しているので、
   * 事後の付け替えは後端が拒む（ADR 0014）。この画面はその可否を先に映す。
   */
  hasAttendance: boolean;
  /** 新規作成時の初期日付 'yyyy-MM-dd'。 */
  defaultDate: string;
  /** 保存の成功後に呼ばれる（一覧の再取得用）。 */
  onSaved: () => void;
}

const STATUS_OPTIONS = [
  { value: 'TENTATIVE', label: '未確定' },
  { value: 'CONFIRMED', label: '確定' },
];

// 枠の重複は開始の欄に出るが、枠はキャスト・日付・開始・終了の組で決まる。組の他の欄が変わったら
// 開始を検証し直し、もう当てはまらない重複の誤りを消す。応答を待つ間に変わった分は欄に出させない。
const SLOT_ERROR_FIELD = 'start_time';
const SLOT_ERROR_PEERS = {
  [SLOT_ERROR_FIELD]: ['cast_id', 'work_date', 'end_time'],
} satisfies Partial<Record<keyof ShiftFormValues, (keyof ShiftFormValues)[]>>;
const RECHECKS_SLOT_ERROR = { deps: SLOT_ERROR_FIELD } as const;

/** シフトの追加・編集モーダル。 */
export function ShiftFormModal({
  open,
  onClose,
  casts,
  editing: opened,
  writer,
  hasAttendance,
  defaultDate,
  onSaved,
}: ShiftFormModalProps) {
  const form = useForm<ShiftFormValues>({
    defaultValues: {
      cast_id: '',
      work_date: '',
      start_time: '',
      end_time: '',
      status: 'TENTATIVE',
      published: true,
    },
  });
  const { handleSubmit, reset, control } = form;
  const creation = useWrite();
  const busy = creation.busy || writer.busy;
  const held = useHeldRow(open, opened, writer);
  const editing = held.row;
  const halted = writer.conflict || held.loss !== null || held.loading;
  // 実績が付くのは既存のシフトだけ。新規作成の面は何も塞がない
  const locked = editing !== null && hasAttendance;

  // 候補は Select と項目描画の両方が読む。引き金に出る文言は items から引かれるので、
  // 選べる値の一覧はここ一箇所に持つ。
  const selectableCasts = useMemo(
    () => casts.filter(c => c.status !== 'WITHDRAWN' || c.id === editing?.cast_id),
    [casts, editing?.cast_id]
  );
  const castOptions =
    selectableCasts.length === 0
      ? [
          {
            value: SELECT_NONE,
            label: casts.length === 0 ? 'キャストが未登録です' : '選択できるキャストがいません',
            disabled: false,
          },
        ]
      : selectableCasts
          .filter(c => c.id !== undefined)
          .map(c => ({
            value: c.id as string,
            label: c.name ?? '',
            disabled: c.status === 'WITHDRAWN',
          }));

  useEffect(() => {
    if (!open) return;
    if (editing) {
      reset({
        cast_id: editing.cast_id ?? '',
        work_date: editing.work_date ?? '',
        start_time: hhmm(editing.start_time),
        end_time: hhmm(editing.end_time),
        status: editing.status ?? '',
        published: editing.published ?? true,
      });
    } else {
      reset({
        cast_id: selectableCasts[0]?.id ?? '',
        work_date: defaultDate,
        start_time: '18:00',
        end_time: '23:00',
        status: 'TENTATIVE',
        published: true,
      });
    }
  }, [open, editing, defaultDate, selectableCasts, reset]);

  const submit = async (values: ShiftFormValues) => {
    const payload = {
      cast_id: values.cast_id,
      work_date: values.work_date,
      start_time: `${values.start_time}:00`,
      end_time: `${values.end_time}:00`,
      status: values.status,
    };
    const onSuccess = () => {
      onSaved();
      onClose();
    };
    if (!editing) {
      return creation.write(() => shiftApi.create({ ...payload, published: values.published }), {
        form,
        fieldErrorPeers: SLOT_ERROR_PEERS,
        onSuccess,
        success: 'シフトを追加しました',
        failure: 'シフトの保存に失敗しました',
      });
    }
    // 更新の送信物は公開可否の欄を持たない — 切替は専用の口が受ける
    return writer.write(() => shiftApi.update(editing.id, payload, editing.version), {
      form,
      fieldErrorPeers: SLOT_ERROR_PEERS,
      onSuccess,
      success: 'シフトを更新しました',
      failure: (error, kind) => {
        if (kind === 'conflict')
          notify.warning(
            getApiErrorMessage(
              error,
              '他の操作で更新されたため保存できませんでした。最新の内容を確認してください'
            )
          );
        else notify.error(getApiErrorMessage(error, 'シフトの保存に失敗しました'));
      },
      onFailure: (error, kind) => held.reflectFailure(error, kind),
    });
  };
  const close = () => {
    held.leave();
    onClose();
  };

  return (
    <Form {...form}>
      <ShiftDialogShell
        open={open}
        // 送信中は閉じさせない。閉じると欄が外れ、応答の誤りを出した欄がどこにも見えなくなる
        onClose={() => {
          if (!busy) close();
        }}
        title={editing ? 'シフトを編集' : 'シフトを追加'}
        // noValidate: 未達の原生制約が生きている限りブラウザが submit の手前で止め、
        // 我々の文言は永久に描かれない。執行は各 rules が担う
        form={{ onSubmit: handleSubmit(submit), noValidate: true }}
        footer={
          <>
            <Button type="button" variant="outline" onClick={close} disabled={busy}>
              キャンセル
            </Button>
            <Button type="submit" disabled={busy || (editing !== null && halted)}>
              {busy ? '保存中...' : '保存する'}
            </Button>
          </>
        }
      >
        {/* 塞いだ欄の手前で理由を述べる。無効化したコントロールは焦点を取れず、欄に紐づけた説明は
              読み上げに届かない — 押せない口の理由は本文の側に置く */}
        {locked && (
          <div className="rounded-md bg-muted px-3 py-2 text-xs text-foreground">
            勤務日とキャストの変更 —
            当日実績が記録されているため行えません。当日実績タブで実績を取り消してから行います。
          </div>
        )}
        <FormField
          control={control}
          name="cast_id"
          rules={{ required: 'キャストを選択してください', ...RECHECKS_SLOT_ERROR }}
          render={({ field }) => (
            <FormItem>
              <FormLabel>キャスト</FormLabel>
              <Select
                items={castOptions}
                value={castValue(field.value, castOptions)}
                onValueChange={v => field.onChange(v === SELECT_NONE ? '' : v)}
                disabled={locked}
                required
              >
                <FormControl>
                  {/* handleSubmit の焦点移動は登録された ref を叩く。ref が trigger へ
                        届かないと、文言だけ出て焦点が動かない。 */}
                  <SelectTrigger className="w-full" ref={field.ref}>
                    <SelectValue />
                  </SelectTrigger>
                </FormControl>
                <SelectContent>
                  {castOptions.map(o => (
                    <SelectItem key={o.value} value={o.value} disabled={o.disabled}>
                      {o.label}
                    </SelectItem>
                  ))}
                </SelectContent>
              </Select>
              <FormMessage />
            </FormItem>
          )}
        />
        <FormField
          control={control}
          name="work_date"
          rules={{ required: '日付を入力してください', ...RECHECKS_SLOT_ERROR }}
          render={({ field }) => (
            <FormItem>
              <FormLabel>日付</FormLabel>
              <FormControl>
                <Input type="date" required disabled={locked} {...field} />
              </FormControl>
              <FormMessage />
            </FormItem>
          )}
        />
        <div className="grid grid-cols-2 items-start gap-4">
          <FormField
            control={control}
            name="start_time"
            rules={{ required: '開始時刻を入力してください' }}
            render={({ field }) => (
              <FormItem>
                <FormLabel>開始</FormLabel>
                <FormControl>
                  <Input type="time" required {...field} />
                </FormControl>
                <FormMessage />
              </FormItem>
            )}
          />
          <FormField
            control={control}
            name="end_time"
            rules={{ required: '終了時刻を入力してください', ...RECHECKS_SLOT_ERROR }}
            render={({ field }) => (
              <FormItem>
                <FormLabel>終了</FormLabel>
                <FormControl>
                  <Input type="time" required {...field} />
                </FormControl>
                <FormMessage />
              </FormItem>
            )}
          />
        </div>
        <p className="text-xs text-muted-foreground">
          終了が開始以前のときは翌日にまたがる勤務として扱います。
        </p>
        <FormField
          control={control}
          name="status"
          render={({ field }) => (
            <FormItem>
              <FormLabel>ステータス</FormLabel>
              <Select items={STATUS_OPTIONS} value={field.value} onValueChange={field.onChange}>
                <FormControl>
                  <SelectTrigger className="w-full">
                    <SelectValue />
                  </SelectTrigger>
                </FormControl>
                <SelectContent>
                  {STATUS_OPTIONS.map(o => (
                    <SelectItem key={o.value} value={o.value}>
                      {o.label}
                    </SelectItem>
                  ))}
                </SelectContent>
              </Select>
              {field.value === 'TENTATIVE' && (
                <FormDescription className="text-xs">
                  未確定のシフトは公開サイトに表示されません
                </FormDescription>
              )}
              <FormMessage />
            </FormItem>
          )}
        />
        {/* 出生時だけこの口が決める（理由は lib/publication.ts）。編集では出さない — 既に目玉と
              公開パネルという二つの入口があり、三つ目は保存のたびに切替をもう一度打つ経路を
              増やすだけになる */}
        {!editing && (
          <FormField
            control={control}
            name="published"
            render={({ field }) => (
              <FormItem className="flex items-center justify-between gap-3">
                <div>
                  <FormLabel>公式サイトに公開する</FormLabel>
                  <FormDescription className="mt-1 text-xs">
                    内密の出勤はここで外してから追加します。
                  </FormDescription>
                  <FormMessage className="mt-1" />
                </div>
                <FormControl>
                  <Switch checked={field.value} onCheckedChange={field.onChange} />
                </FormControl>
              </FormItem>
            )}
          />
        )}
        {held.loss === 'conflict' && (
          <VersionConflictNotice busy={busy || held.loading} onLoad={() => void held.load()} />
        )}
        {held.loss === 'gone' && (
          <p role="alert" className="text-sm text-destructive-strong">
            このシフトは一覧に見つかりません。削除された可能性があります。
          </p>
        )}
      </ShiftDialogShell>
    </Form>
  );
}
