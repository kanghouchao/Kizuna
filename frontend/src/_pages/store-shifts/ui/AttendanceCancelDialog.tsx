'use client';

import { useEffect } from 'react';
import { useForm } from 'react-hook-form';
import { CastResponse } from '@/entities/cast';
import { AttendanceResponse, attendanceApi } from '@/entities/shift';
import { getApiErrorMessage, type RowWriter, useHeldRow } from '@/shared/lib';
import { notify } from '@/shared/notify';
import { attendanceSpanLabel } from '../lib/attendance';
import { castName } from '../lib/labels';
import { ShiftDialogShell } from './ShiftDialogShell';
import {
  Button,
  Form,
  FormControl,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  KeyValueList,
  KeyValueRow,
  Textarea,
  VersionConflictNotice,
} from '@/shared/ui';

interface AttendanceCancelDialogProps {
  open: boolean;
  onClose: () => void;
  /** 取消の対象（開いた時点の写し）。送る版もこの行から取る */
  attendance: AttendanceResponse | null;
  /** 名前解決用の名簿。 */
  casts: CastResponse[];
  /** 実績の版を送る書き込み。訂正と共有し、競合を一つで受け持つ */
  writer: RowWriter<AttendanceResponse>;
  /** 取消の成功後に呼ばれる（実績・欠勤の再取得用）。 */
  onCancelled: () => void;
}

interface CancelFormValues {
  reason: string;
}

/**
 * 実績の取消。理由の欄があるため確認ダイアログ（ConfirmDialog）では受けられない。行は消えず
 * 導出・照会から外れるだけで（法定保存 — ADR 0014）、経緯を辿れる根拠は理由の一文しか残らない。
 */
export function AttendanceCancelDialog({
  open,
  onClose,
  attendance: opened,
  casts,
  writer,
  onCancelled,
}: AttendanceCancelDialogProps) {
  const form = useForm<CancelFormValues>({ defaultValues: { reason: '' } });
  const { handleSubmit, reset, control } = form;
  const busy = writer.busy;
  const held = useHeldRow(open, opened, writer);
  const attendance = held.row;
  const halted = writer.conflict || held.loss !== null || held.loading;

  // 最新の行を読み込んだときも理由を空に戻す。読み込みの口は入力を破棄すると名乗っている
  useEffect(() => {
    if (open) reset({ reason: '' });
  }, [open, attendance, reset]);

  const submit = async (values: CancelFormValues) => {
    if (attendance === null) return;
    return writer.write(
      () => attendanceApi.cancel(attendance.id, values.reason, attendance.version),
      {
        success: '当日実績を取り消しました',
        failure: (error, kind) => {
          if (kind === 'conflict')
            notify.warning(
              getApiErrorMessage(
                error,
                '他の操作で更新されたため取り消せませんでした。最新の内容を確認してください'
              )
            );
          else notify.error(getApiErrorMessage(error, '当日実績の取消に失敗しました'));
        },
        onSuccess: () => {
          onCancelled();
          onClose();
        },
        onFailure: (error, kind) => held.reflectFailure(error, kind),
      }
    );
  };
  // 送信中は閉じさせない。閉じた後に競合が返ると、案内の無いまま頁の書き込みが止まる
  const close = () => {
    if (busy) return;
    held.leave();
    onClose();
  };

  return (
    <Form {...form}>
      <ShiftDialogShell
        open={open}
        onClose={close}
        title="この実績を取り消しますか？"
        form={{ onSubmit: handleSubmit(submit), noValidate: true }}
        footer={
          <>
            <Button type="button" variant="outline" onClick={close} disabled={busy}>
              キャンセル
            </Button>
            <Button type="submit" variant="destructive" disabled={busy || halted}>
              {busy ? '取消中...' : '取り消す'}
            </Button>
          </>
        }
      >
        <p className="text-sm text-muted-foreground">
          記録そのものは残り、集計と欠勤の導出から外れます。取り消したあとは記録し直せます。
        </p>
        {/* 取り消す行は送る版と同じ行から名乗る。最新を読み込んだら、ここも読み込んだ行に替わる */}
        {attendance !== null && (
          <KeyValueList>
            <KeyValueRow label="キャスト">{castName(casts, attendance.cast_id)}</KeyValueRow>
            <KeyValueRow label="営業日">{attendance.business_date}</KeyValueRow>
            <KeyValueRow label="時間帯">{attendanceSpanLabel(attendance)}</KeyValueRow>
          </KeyValueList>
        )}
        <FormField
          control={control}
          name="reason"
          rules={{
            required: '取消の理由を入力してください',
            maxLength: { value: 500, message: '取消の理由は 500 文字以内で入力してください' },
          }}
          render={({ field }) => (
            <FormItem>
              <FormLabel>取消の理由</FormLabel>
              <FormControl>
                <Textarea rows={3} required {...field} />
              </FormControl>
              <FormMessage />
            </FormItem>
          )}
        />
        {held.loss === 'conflict' && (
          <VersionConflictNotice busy={busy || held.loading} onLoad={() => void held.load()} />
        )}
        {held.loss === 'gone' && (
          <p role="alert" className="text-sm text-destructive-strong">
            この実績は一覧に見つかりません。取り消されたか、別の営業日へ訂正された可能性があります。
          </p>
        )}
      </ShiftDialogShell>
    </Form>
  );
}
