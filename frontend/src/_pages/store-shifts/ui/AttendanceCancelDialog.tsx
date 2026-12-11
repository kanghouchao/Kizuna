'use client';

import { useEffect } from 'react';
import { useForm } from 'react-hook-form';
import { AttendanceResponse, attendanceApi } from '@/entities/shift';
import { getApiErrorMessage, type useVersionedWrite } from '@/shared/lib';
import { notify } from '@/shared/notify';
import { ShiftDialogShell } from './ShiftDialogShell';
import {
  Button,
  Form,
  FormControl,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  Textarea,
} from '@/shared/ui';

interface AttendanceCancelDialogProps {
  open: boolean;
  onClose: () => void;
  /** 取消の対象（開いた時点の写し）。 */
  attendance: AttendanceResponse | null;
  /** 送る版。一覧の今の行から引く。行が一覧に無ければ undefined */
  version: number | undefined;
  /** 実績の版を送る書き込み。訂正と共有し、競合を一つで受け持つ */
  writer: Pick<ReturnType<typeof useVersionedWrite>, 'busy' | 'conflict' | 'write' | 'reload'>;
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
  attendance,
  version,
  writer,
  onCancelled,
}: AttendanceCancelDialogProps) {
  const form = useForm<CancelFormValues>({ defaultValues: { reason: '' } });
  const { handleSubmit, reset, control } = form;
  const busy = writer.busy;
  const gone = attendance !== null && version === undefined;

  useEffect(() => {
    if (open) reset({ reason: '' });
  }, [open, reset]);

  // 理由の入力はダイアログにあり、取り直すのは背後の一覧なので、競合ではすぐ取り直し、入力は残して送り直させる
  const submit = async (values: CancelFormValues) => {
    if (attendance === null || version === undefined) return;
    const outcome = await writer.write(
      () => attendanceApi.cancel(attendance.id, values.reason, version),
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
      }
    );
    if (outcome === 'conflict') await writer.reload();
  };

  return (
    <Form {...form}>
      <ShiftDialogShell
        open={open}
        onClose={onClose}
        title="この実績を取り消しますか？"
        form={{ onSubmit: handleSubmit(submit), noValidate: true }}
        footer={
          <>
            <Button type="button" variant="outline" onClick={onClose}>
              キャンセル
            </Button>
            <Button type="submit" variant="destructive" disabled={busy || writer.conflict || gone}>
              {busy ? '取消中...' : '取り消す'}
            </Button>
          </>
        }
      >
        {gone && (
          <p role="alert" className="text-sm text-destructive-strong">
            この実績は一覧に見つかりません。取り消されたか、別の営業日へ訂正された可能性があります。
          </p>
        )}
        <p className="text-sm text-muted-foreground">
          記録そのものは残り、集計と欠勤の導出から外れます。取り消したあとは記録し直せます。
        </p>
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
      </ShiftDialogShell>
    </Form>
  );
}
