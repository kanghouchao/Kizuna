'use client';

import { useEffect, useState } from 'react';
import { useForm, useWatch } from 'react-hook-form';
import {
  BENEFIT_RULE_TYPE_OPTIONS,
  BenefitRuleCreateRequest,
  BenefitRuleResponse,
  BenefitRuleRepeatPolicy,
  BenefitRuleStoreScopeType,
  BenefitRuleType,
  benefitRuleApi,
  benefitRuleRepeatPolicyOptionsFor,
} from '@/entities/benefit-rule';
import { AuthorizedStore } from '@/entities/user';
import { getApiErrorMessage, integerRule, useResource, useVersionedWrite } from '@/shared/lib';
import { notify } from '@/shared/notify';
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
  RegionError,
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
  VersionConflictNotice,
} from '@/shared/ui';
import { BenefitRuleStorePicker } from './BenefitRuleStorePicker';

interface BenefitRuleFormValues {
  name: string;
  type: BenefitRuleType;
  store_scope_type: BenefitRuleStoreScopeType;
  store_ids: number[];
  effective_from: string;
  effective_until: string;
  grant_validity_days: string;
  repeat_policy: BenefitRuleRepeatPolicy;
  points: string;
  referrer_points: string;
  referred_points: string;
}

const EMPTY_FORM: BenefitRuleFormValues = {
  name: '',
  type: 'VISIT',
  store_scope_type: 'ALL_STORES',
  store_ids: [],
  effective_from: '',
  effective_until: '',
  grant_validity_days: '',
  repeat_policy: 'EVERY_TIME',
  points: '',
  referrer_points: '',
  referred_points: '',
};

interface BenefitRuleFormModalProps {
  onClose: () => void;
  /** 編集対象の規則 id。null なら新規作成。 */
  editingId: number | null;
  /** 保存成功後に呼ばれる（一覧の再取得用）。 */
  onSaved: () => void;
  stores: AuthorizedStore[];
  storesLoading: boolean;
  storesFailed: boolean;
  onReloadStores: () => void;
}

/** 空欄は「値なし」。数値欄は空のまま送ると 0 と区別できないので null へ畳む。 */
function optionalNumber(raw: string): number | null {
  return raw.trim() === '' ? null : Number(raw);
}

function optionalText(raw: string): string | null {
  return raw.trim() === '' ? null : raw;
}

/**
 * 特典規則の新規作成・編集モーダル。開いたときだけ mount される前提で、編集フォームの中身
 * （店舗 ID の列挙と version）は mount 時に id で個別取得する。
 *
 * 種別は作成時にしか選べない。付与済みの仕訳が規則を指し返した後に種別を翻すと、記帳済みの
 * 付与の取消方法が遡って変わるため、更新の要求型に type は存在しない。
 */
