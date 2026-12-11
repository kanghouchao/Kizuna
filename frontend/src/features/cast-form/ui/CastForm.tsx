'use client';

import { Control, UseFormRegister, useForm, useWatch } from 'react-hook-form';
import { useRouter } from 'next/navigation';
import {
  CastCreateRequest,
  CastFieldDefinitionResponse,
  castFieldDefinitionApi,
} from '@/entities/cast';
import {
  Button,
  Card,
  CardContent,
  CardHeader,
  CardTitle,
  Form,
  FormControl,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  ImageUpload,
  Input,
  Label,
  RegionError,
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
  Textarea,
} from '@/shared/ui';
import { integerRule, useManagedList } from '@/shared/lib';

/** キャストフォームのデータ型 */
export interface CastFormData {
  name: string;
  status: 'ENROLLED' | 'SUSPENDED';
  started_on: string;
  photo_url: string;
  introduction: string;
  age: number | null;
  height: number | null;
  bust: number | null;
  waist: number | null;
  hip: number | null;
  display_order: number;
  // 活きた定義に対応する入力欄のみ登録される（孤児キーは含まれない）
  custom_fields?: Record<string, string>;
}

/** 新規登録の入力を作成 API の本文へ写す。直接登録と応募者からの在籍登録が共有する。 */
export function toCastCreateRequest(data: CastFormData): CastCreateRequest {
  return {
    name: data.name,
    status: data.status,
    started_on: data.started_on,
    photo_url: data.photo_url,
    introduction: data.introduction,
    age: data.age ?? undefined,
    height: data.height ?? undefined,
    bust: data.bust ?? undefined,
    waist: data.waist ?? undefined,
    hip: data.hip ?? undefined,
    display_order: data.display_order ?? undefined,
  };
}

interface CastFormProps {
  /** 編集時の初期データ */
  initialData?: Partial<CastFormData>;
  /** 編集時の既存カスタムフィールド値（活きた定義の分のみ動的欄の初期値に使う。孤児値は描画しない） */
  existingCustomFields?: Record<string, string>;
  onSubmit: (data: CastFormData) => void;
  /** 書き込みの hook の busy。 */
  busy?: boolean;
  /** 版の競合で送信を止めている。入力は残す */
  locked?: boolean;
}

const STATUS_OPTIONS = [
  { value: 'ENROLLED', label: '在籍中' },
  { value: 'SUSPENDED', label: '在籍停止' },
];

/**
 * プロフィールの任意数値欄。いずれもサーバ側は Integer で、noValidate によって原生の step=1 が
 * 執行されなくなったぶんを規則で引き継ぐ。
 *
 * 空欄の valueAsNumber は NaN で、そのまま value に載せるとブラウザが警告を出すため表示だけ
 * 空文字へ戻す。未入力は許すので required は持たない。
 */
function NumericProfileField({
  control,
  name,
  label,
  unit,
}: {
  control: Control<CastFormData>;
  name: 'age' | 'height' | 'bust' | 'waist' | 'hip';
  label: string;
  unit?: string;
}) {
  return (
    <FormField
      control={control}
      name={name}
      rules={{ validate: integerRule(label) }}
      render={({ field }) => (
        <FormItem className="gap-2">
          <FormLabel>{unit ? `${label} (${unit})` : label}</FormLabel>
          <FormControl>
            {/* id は FormControl が持つ。ここで与えると FormLabel の htmlFor と食い違う */}
            <Input
              type="number"
              {...field}
              value={field.value === null || Number.isNaN(field.value) ? '' : field.value}
              onChange={event => field.onChange(event.target.valueAsNumber)}
            />
          </FormControl>
          <FormMessage />
        </FormItem>
      )}
    />
  );
}

