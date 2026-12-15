'use client';

import { ContactPermissionDialog } from './ContactPermissionDialog';
import { PERMISSION_STATUSES, CONTACT_PURPOSES } from '../lib/contactPermissions';
import type { ContactPurpose } from '@/entities/customer';
import { useState } from 'react';
import { validateContactValue } from '../lib/contactValidation';
import { useForm, useWatch } from 'react-hook-form';
import { customerApi, ContactInput, ContactResponse, ContactState } from '@/entities/customer';
import { isConflict, useListPage, useVersionedWrite, type WriteOutcome } from '@/shared/lib';
import { contactFailure } from '../lib/contactFailure';
import {
  Button,
  Card,
  CardHeader,
  CardTitle,
  CardContent,
  ConfirmDialog,
  Dialog,
  DialogFrame,
  Form,
  FormField,
  FormItem,
  FormLabel,
  FormControl,
  FormMessage,
  Input,
  Pager,
  Select,
  SelectTrigger,
  SelectValue,
  SelectContent,
  SelectItem,
  RegionError,
} from '@/shared/ui';

const TYPES = { PHONE: '電話', EMAIL: 'メール', LINE: 'LINE ID' };
const ACTIONS = {
  CREATE: '追加',
  UPDATE: '変更',
  DELETE: '削除',
  PREFERENCE: '優先指定',
  TRANSFER: '統合による移動',
  PERMISSION_CHANGE: '連絡可否の変更',
  RESTRICTION_INHERITANCE: '制約の継承（新たな同意ではありません）',
};
const stateLabel = (state?: ContactState) =>
  state
    ? `${TYPES[state.type]}: ${state.value}／${state.preferred ? '優先' : '指定なし'}${state.deleted ? '／削除済み' : ''}／顧客 ${state.customer_id}／業務: ${PERMISSION_STATUSES[state.business_status]}／販促: ${PERMISSION_STATUSES[state.marketing_status]}`
    : '未登録';