export function BenefitRuleFormModal({
  onClose: handleClosed,
  editingId,
  onSaved,
  stores,
  storesLoading,
  storesFailed,
  onReloadStores,
}: BenefitRuleFormModalProps) {
  const [open, setOpen] = useState(true);
  const onClose = () => setOpen(false);
  const {
    data: editingRule,
    isLoading: detailLoading,
    failure: detailFailure,
    reload: reloadEditingRule,
  } = useResource(editingId === null ? null : () => benefitRuleApi.get(editingId), [editingId]);

  const form = useForm<BenefitRuleFormValues>({ defaultValues: EMPTY_FORM });
  const { control, handleSubmit, reset, setValue } = form;
  const writer = useVersionedWrite(reloadEditingRule);
  const { busy } = writer;

  const type = useWatch({ control, name: 'type' });
  const storeScopeType = useWatch({ control, name: 'store_scope_type' });
  const storeIds = useWatch({ control, name: 'store_ids' });
  const repeatPolicy = useWatch({ control, name: 'repeat_policy' });

  // 届いた詳細をフォームへ移し終えたか。移した相手を持つのは、利用者が読み込み直して届く
  // 別の詳細も同じ経路で載せ直すため
  const [seededRule, setSeededRule] = useState<BenefitRuleResponse | null>(null);

  useEffect(() => {
    if (editingRule !== null && editingRule !== seededRule) {
      reset({
        name: editingRule.name ?? '',
        type: editingRule.type ?? 'VISIT',
        store_scope_type: editingRule.store_scope_type ?? 'ALL_STORES',
        store_ids: editingRule.store_ids ?? [],
        effective_from: editingRule.effective_from ?? '',
        effective_until: editingRule.effective_until ?? '',
        grant_validity_days: editingRule.grant_validity_days?.toString() ?? '',
        repeat_policy: editingRule.repeat_policy ?? 'EVERY_TIME',
        points: editingRule.points?.toString() ?? '',
        referrer_points: editingRule.referrer_points?.toString() ?? '',
        referred_points: editingRule.referred_points?.toString() ?? '',
      });
      setSeededRule(editingRule);
    }
  }, [editingRule, seededRule, reset]);

  // 発火事象が店舗文脈を持たないログイン規則は全店舗しか取れない。サーバも拒むが、
  // 選べる形で見せてから撥ねるより、選択肢ごと畳む
  useEffect(() => {
    if (type === 'LOGIN' && storeScopeType !== 'ALL_STORES') {
      setValue('store_scope_type', 'ALL_STORES');
      setValue('store_ids', []);
    }
  }, [type, storeScopeType, setValue]);

  // 重複可否は種別が取れる値に絞る（紹介は毎回のみ、ログインは毎回を取れない）。選べる形で見せて
  // からサーバに撥ねさせるより選択肢ごと畳み、種別を切り替えた瞬間に外れた値はその種別の既定値へ戻す
  const repeatPolicyOptions = benefitRuleRepeatPolicyOptionsFor(type);
  useEffect(() => {
    if (!repeatPolicyOptions.some(o => o.value === repeatPolicy)) {
      setValue('repeat_policy', repeatPolicyOptions[0].value);
    }
  }, [repeatPolicyOptions, repeatPolicy, setValue]);

  // 404 は何度押しても取れないので再試行を出さない（削除の口は無いが、消えた店舗を
  // 参照する古いリンク等で届きうる）。読めなかっただけの失敗とは提示の形を分ける。
  const ruleMissing = detailFailure === 'notFound';

  // 編集モードで詳細が未着のうちは保存させない。先に欄を出すと、その 1 回の描画が空のまま
  // 残り「店舗が 1 つも選ばれていない」に見える
  const editingLoading =
    editingId !== null && (detailLoading || editingRule === null || seededRule !== editingRule);

  const isReferral = type === 'REFERRAL';
  const showForm = detailFailure === null && !editingLoading;

  const submit = async (values: BenefitRuleFormValues) => {
    const payload: Omit<BenefitRuleCreateRequest, 'type'> = {
      name: values.name,
      store_scope_type: values.store_scope_type,
      store_ids: values.store_scope_type === 'SPECIFIC_STORES' ? values.store_ids : [],
      effective_from: optionalText(values.effective_from),
      effective_until: optionalText(values.effective_until),
      grant_validity_days: optionalNumber(values.grant_validity_days),
      repeat_policy: values.repeat_policy,
      points: isReferral ? null : optionalNumber(values.points),
      referrer_points: isReferral ? optionalNumber(values.referrer_points) : null,
      referred_points: isReferral ? optionalNumber(values.referred_points) : null,
    };
    const version = editingRule?.version;
    if (editingId !== null && version === undefined) return;
    const outcome = await writer.write(
      (): Promise<BenefitRuleResponse> =>
        editingId !== null && version !== undefined
          ? benefitRuleApi.update(editingId, payload, version)
          : benefitRuleApi.create({ ...payload, type: values.type }),
      {
        success: editingId !== null ? '特典規則を更新しました' : '特典規則を作成しました',
        failure: (error, kind) => {
          // 新規作成の 409 は版の食い違いではないので、サーバの理由をそのまま出す
          if (kind === 'conflict' && editingId !== null) {
            notify.warning(
              '他の管理者が更新したため保存できませんでした。入力中の内容は画面に残しています'
            );
          } else {
            notify.error(getApiErrorMessage(error, '特典規則の保存に失敗しました'));
          }
        },
        onSuccess: () => {
          onSaved();
          onClose();
        },
        // 競合した規則は一覧側の内容も変わりうるので、一覧も取り直させる
        onFailure: (_, kind) => {
          if (kind === 'conflict') onSaved();
        },
        form,
      }
    );
    // 新規作成には読み込み直す対象が無いので、競合をその場で畳んで入力のまま送り直せるようにする
    if (outcome === 'conflict' && editingId === null) await writer.reload();
  };

  return (
    <Dialog
      open={open}
      onOpenChangeComplete={next => {
        if (!next) handleClosed();
      }}
      onOpenChange={next => {
        // 送信中は閉じさせない。閉じると unmount で busy が消え、開き直した複製から
        // 二重送信できてしまう。競合中は送信していないので閉じられる
        if (!next && !busy) onClose();
      }}
    >
      <Form {...form}>
        <DialogFrame
          size="md"
          title={editingId === null ? '特典規則を作成' : '特典規則を編集'}
          form={showForm ? { onSubmit: handleSubmit(submit), noValidate: true } : undefined}
          footer={
            detailFailure !== null ? (
              <Button type="button" variant="outline" onClick={onClose}>
                閉じる
              </Button>
            ) : showForm ? (
              <>
                <Button type="button" variant="outline" onClick={onClose} disabled={busy}>
                  キャンセル
                </Button>
                <Button type="submit" disabled={busy || writer.conflict}>
                  {busy ? '保存中...' : '保存する'}
                </Button>
              </>
            ) : undefined
          }
        >
          {detailFailure !== null ? (
            ruleMissing ? (
              <p className="text-sm text-muted-foreground">この特典規則は見つかりませんでした。</p>
            ) : (
              <RegionError
                message="特典規則の取得に失敗しました"
                onRetry={() => void writer.reload()}
              />
            )
          ) : editingLoading ? (
            <p className="text-sm text-muted-foreground">読み込み中...</p>
          ) : (
            <>
              <FormField
                control={control}
                name="name"
                rules={{
                  required: '規則名を入力してください',
                  maxLength: { value: 100, message: '規則名は 100 文字以内で入力してください' },
                }}
                render={({ field }) => (
                  <FormItem className="gap-1">
                    <FormLabel>規則名</FormLabel>
                    <FormControl>
                      <Input type="text" required {...field} />
                    </FormControl>
                    <FormMessage />
                  </FormItem>
                )}
              />
              <FormField
                control={control}
                name="type"
                render={({ field }) => (
                  <FormItem className="gap-1">
                    <FormLabel>種別</FormLabel>
                    <Select
                      items={BENEFIT_RULE_TYPE_OPTIONS}
                      value={field.value}
                      onValueChange={v => field.onChange(v as BenefitRuleType)}
                      // 種別で点数の欄が入れ替わる。応答を待つ間に隠れた欄の誤りは誰にも見えない
                      disabled={editingId !== null || busy}
                      required
                    >
                      <FormControl>
                        <SelectTrigger className="w-full" ref={field.ref}>
                          <SelectValue />
                        </SelectTrigger>
                      </FormControl>
                      <SelectContent>
                        {BENEFIT_RULE_TYPE_OPTIONS.map(o => (
                          <SelectItem key={o.value} value={o.value}>
                            {o.label}
                          </SelectItem>
                        ))}
                      </SelectContent>
                    </Select>
                    <FormDescription className="text-xs">
                      作成後は変更できません（記帳済みの付与の取消方法が種別から導かれるため）
                    </FormDescription>
                    <FormMessage />
                  </FormItem>
                )}
              />
              {type === 'LOGIN' ? (
                <div>
                  <span className="mb-1 block text-sm font-medium text-foreground">適用店舗</span>
                  <p className="text-sm text-muted-foreground">
                    全店舗（ログインは店舗での事象ではないため、店舗集合で絞れません）
                  </p>
                </div>
              ) : (
                <BenefitRuleStorePicker
                  stores={stores}
                  isLoading={storesLoading}
                  failed={storesFailed}
                  onReload={onReloadStores}
                  storeScopeType={storeScopeType}
                  storeIds={storeIds}
                  onChange={next => {
                    setValue('store_scope_type', next.storeScopeType);
                    setValue('store_ids', next.storeIds);
                  }}
                />
              )}
              <div className="grid grid-cols-2 gap-3">
                <FormField
                  control={control}
                  name="effective_from"
                  render={({ field }) => (
                    <FormItem className="gap-1">
                      <FormLabel>適用開始日</FormLabel>
                      <FormControl>
                        <Input type="date" {...field} />
                      </FormControl>
                      <FormMessage />
                    </FormItem>
                  )}
                />
                <FormField
                  control={control}
                  name="effective_until"
                  render={({ field }) => (
                    <FormItem className="gap-1">
                      <FormLabel>適用終了日</FormLabel>
                      <FormControl>
                        <Input type="date" {...field} />
                      </FormControl>
                      <FormDescription className="text-xs">
                        空欄は常設（発火の窓を設けない）
                      </FormDescription>
                      <FormMessage />
                    </FormItem>
                  )}
                />
              </div>
              <FormField
                control={control}
                name="grant_validity_days"
                rules={{
                  min: { value: 1, message: '有効期間は 1 日以上で入力してください' },
                  validate: { integer: integerRule('付与ポイントの有効期間') },
                }}
                render={({ field }) => (
                  <FormItem className="gap-1">
                    <FormLabel>付与ポイントの有効期間（日）</FormLabel>
                    <FormControl>
                      <Input type="number" min={1} {...field} />
                    </FormControl>
                    <FormDescription className="text-xs">空欄は無期限</FormDescription>
                    <FormMessage />
                  </FormItem>
                )}
              />
              <FormField
                control={control}
                name="repeat_policy"
                render={({ field }) => (
                  <FormItem className="gap-1">
                    <FormLabel>重複可否</FormLabel>
                    <Select
                      items={repeatPolicyOptions}
                      value={field.value}
                      onValueChange={v => field.onChange(v as BenefitRuleRepeatPolicy)}
                      disabled={repeatPolicyOptions.length === 1}
                      required
                    >
                      <FormControl>
                        <SelectTrigger className="w-full" ref={field.ref}>
                          <SelectValue />
                        </SelectTrigger>
                      </FormControl>
                      <SelectContent>
                        {repeatPolicyOptions.map(o => (
                          <SelectItem key={o.value} value={o.value}>
                            {o.label}
                          </SelectItem>
                        ))}
                      </SelectContent>
                    </Select>
                    {isReferral && (
                      <FormDescription className="text-xs">
                        紹介規則は毎回のみです（紹介者は紹介した人数ぶん受益し、一回性は被紹介者の初回受注が担います）
                      </FormDescription>
                    )}
                    {type === 'LOGIN' && (
                      <FormDescription className="text-xs">
                        ログイン規則は毎回を取れません（認証の反復で無限に受益できるため）。一日一回はグループ時間帯の暦日で数えます
                      </FormDescription>
                    )}
                    <FormMessage />
                  </FormItem>
                )}
              />
              {isReferral ? (
                <div className="grid grid-cols-2 gap-3">
                  <FormField
                    control={control}
                    name="referrer_points"
                    rules={{
                      required: '紹介者点数を入力してください',
                      min: { value: 1, message: '紹介者点数は 1 以上で入力してください' },
                      validate: { integer: integerRule('紹介者点数') },
                    }}
                    render={({ field }) => (
                      <FormItem className="gap-1">
                        <FormLabel>紹介者点数</FormLabel>
                        <FormControl>
                          <Input type="number" min={1} required {...field} />
                        </FormControl>
                        <FormMessage />
                      </FormItem>
                    )}
                  />
                  <FormField
                    control={control}
                    name="referred_points"
                    rules={{
                      required: '被紹介者点数を入力してください',
                      min: { value: 1, message: '被紹介者点数は 1 以上で入力してください' },
                      validate: { integer: integerRule('被紹介者点数') },
                    }}
                    render={({ field }) => (
                      <FormItem className="gap-1">
                        <FormLabel>被紹介者点数</FormLabel>
                        <FormControl>
                          <Input type="number" min={1} required {...field} />
                        </FormControl>
                        <FormMessage />
                      </FormItem>
                    )}
                  />
                </div>
              ) : (
                <FormField
                  control={control}
                  name="points"
                  rules={{
                    required: '付与ポイントを入力してください',
                    min: { value: 1, message: '付与ポイントは 1 以上で入力してください' },
                    validate: { integer: integerRule('付与ポイント') },
                  }}
                  render={({ field }) => (
                    <FormItem className="gap-1">
                      <FormLabel>付与ポイント</FormLabel>
                      <FormControl>
                        <Input type="number" min={1} required {...field} />
                      </FormControl>
                      <FormMessage />
                    </FormItem>
                  )}
                />
              )}
              {writer.conflict && editingId !== null && (
                <VersionConflictNotice busy={busy} onLoad={() => void writer.reload()} />
              )}
            </>
          )}
        </DialogFrame>
      </Form>
    </Dialog>
  );
}
