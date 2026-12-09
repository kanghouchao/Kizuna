'use client';

import { validateContactValue } from '../lib/contactValidation';
import { useFieldArray, useForm, useWatch } from 'react-hook-form';
import { useRouter } from 'next/navigation';
import { CustomerCreateRequest, ContactInput } from '@/entities/customer';
import {
  Button,
  Card,
  CardContent,
  CardHeader,
  CardTitle,
  Checkbox,
  Form,
  FormControl,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  Input,
  Label,
  Textarea,
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from '@/shared/ui';

/** 顧客フォームのデータ型 */
export interface CustomerFormData {
  name: string;
  contacts: ContactInput[];
  address: string;
  building_name: string;
  landmark: string;
  classification: string;
  has_pet: boolean;
  usage_areas: string;
  ng_type: string;
  ng_content: string;
}

/** 目印の空文字は明示的な消去として送る。 */
export function toCustomerRequest(data: CustomerFormData): CustomerCreateRequest {
  return {
    name: data.name,
    contacts: data.contacts,

    address: data.address || undefined,
    building_name: data.building_name || undefined,
    landmark: data.landmark,
    classification: data.classification || undefined,
    has_pet: data.has_pet,

    usage_areas: data.usage_areas || undefined,
    ng_type: data.ng_type || undefined,
    ng_content: data.ng_content || undefined,
  };
}

interface CustomerFormProps {
  /** 編集時の初期データ */
  initialData?: Partial<CustomerFormData>;
  creating?: boolean;
  /** フォーム送信時のコールバック */
  onSubmit: (data: CustomerFormData) => void;
  /** 送信から反映の完了まで true。送信ボタンを塞ぐ */
  busy?: boolean;
  /** 版の競合で送れない間 true。送信ボタンを塞ぐが、表示は送信中にしない */
  locked?: boolean;
}

/** 顧客登録・編集フォームコンポーネント */
export function CustomerForm({
  initialData,
  onSubmit,
  busy,
  locked = false,
  creating = false,
}: CustomerFormProps) {
  const router = useRouter();
  const form = useForm<CustomerFormData>({
    defaultValues: {
      name: '',
      contacts: [],

      address: '',
      building_name: '',
      landmark: '',
      classification: '',
      has_pet: false,

      usage_areas: '',
      ng_type: '',
      ng_content: '',
      ...initialData,
    },
  });
  const { register, handleSubmit, control } = form;
  const contacts = useFieldArray({ control, name: 'contacts' });
  const contactValues = useWatch({
    control,
    name: 'contacts',
  });

  return (
    <Form {...form}>
      {/* noValidate: 未達の原生制約が生きている限りブラウザが submit の手前で止め、
          我々の文言は永久に描かれない。執行は各 rules が担う */}
      <form onSubmit={handleSubmit(onSubmit)} className="space-y-6" noValidate>
        {/* 基本情報 */}
        <Card>
          <CardHeader>
            <CardTitle role="heading" aria-level={2}>
              基本情報
            </CardTitle>
          </CardHeader>
          <CardContent>
            <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
              <FormField
                control={control}
                name="name"
                rules={{ required: '名前を入力してください' }}
                render={({ field }) => (
                  <FormItem>
                    <FormLabel>名前 *</FormLabel>
                    <FormControl>
                      <Input type="text" required {...field} />
                    </FormControl>
                    <FormMessage />
                  </FormItem>
                )}
              />
              <div className="grid gap-2">
                <Label htmlFor="classification">区分</Label>
                <Input id="classification" type="text" {...register('classification')} />
              </div>
            </div>
          </CardContent>
        </Card>

        {creating && (
          <Card>
            <CardHeader>
              <CardTitle role="heading" aria-level={2}>
                連絡先
              </CardTitle>
            </CardHeader>
            <CardContent className="space-y-4">
              <p className="text-sm text-muted-foreground">
                登録は任意です。優先指定は登録後の顧客編集で選べます。入力だけでは本人確認や連絡の許可になりません。
              </p>
              {contacts.fields.map((contact, index) => (
                <div key={contact.id} className="grid grid-cols-[8rem_1fr_auto] items-start gap-4">
                  <FormField
                    control={control}
                    name={`contacts.${index}.type`}
                    render={({ field }) => (
                      <FormItem>
                        <FormLabel>種類</FormLabel>
                        <Select
                          value={field.value}
                          onValueChange={field.onChange}
                          items={{ PHONE: '電話', EMAIL: 'メール', LINE: 'LINE ID' }}
                        >
                          <FormControl>
                            <SelectTrigger ref={field.ref}>
                              <SelectValue />
                            </SelectTrigger>
                          </FormControl>
                          <SelectContent>
                            <SelectItem value="PHONE">電話</SelectItem>
                            <SelectItem value="EMAIL">メール</SelectItem>
                            <SelectItem value="LINE">LINE ID</SelectItem>
                          </SelectContent>
                        </Select>
                      </FormItem>
                    )}
                  />
                  <FormField
                    control={control}
                    name={`contacts.${index}.value`}
                    rules={{
                      required: '連絡先を入力してください',
                      maxLength: { value: 320, message: '320文字以内で入力してください' },
                      validate: value =>
                        validateContactValue(value, form.getValues(`contacts.${index}.type`)),
                    }}
                    render={({ field }) => (
                      <FormItem>
                        <FormLabel>連絡先の値</FormLabel>
                        <FormControl>
                          <Input
                            {...field}
                            type={
                              contactValues?.[index]?.type === 'EMAIL'
                                ? 'email'
                                : contactValues?.[index]?.type === 'PHONE'
                                  ? 'tel'
                                  : 'text'
                            }
                            required
                          />
                        </FormControl>
                        <FormMessage />
                      </FormItem>
                    )}
                  />
                  <Button
                    type="button"
                    variant="outline"
                    className="mt-6"
                    onClick={() => contacts.remove(index)}
                  >
                    取り消す
                  </Button>
                </div>
              ))}
              <Button
                type="button"
                variant="outline"
                disabled={contacts.fields.length >= 100}
                onClick={() => contacts.append({ type: 'PHONE', value: '' })}
              >
                連絡先を追加
              </Button>
            </CardContent>
          </Card>
        )}

        {/* 住所 */}
        <Card>
          <CardHeader>
            <CardTitle role="heading" aria-level={2}>
              住所
            </CardTitle>
          </CardHeader>
          <CardContent>
            <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
              <div className="grid gap-2">
                <Label htmlFor="address">住所</Label>
                <Input id="address" type="text" {...register('address')} />
              </div>
              <FormField
                control={control}
                name="landmark"
                rules={{
                  maxLength: { value: 255, message: '目印は255文字以内で入力してください' },
                }}
                render={({ field }) => (
                  <FormItem>
                    <FormLabel>目印</FormLabel>
                    <FormControl>
                      <Input {...field} />
                    </FormControl>
                    <FormMessage />
                  </FormItem>
                )}
              />
              <div className="grid gap-2">
                <Label htmlFor="building_name">建物名</Label>
                <Input id="building_name" type="text" {...register('building_name')} />
              </div>
              <div className="grid gap-2">
                <Label htmlFor="usage_areas">利用エリア</Label>
                <Input id="usage_areas" type="text" {...register('usage_areas')} />
              </div>
              <FormField
                control={control}
                name="has_pet"
                render={({ field }) => (
                  <FormItem className="flex flex-row items-center gap-2 self-end pb-2">
                    <FormControl>
                      <Checkbox
                        checked={field.value}
                        onCheckedChange={value => field.onChange(value === true)}
                      />
                    </FormControl>
                    <FormLabel className="font-medium">ペットあり</FormLabel>
                  </FormItem>
                )}
              />
            </div>
          </CardContent>
        </Card>

        {/* NG 情報 */}
        <Card>
          <CardHeader>
            <CardTitle role="heading" aria-level={2}>
              NG 情報
            </CardTitle>
          </CardHeader>
          <CardContent className="space-y-6">
            <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
              <div className="grid gap-2">
                <Label htmlFor="ng_type">NG タイプ</Label>
                <Input
                  id="ng_type"
                  type="text"
                  placeholder="注意・禁止など"
                  {...register('ng_type')}
                />
              </div>
            </div>
            <div className="grid gap-2">
              <Label htmlFor="ng_content">NG 内容</Label>
              <Textarea id="ng_content" rows={3} {...register('ng_content')} />
            </div>
          </CardContent>
        </Card>

        {/* ボタン */}
        <div className="flex justify-end gap-4">
          <Button type="button" variant="outline" onClick={() => router.back()}>
            キャンセル
          </Button>
          <Button type="submit" disabled={busy || locked}>
            {busy ? '保存中...' : '保存する'}
          </Button>
        </div>
      </form>
    </Form>
  );
}