export function CustomerContactsSection({ customerId }: { customerId: string }) {
  const contacts = useListPage(page => customerApi.contacts(customerId, page));
  const history = useListPage(page => customerApi.contactHistory(customerId, page));
  // 連絡先の版は一覧の行が持つ。優先の付け替えは名指さない行の版も進めるので、どの書き込みの後も
  // 一覧ごと取り直す。書き込みは 1 つにまとめ、競合はその場で取り直して、送る版を行から引き直す。
  // 入力は各ダイアログが持つので、取り直しでは消えない
  const refresh = async () => {
    await Promise.all([contacts.reload(), history.reload()]);
  };
  const writer = useVersionedWrite(refresh);
  // 取り直しの途中は行が古い版を持つので、終わるまで行の操作も塞ぐ
  const locked = writer.busy || writer.conflict || contacts.isLoading;
  const resync = async (outcome: WriteOutcome) => {
    if (outcome === 'conflict') await writer.reload();
  };
  // 409 は同じ一覧の別の行（優先に指定された連絡先）が変わったときにも返る。送信中のまま一覧を取り直す
  const reloadOnConflict = (error: unknown) => (isConflict(error) ? writer.reload() : undefined);
  const [permission, setPermission] = useState<{
    contact: ContactResponse;
    purpose: ContactPurpose;
    key: number;
  } | null>(null);
  const [permissionOpen, setPermissionOpen] = useState(false);
  const [open, setOpen] = useState(false);
  const [editing, setEditing] = useState<ContactResponse | null>(null);
  const editingNow = editing && contacts.rows.find(row => row.id === editing.id);
  // 取り直した一覧に行が無ければ、編集中の連絡先は他の操作で消えている
  const gone = editing !== null && !contacts.isLoading && !contacts.failed && !editingNow;
  const [deleting, setDeleting] = useState<ContactResponse | null>(null);
  const [confirmOpen, setConfirmOpen] = useState(false);
  const form = useForm<ContactInput>({ defaultValues: { type: 'PHONE', value: '' } });
  const type = useWatch({
    control: form.control,
    name: 'type',
  });
  const beginEdit = (contact: ContactResponse | null) => {
    setEditing(contact);
    form.reset(
      contact ? { type: contact.type, value: contact.value } : { type: 'PHONE', value: '' }
    );
    setOpen(true);
  };
  const mutate = async (operation: () => Promise<unknown>) =>
    resync(
      await writer.write(operation, {
        success: '連絡先を更新しました',
        failure: contactFailure('連絡先を更新できませんでした'),
        onFailure: reloadOnConflict,
        onSuccess: refresh,
      })
    );
  const save = form.handleSubmit(async data => {
    if (editing && !editingNow) return;
    await resync(
      await writer.write(
        () =>
          editingNow
            ? customerApi.updateContact(customerId, editingNow.id, data, editingNow.version)
            : customerApi.addContact(customerId, data),
        {
          success: '連絡先を保存しました',
          failure: contactFailure('連絡先を保存できませんでした'),
          onFailure: reloadOnConflict,
          onSuccess: () => {
            setOpen(false);
            void refresh();
          },
        }
      )
    );
  });
  return (
    <>
      <Card>
        <CardHeader className="flex-row items-center justify-between gap-4">
          <CardTitle role="heading" aria-level={2}>
            連絡先
          </CardTitle>
          <Button type="button" disabled={locked} onClick={() => beginEdit(null)}>
            連絡先を追加
          </Button>
        </CardHeader>
        <CardContent className="space-y-4">
          <p className="text-sm text-muted-foreground">
            登録や優先指定は、本人確認や連絡の許可を意味しません。
          </p>
          {contacts.failed ? (
            <RegionError
              message="連絡先を取得できませんでした"
              onRetry={() => void writer.reload()}
            />
          ) : contacts.isLoading && contacts.rows.length === 0 ? (
            <p>読み込み中...</p>
          ) : contacts.rows.length === 0 ? (
            <p>連絡先はありません</p>
          ) : (
            contacts.rows.map(contact => (
              <div key={contact.id} className="space-y-3 rounded-lg border p-4">
                <div className="min-w-0">
                  <p className="text-sm">
                    {TYPES[contact.type]}
                    {contact.preferred && '・優先'}
                  </p>
                  <p className="break-all">{contact.value}</p>
                  {(['BUSINESS', 'MARKETING'] as const).map(purpose => {
                    const own =
                      purpose === 'BUSINESS' ? contact.business_status : contact.marketing_status;
                    const effective =
                      purpose === 'BUSINESS'
                        ? contact.effective_business_status
                        : contact.effective_marketing_status;
                    return (
                      <p key={purpose} className="text-sm">
                        {CONTACT_PURPOSES[purpose]}: {PERMISSION_STATUSES[own]}／共同制約:{' '}
                        {PERMISSION_STATUSES[effective]}（
                        {effective === 'ALLOWED' ? '連絡可' : '連絡不可'}）
                      </p>
                    );
                  })}
                </div>
                <div className="flex flex-wrap gap-2">
                  {(['BUSINESS', 'MARKETING'] as const).map(purpose => (
                    <Button
                      key={purpose}
                      variant="outline"
                      disabled={locked}
                      onClick={() => {
                        setPermission({ contact, purpose, key: Date.now() });
                        setPermissionOpen(true);
                      }}
                    >
                      {CONTACT_PURPOSES[purpose]}の可否を変更
                    </Button>
                  ))}
                  <Button
                    variant="outline"
                    disabled={locked}
                    onClick={() =>
                      void mutate(() =>
                        contact.preferred
                          ? customerApi.unpreferContact(customerId, contact.id, contact.version)
                          : customerApi.preferContact(customerId, contact.id, contact.version)
                      )
                    }
                  >
                    {contact.preferred ? '優先を解除' : '優先にする'}
                  </Button>
                  <Button variant="outline" disabled={locked} onClick={() => beginEdit(contact)}>
                    編集
                  </Button>
                  <Button
                    variant="destructive"
                    disabled={locked}
                    onClick={() => {
                      setDeleting(contact);
                      setConfirmOpen(true);
                    }}
                  >
                    削除
                  </Button>
                </div>
              </div>
            ))
          )}
          <Pager
            page={contacts.page}
            pageCount={contacts.pageCount}
            total={contacts.total}
            rowCount={contacts.rows.length}
            disabled={contacts.isLoading}
            onPageChange={page => void contacts.onPageChange(page)}
          />
        </CardContent>
      </Card>
      <Card>
        <CardHeader>
          <CardTitle role="heading" aria-level={2}>
            連絡先の変更履歴
          </CardTitle>
        </CardHeader>
        <CardContent className="space-y-4">
          {history.failed ? (
            <RegionError
              message="連絡先の履歴を取得できませんでした"
              onRetry={() => void history.reload()}
            />
          ) : history.isLoading && history.rows.length === 0 ? (
            <p>読み込み中...</p>
          ) : history.rows.length === 0 ? (
            <p>変更履歴はありません</p>
          ) : (
            history.rows.map(row => (
              <div key={row.id} className="space-y-2 rounded-lg border p-4 text-sm">
                <p>
                  {ACTIONS[row.action]}・{new Date(row.occurred_at).toLocaleString('ja-JP')}・操作者{' '}
                  {row.actor_id}
                </p>
                <p className="break-all">
                  連絡先 ID: {row.contact_id}／登録元顧客: {row.origin_customer_id}
                </p>
                <p className="break-all">変更前: {stateLabel(row.before)}</p>
                <p className="break-all">変更後: {stateLabel(row.after)}</p>
                {row.purpose && <p>用途: {CONTACT_PURPOSES[row.purpose]}</p>}
                {row.source && <p className="break-all">出所: {row.source}</p>}
                {row.reason && <p className="break-all whitespace-pre-wrap">根拠: {row.reason}</p>}
                {row.source_contact_id && (
                  <p className="break-all">
                    除去元: {row.source_contact_id}／引継先: {row.contact_id}
                  </p>
                )}
                <p className="break-all text-muted-foreground">操作 ID: {row.operation_id}</p>
              </div>
            ))
          )}
          <Pager
            page={history.page}
            pageCount={history.pageCount}
            total={history.total}
            rowCount={history.rows.length}
            disabled={history.isLoading}
            onPageChange={page => void history.onPageChange(page)}
          />
        </CardContent>
      </Card>
      <Dialog open={open} onOpenChange={setOpen}>
        <Form {...form}>
          <DialogFrame
            size="sm"
            title={editing ? '連絡先を編集' : '連絡先を追加'}
            form={gone ? undefined : { onSubmit: save, noValidate: true }}
            footer={
              gone ? (
                <Button onClick={() => setOpen(false)}>閉じる</Button>
              ) : (
                // 版は一覧の行から引くので、行が取れるまでと競合後の取り直しが終わるまでは送らせない
                <Button type="submit" disabled={locked || (editing !== null && !editingNow)}>
                  保存する
                </Button>
              )
            }
          >
            {gone ? (
              <p role="alert">この連絡先は見つかりませんでした。</p>
            ) : (
              <>
                <FormField
                  control={form.control}
                  name="type"
                  render={({ field }) => (
                    <FormItem>
                      <FormLabel>種類</FormLabel>
                      <Select value={field.value} onValueChange={field.onChange} items={TYPES}>
                        <FormControl>
                          <SelectTrigger ref={field.ref}>
                            <SelectValue />
                          </SelectTrigger>
                        </FormControl>
                        <SelectContent>
                          {Object.entries(TYPES).map(([value, label]) => (
                            <SelectItem key={value} value={value}>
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
                  name="value"
                  rules={{
                    required: '連絡先を入力してください',
                    maxLength: { value: 320, message: '320 文字以内で入力してください' },
                    validate: value => validateContactValue(value, form.getValues('type')),
                  }}
                  render={({ field }) => (
                    <FormItem>
                      <FormLabel>連絡先の値</FormLabel>
                      <FormControl>
                        <Input
                          {...field}
                          type={type === 'EMAIL' ? 'email' : type === 'PHONE' ? 'tel' : 'text'}
                          required
                        />
                      </FormControl>
                      <FormMessage />
                    </FormItem>
                  )}
                />
                {/* モーダルの外は押せないため、一覧の取り直しの再試行をダイアログの中にも置く */}
                {contacts.failed && (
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
      {permission && (
        <ContactPermissionDialog
          key={permission.key}
          customerId={customerId}
          contact={permission.contact}
          current={contacts.rows.find(row => row.id === permission.contact.id)}
          listSettled={!contacts.isLoading && !contacts.failed}
          listFailed={contacts.failed}
          purpose={permission.purpose}
          open={permissionOpen}
          onClose={() => setPermissionOpen(false)}
          onSaved={() => void refresh()}
          writer={writer}
        />
      )}
      <ConfirmDialog
        open={confirmOpen}
        title="連絡先を削除しますか？"
        description={
          deleting
            ? `${deleting.value} を通常の表示から除外します。履歴は残ります。同じ連絡先が残る場合、拒否・未確認の制約を引き継ぎます。`
            : undefined
        }
        onClose={() => setConfirmOpen(false)}
        onConfirm={() => {
          if (deleting)
            void mutate(() => customerApi.deleteContact(customerId, deleting.id, deleting.version));
        }}
      />
    </>
  );
}
