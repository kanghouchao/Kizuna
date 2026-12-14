'use client';

import { useEffect } from 'react';
import { useForm } from 'react-hook-form';
import {
  CastFieldDefinitionResponse,
  CastFieldDefinitionUpdateRequest,
  castFieldDefinitionApi,
} from '@/entities/cast';
import { getApiErrorMessage, integerRule, type RowWriter, useHeldRow } from '@/shared/lib';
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
  VersionConflictNotice,
} from '@/shared/ui';

interface CastFieldEditModalProps {
  open: boolean;
  onClose: () => void;
  /** 編集対象（開いた時点の写し）。送る版もこの行から取る。null なら何も表示しない。 */
  definition: CastFieldDefinitionResponse | null;
  /** 定義の版を送る書き込み。削除と共有し、送信中と競合を一つで受け持つ。reload は一覧を返す */
  writer: RowWriter<CastFieldDefinitionResponse>;
}

interface CastFieldEditFormValues {
  label: string;
  display_order: number;
}

const DISPLAY_ORDER_REQUIRED = '表示順を入力してください';

/** カスタムフィールド定義の編集モーダル(label・表示順のみ、key は不変のため編集不可)。 */
export function CastFieldEditModal({
  open,
  onClose,
  definition: opened,
  writer,
}: CastFieldEditModalProps) {
  const form = useForm<CastFieldEditFormValues>();
  const { control, handleSubmit, reset } = form;
  const busy = writer.busy;
  const held = useHeldRow(open, opened, writer);
  const definition = held.row;
  const halted = writer.conflict || held.loss !== null || held.loading;

  useEffect(() => {
    if (!open || !definition) return;
    reset({
      label: definition.label,
      display_order: definition.display_order,
    });
  }, [open, definition, reset]);

  // 送信中は閉じさせない。閉じた後に競合が返ると、案内の無いまま頁の書き込みが止まる
  const close = () => {
    if (busy) return;
    held.leave();
    onClose();
  };

  const submit = async (values: CastFieldEditFormValues) => {
    if (!definition) return;
    const request: CastFieldDefinitionUpdateRequest = {
      label: values.label,
      display_order: values.display_order,
    };
    return writer.write(
      () => castFieldDefinitionApi.update(definition.id, request, definition.version),
      {
        success: 'フィールドを更新しました',
        failure: (error, kind) => {
          if (kind === 'conflict')
            notify.warning(
              getApiErrorMessage(
                error,
                '他の操作で更新されたため保存できませんでした。最新の内容を確認してください'
              )
            );
          else notify.error(getApiErrorMessage(error, 'フィールドの更新に失敗しました'));
        },
        onSuccess: () => {
          void writer.reload();
          onClose();
        },
        onFailure: (error, kind) => held.reflectFailure(error, kind),
      }
    );
  };

  return (
    <Dialog
      open={open && definition !== null}
      onOpenChange={next => {
        if (!next) close();
      }}
    >
      <Form {...form}>
        <DialogFrame
          size="sm"
          title="フィールドを編集"
          // noValidate: 未達の原生制約が生きている限りブラウザが submit の手前で止め、
          // 我々の文言は永久に描かれない。執行は各 rules が担う
          form={{ onSubmit: handleSubmit(submit), noValidate: true }}
          footer={
            <>
              <Button type="button" variant="outline" onClick={close} disabled={busy}>
                キャンセル
              </Button>
              <Button type="submit" disabled={busy || halted}>
                {busy ? '保存中...' : '保存する'}
              </Button>
            </>
          }
        >
          <div>
            <span className="mb-1 block text-sm font-medium text-foreground">key</span>
            <p className="text-sm text-muted-foreground">{definition?.key}</p>
          </div>
          <FormField
            control={control}
            name="label"
            rules={{ required: 'label を入力してください' }}
            render={({ field }) => (
              <FormItem className="gap-1">
                <FormLabel>label</FormLabel>
                <FormControl>
                  <Input type="text" required {...field} />
                </FormControl>
                <FormMessage />
              </FormItem>
            )}
          />
          <FormField
            control={control}
            name="display_order"
            rules={{
              required: DISPLAY_ORDER_REQUIRED,
              validate: {
                // 空欄は NaN であって null でも空文字でもないため required は素通りする。
                // 実測で、required だけだと空欄のまま display_order: null が送信される。
                notEmpty: value => !Number.isNaN(value) || DISPLAY_ORDER_REQUIRED,
                // noValidate は type="number" の暗黙の step=1 も止める。これが無いと 1.5 が
                // Integer の displayOrder へ届く
                integer: integerRule('表示順'),
              },
            }}
            render={({ field }) => (
              <FormItem className="gap-1">
                <FormLabel>表示順</FormLabel>
                <FormControl>
                  <Input
                    type="number"
                    required
                    {...field}
                    // register の valueAsNumber と同じ写像。Number() は空欄を 0 にしてしまい、
                    // 「未入力」を表す NaN が失われる。
                    value={Number.isNaN(field.value) ? '' : field.value}
                    onChange={event => field.onChange(event.target.valueAsNumber)}
                  />
                </FormControl>
                <FormMessage />
              </FormItem>
            )}
          />
          <p className="text-sm text-muted-foreground">
            公開区分: {definition?.is_public ? '公開' : '内部'}（作成後は変更できません）
          </p>
          <p className="text-sm text-muted-foreground">
            公開区分を変えるには、一覧でこのフィールドを削除してから新しく作成してください。削除すると全キャストの現在の値も消え、再作成しても復元されません。
          </p>
          <Button type="button" variant="link" onClick={close} disabled={busy}>
            フィールド一覧へ戻る
          </Button>
          {held.loss === 'conflict' && (
            <VersionConflictNotice busy={busy || held.loading} onLoad={() => void held.load()} />
          )}
          {held.loss === 'gone' && (
            <p role="alert">このフィールドは一覧に見つかりません。削除された可能性があります。</p>
          )}
        </DialogFrame>
      </Form>
    </Dialog>
  );
}