export function CastForm({
  initialData,
  existingCustomFields,
  onSubmit,
  busy,
  locked = false,
}: CastFormProps) {
  const router = useRouter();
  const form = useForm<CastFormData>({
    defaultValues: {
      name: '',
      status: 'ENROLLED',
      started_on: new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Tokyo' }).format(new Date()),
      photo_url: '',
      introduction: '',
      age: null,
      height: null,
      bust: null,
      waist: null,
      hip: null,
      display_order: 0,
      ...initialData,
    },
  });
  const { register, handleSubmit, setValue, control } = form;

  const photoUrl = useWatch({ control, name: 'photo_url' });

  // カスタムフィールドの動的欄は編集時のみ表示する（値の入力自体は既存 PUT のまま、
  // 作成時は付与するキャストがまだ無いため定義取得自体を行わない）。
  const isEdit = initialData !== undefined;
  const {
    items: definitions,
    isLoading: isLoadingDefinitions,
    failed: definitionsFailed,
    refetch: refetchDefinitions,
  } = useManagedList<CastFieldDefinitionResponse>(() =>
    isEdit ? castFieldDefinitionApi.list() : Promise.resolve([])
  );

  return (
    <Form {...form}>
      {/* noValidate: 未達の原生制約が生きている限りブラウザが submit の手前で止め、
          我々の文言は永久に描かれない。執行は各 rules が担う */}
      <form onSubmit={handleSubmit(onSubmit)} className="space-y-6" noValidate>
        {!isEdit && (
          <Card>
            <CardHeader>
              <CardTitle role="heading" aria-level={2}>
                在籍
              </CardTitle>
            </CardHeader>
            <CardContent className="space-y-4">
              <FormField
                control={control}
                name="started_on"
                rules={{ required: '入店日を入力してください' }}
                render={({ field }) => (
                  <FormItem>
                    <FormLabel>入店日 *</FormLabel>
                    <FormControl>
                      {/* 入店予定の先行登録もあるため max は設けない */}
                      <Input type="date" required {...field} />
                    </FormControl>
                    <FormMessage />
                  </FormItem>
                )}
              />
              <FormField
                control={control}
                name="status"
                render={({ field }) => (
                  <FormItem>
                    <FormLabel>在籍状態</FormLabel>
                    <Select
                      items={STATUS_OPTIONS}
                      value={field.value}
                      onValueChange={field.onChange}
                    >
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
                  </FormItem>
                )}
              />
            </CardContent>
          </Card>
        )}
        <Card role="region" aria-label="公開プロフィール">
          <CardHeader>
            <CardTitle role="heading" aria-level={2}>
              公開プロフィール
            </CardTitle>
          </CardHeader>
          <CardContent className="space-y-6">
            <p className="text-sm text-muted-foreground">
              公開中かつ在籍中の場合に、公開サイトへ表示される情報です。
            </p>
            <div className="flex gap-8">
              <div className="grid gap-2">
                <Label>写真</Label>
                <ImageUpload
                  purpose="cast-photo"
                  value={photoUrl}
                  onChange={url => setValue('photo_url', url)}
                />
              </div>
              <div className="flex-1 space-y-4">
                <FormField
                  control={control}
                  name="name"
                  rules={{ required: '源氏名を入力してください' }}
                  render={({ field }) => (
                    <FormItem>
                      <FormLabel>源氏名 *</FormLabel>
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
                  rules={{ validate: integerRule('表示順') }}
                  render={({ field }) => (
                    <FormItem className="gap-2">
                      <FormLabel>表示順</FormLabel>
                      <FormControl>
                        <Input
                          type="number"
                          {...field}
                          value={Number.isNaN(field.value) ? '' : field.value}
                          onChange={event => field.onChange(event.target.valueAsNumber)}
                        />
                      </FormControl>
                      <FormMessage />
                    </FormItem>
                  )}
                />
              </div>
            </div>
            <div className="grid grid-cols-1 md:grid-cols-4 gap-6">
              <NumericProfileField control={control} name="age" label="年齢" />
              <NumericProfileField control={control} name="height" label="身長" unit="cm" />
            </div>
            <div className="grid grid-cols-1 md:grid-cols-3 gap-6">
              <NumericProfileField control={control} name="bust" label="バスト" unit="cm" />
              <NumericProfileField control={control} name="waist" label="ウエスト" unit="cm" />
              <NumericProfileField control={control} name="hip" label="ヒップ" unit="cm" />
            </div>
            <div className="grid gap-2">
              <Label htmlFor="introduction">自己紹介</Label>
              <Textarea
                id="introduction"
                rows={4}
                {...register('introduction')}
                placeholder="自己紹介を入力してください..."
              />
            </div>
            {isEdit && !isLoadingDefinitions && !definitionsFailed && (
              <CustomFields
                definitions={definitions.filter(d => d.is_public)}
                existingValues={existingCustomFields}
                register={register}
              />
            )}
          </CardContent>
        </Card>
        {isEdit && (
          <>
            {isLoadingDefinitions ? (
              <p role="status">カスタムフィールドを読み込み中...</p>
            ) : definitionsFailed ? (
              <RegionError
                message="カスタムフィールド定義の取得に失敗しました"
                onRetry={() => void refetchDefinitions()}
              />
            ) : null}
            <Card role="region" aria-label="内部情報">
              <CardHeader>
                <CardTitle role="heading" aria-level={2}>
                  内部情報
                </CardTitle>
              </CardHeader>
              <CardContent className="space-y-4">
                <p className="text-sm text-muted-foreground">
                  店舗内で管理する情報です。公開サイトには表示されません。
                </p>
                {!isLoadingDefinitions && !definitionsFailed && (
                  <CustomFields
                    definitions={definitions.filter(d => !d.is_public)}
                    existingValues={existingCustomFields}
                    register={register}
                  />
                )}
              </CardContent>
            </Card>
          </>
        )}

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

function CustomFields({
  definitions,
  existingValues,
  register,
}: {
  definitions: CastFieldDefinitionResponse[];
  existingValues?: Record<string, string>;
  register: UseFormRegister<CastFormData>;
}) {
  if (definitions.length === 0)
    return <p className="text-sm text-muted-foreground">カスタムフィールドは登録されていません</p>;
  return (
    <div className="space-y-4">
      {definitions.map(definition => {
        const key = definition.key;
        if (key === undefined) return null;
        return (
          <div key={key} className="grid gap-2">
            <Label className="break-all" htmlFor={`cast-custom-field-${key}`}>
              {definition.label}
            </Label>
            <Input
              id={`cast-custom-field-${key}`}
              type="text"
              // 継承プロパティを値として取り込まないよう、所有するキーだけを読む。
              defaultValue={
                existingValues && Object.hasOwn(existingValues, key) ? existingValues[key] : ''
              }
              {...register(`custom_fields.${key}`)}
            />
          </div>
        );
      })}
    </div>
  );
}
