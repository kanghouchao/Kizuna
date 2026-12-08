'use client';

import { useEffect } from 'react';
import { useForm } from 'react-hook-form';
import { CastFieldDefinitionCreateRequest, castFieldDefinitionApi } from '@/entities/cast';
import { useWrite } from '@/shared/lib';
import {
  Button,
  Dialog,
  DialogFrame,
  Form,
  FormControl,
  FormDescription,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  Input,
  Label,
} from '@/shared/ui';

interface CastFieldCreateModalProps {
  open: boolean;
  onClose: () => void;
  /** 作成成功後に呼ばれる(一覧の再取得用)。 */
  onCreated: () => void;
}

interface CastFieldCreateFormValues {
  key: string;
  label: string;
  is_public: boolean;
}

/** カスタムフィールド定義の新規作成モーダル(key・label・公開設定)。 */
export function CastFieldCreateModal({ open, onClose, onCreated }: CastFieldCreateModalProps) {
  const form = useForm<CastFieldCreateFormValues>({
    defaultValues: { key: '', label: '', is_public: false },
  });
  const { control, handleSubmit, reset } = form;
  const { busy, write } = useWrite();

  useEffect(() => {
    if (!open) return;
    reset({ key: '', label: '', is_public: false });
  }, [open, reset]);

  const submit = (values: CastFieldCreateFormValues) => {
    const request: CastFieldDefinitionCreateRequest = {
      key: values.key,
      label: values.label,
      is_public: values.is_public,
    };
    return write(() => castFieldDefinitionApi.create(request), {
      success: 'フィールドを追加しました',
      failure: 'フィールドの追加に失敗しました',
      onSuccess: () => {
        onCreated();
        onClose();
      },
      form,
    });
  };

  return (
    <Dialog
      open={open}
      onOpenChange={next => {
        // 送信中は閉じさせない。閉じると欄が外れ、応答の誤りを出した欄がどこにも見えなくなる
        if (!next && !busy) onClose();
      }}
    >
      <Form {...form}>
        <DialogFrame
          size="sm"
          title="フィールドを追加"
          // noValidate: 未達の原生制約が生きている限りブラウザが submit の手前で止め、
          // 我々の文言は永久に描かれない。執行は各 rules が担う
          form={{ onSubmit: handleSubmit(submit), noValidate: true }}
          footer={
            <>
              <Button type="button" variant="outline" onClick={onClose} disabled={busy}>
                キャンセル
              </Button>
              <Button type="submit" disabled={busy}>
                {busy ? '追加中...' : '追加する'}
              </Button>
            </>
          }
        >
          <FormField
            control={control}
            name="key"
            rules={{
              required: 'key を入力してください',
              // バックエンドの @Pattern と同期。constructor・prototype は
              // react-hook-form の register 内部予約名で、定義化するとキャスト
              // 編集フォームの描画をクラッシュさせるため作成時に拒否する。
              pattern: {
                value: /^(?!constructor$|prototype$)[a-z][a-z0-9_]*$/,
                message:
                  'key は英小文字で始まり、英小文字・数字・アンダースコアのみ使用できます(constructor・prototype は使えません)',
              },
            }}
            render={({ field }) => (
              <FormItem className="gap-1">
                <FormLabel>key</FormLabel>
                <FormControl>
                  <Input type="text" required {...field} />
                </FormControl>
                <FormDescription className="text-xs">
                  英小文字で始まり、英小文字・数字・アンダースコアのみ使用できます(作成後は変更できません)
                </FormDescription>
                <FormMessage />
              </FormItem>
            )}
          />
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
            name="is_public"
            render={({ field: { value, onChange, ...field } }) => (
              <FormItem className="gap-1">
                <Label className="font-normal">
                  <FormControl>
                    <input
                      type="checkbox"
                      checked={value}
                      onChange={event => onChange(event.target.checked)}
                      {...field}
                    />
                  </FormControl>
                  公開する(公開詳細ページに表示)
                </Label>
                <FormMessage />
              </FormItem>
            )}
          />
          <p className="text-sm text-muted-foreground">
            公開区分は作成後に変更できません。変更には削除と再作成が必要です。
          </p>
        </DialogFrame>
      </Form>
    </Dialog>
  );
}
