'use client';

import { useForm, useWatch } from 'react-hook-form';
import { adminMemberApi } from '@/entities/member';
import { getApiErrorMessage, type useVersionedWrite } from '@/shared/lib';
import { notify } from '@/shared/notify';
import {
  Button,
  Dialog,
  DialogFrame,
  Form,
  FormControl,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  Input,
  RegionError,
  Textarea,
  VersionConflictNotice,
} from '@/shared/ui';

/** 実行ボタンを開くために確認欄へ入力してもらう文字。送信はしない。 */
export const CONFIRMATION_WORD = '退会';

interface FormValues {
  reason: string;
  confirmation: string;
}

interface StaffWithdrawalDialogProps {
  open: boolean;
  memberId: number;
  /** 詳細で今読めている会員行の版。取り直しの途中と失敗の間は null で、退会を送らせない。 */
  version: number | null;
  memberLabel: string;
  onClose: () => void;
  /** 詳細の取り直しを束ねる writer。退会の成立後・競合の案内・失敗の再試行はすべてこの reload を通す */
  writer: ReturnType<typeof useVersionedWrite>;
  /** 詳細の取り直しに失敗している間の文言。モーダルの外は押せないため、再試行をダイアログの中にも置く */
  loadFailure: string | null;
}

/**
 * 職員による代行退会の確認。理由を必須で受け、確認欄に「退会」と打つまで実行ボタンを開かない。
 *
 * 実行ボタンの無効化は DESIGN.md の「validation 未完了を理由に submit を disabled にしない」の例外で、取り消せない終端操作の
 * 誤操作防止として本人退会と同じ形にする。理由の必須検証は通常どおり押してから入力横に出す。
 */
export function StaffWithdrawalDialog({
  open,
  memberId,
  version,
  memberLabel,
  onClose,
  writer,
  loadFailure,
}: StaffWithdrawalDialogProps) {
  const form = useForm<FormValues>({ defaultValues: { reason: '', confirmation: '' } });
  const { control, handleSubmit, reset } = form;
  // 競合では入力を残して止め、案内から詳細を読み込ませる。読み込んだ会員が退会済みなら、
  // 呼び出し側がダイアログを閉じて退会情報を見せる
  const busy = writer.busy;
  const confirmed = useWatch({ control, name: 'confirmation' }) === CONFIRMATION_WORD;

  const submit = (values: FormValues) => {
    if (version === null) return;
    return writer.write(
      () => adminMemberApi.withdraw(memberId, { reason: values.reason }, version),
      {
        success: '会員を退会させました',
        failure: (error, kind) => {
          if (kind === 'conflict') {
            notify.warning(
              getApiErrorMessage(error, '他の操作で会員が更新されたため退会できませんでした')
            );
          } else {
            notify.error(getApiErrorMessage(error, '退会の手続きに失敗しました'));
          }
        },
        onSuccess: () => {
          onClose();
          void writer.reload();
        },
      }
    );
  };

  return (
    <Dialog
      open={open}
      onOpenChange={next => {
        if (!next) onClose();
      }}
      onOpenChangeComplete={next => {
        // 閉じ切ってから入力を捨てる。退出中に消すと、本文が空のまま閉じるアニメーションになる
        if (!next) reset();
      }}
    >
      <Form {...form}>
        <DialogFrame
          size="sm"
          title="会員を退会させますか？"
          description={
            <>
              {memberLabel}{' '}
              のポイントはすべて消去され、店舗との紐づけは解除され、申請中の予約は取り下げられます。退会の取り消しや再入会はできません。
            </>
          }
          // noValidate: 原生制約が生きている限りブラウザが submit の手前で止め、我々の文言が描かれない。執行は rules が担う
          form={{ onSubmit: handleSubmit(submit), noValidate: true }}
          footer={
            <>
              <Button type="button" variant="outline" onClick={onClose}>
                キャンセル
              </Button>
              <Button
                type="submit"
                variant="destructive"
                disabled={!confirmed || busy || writer.conflict || version === null}
              >
                {busy ? '手続き中...' : '退会させる'}
              </Button>
            </>
          }
        >
          <FormField
            control={control}
            name="reason"
            rules={{
              required: '退会理由を入力してください',
              maxLength: { value: 500, message: '退会理由は500文字以内で入力してください' },
            }}
            render={({ field }) => (
              <FormItem>
                <FormLabel>退会理由</FormLabel>
                <FormControl>
                  <Textarea rows={3} required {...field} />
                </FormControl>
                <FormMessage />
              </FormItem>
            )}
          />
          <FormField
            control={control}
            name="confirmation"
            render={({ field }) => (
              <FormItem>
                <FormLabel>確認のため「{CONFIRMATION_WORD}」と入力</FormLabel>
                <FormControl>
                  <Input autoComplete="off" {...field} />
                </FormControl>
              </FormItem>
            )}
          />
          {writer.conflict && (
            <VersionConflictNotice busy={busy} onLoad={() => void writer.reload()} />
          )}
          {loadFailure && (
            <RegionError message={loadFailure} onRetry={() => void writer.reload()} />
          )}
        </DialogFrame>
      </Form>
    </Dialog>
  );
}
