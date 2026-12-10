'use client';

import { useForm } from 'react-hook-form';
import {
  customerApi,
  ContactPermissionInput,
  ContactPurpose,
  ContactResponse,
} from '@/entities/customer';
import { useVersionedWrite } from '@/shared/lib';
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
  Select,
  SelectTrigger,
  SelectValue,
  SelectContent,
  SelectItem,
} from '@/shared/ui';
import { contactFailure } from '../lib/contactFailure';
import { CONTACT_PURPOSES, PERMISSION_STATUSES } from '../lib/contactPermissions';

export function ContactPermissionDialog({
  customerId,
  contact,
  current,
  listSettled,
  listFailed,
  purpose,
  open,
  onClose,
  onSaved,
  writer,
}: {
  customerId: string;
  /** 開いた時点の行。表示と既定値はこれで決める */
  contact: ContactResponse;
  /** 一覧に今ある同じ行。送る版はこれから引くので、競合後に取り直した版で送り直せる */
  current: ContactResponse | undefined;
  listSettled: boolean;
  /** 一覧の取り直しに失敗している間 true。モーダルの外は押せないため、再試行をダイアログの中にも置く */
  listFailed: boolean;
  purpose: ContactPurpose;
  open: boolean;
  onClose: () => void;
  onSaved: () => void;
  /** 連絡先の書き込みを束ねる区画の writer。競合と送信中は区画の全操作で共有する */
  writer: ReturnType<typeof useVersionedWrite>;
}) {
  const gone = listSettled && !current;
  const status = purpose === 'BUSINESS' ? contact.business_status : contact.marketing_status;
  const form = useForm<ContactPermissionInput>({
    defaultValues: { status, source: '', reason: '' },
  });
  const save = form.handleSubmit(async data => {
    if (!current) return;
    const outcome = await writer.write(
      async () => {
        await customerApi.setContactPermission(
          customerId,
          current.id,
          purpose,
          { ...data, source: data.source.trim(), reason: data.reason.trim() },
          current.version
        );
        // 一覧はこのダイアログより長く残る。別の行のダイアログに替わった後も取り直すため、送信の中で呼ぶ
        onSaved();
      },
      {
        success: '連絡可否を更新しました',
        failure: contactFailure('連絡可否を更新できませんでした'),
        onSuccess: onClose,
      }
    );
    if (outcome === 'conflict') await writer.reload();
  });
  return (
    <Dialog
      open={open}
      onOpenChange={next => {
        if (!next) onClose();
      }}
    >
      <Form {...form}>
        <DialogFrame
          size="sm"
          title={`${CONTACT_PURPOSES[purpose]}の可否を変更`}
          form={gone ? undefined : { onSubmit: save, noValidate: true }}
          footer={
            gone ? (
              <Button onClick={onClose}>閉じる</Button>
            ) : (
              <Button type="submit" disabled={writer.busy || writer.conflict || !current}>
                可否を保存
              </Button>
            )
          }
        >
          {gone ? (
            <p role="alert">この連絡先は見つかりませんでした。</p>
          ) : (
            <>
              <p className="break-all">{contact.value}</p>
              <p className="text-sm text-muted-foreground">
                同じ連絡先の有効行がすべて許可になるまで、連絡はできません。変更の出所と根拠を記録してください。
              </p>
              <FormField
                control={form.control}
                name="status"
                rules={{ required: '状態を選択してください' }}
                render={({ field }) => (
                  <FormItem>
                    <FormLabel>状態</FormLabel>
                    <Select
                      value={field.value}
                      onValueChange={field.onChange}
                      items={PERMISSION_STATUSES}
                      required
                    >
                      <FormControl>
                        <SelectTrigger ref={field.ref}>
                          <SelectValue />
                        </SelectTrigger>
                      </FormControl>
                      <SelectContent>
                        {Object.entries(PERMISSION_STATUSES).map(([value, label]) => (
                          <SelectItem
                            key={value}
                            value={value}
                            disabled={status === 'DENIED' && value === 'UNKNOWN'}
                          >
                            {label}
                          </SelectItem>
                        ))}
                      </SelectContent>
                    </Select>
                    <FormMessage />
                  </FormItem>
                )}
              />
              <FormField
                control={form.control}
                name="source"
                rules={{
                  validate: value => value.trim().length > 0 || '出所を入力してください',
                  maxLength: { value: 200, message: '200 文字以内で入力してください' },
                }}
                render={({ field }) => (
                  <FormItem>
                    <FormLabel>出所</FormLabel>
                    <FormControl>
                      <Input {...field} required />
                    </FormControl>
                    <FormMessage />
                  </FormItem>
                )}
              />
              <FormField
                control={form.control}
                name="reason"
                rules={{
                  validate: value => value.trim().length > 0 || '根拠を入力してください',
                  maxLength: { value: 2000, message: '2000 文字以内で入力してください' },
                }}
                render={({ field }) => (
                  <FormItem>
                    <FormLabel>根拠</FormLabel>
                    <FormControl>
                      <Textarea {...field} required className="max-h-48 overflow-y-auto" />
                    </FormControl>
                    <FormMessage />
                  </FormItem>
                )}
              />
              {listFailed && (
                <RegionError
                  message="連絡先を取得できませんでした"
                  onRetry={() => void writer.reload()}
                />
              )}
            </>
          )}
        </DialogFrame>
      </Form>
    </Dialog>
  );
}
