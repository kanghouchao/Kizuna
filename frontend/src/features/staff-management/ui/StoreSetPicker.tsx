'use client';

import { useId, type ComponentProps, type Ref } from 'react';
import { AuthorizedStore } from '@/entities/user';
import { StoreChecklist } from './StoreChecklist';

/** 組へ付ける id と誤りの関連付け。FormControl で包むと差し込まれる。 */
interface StoreSetPickerProps extends Pick<
  ComponentProps<'div'>,
  'id' | 'aria-describedby' | 'aria-invalid'
> {
  label?: string;
  stores: AuthorizedStore[];
  isLoading: boolean;
  failed: boolean;
  onReload: () => void;
  storeIds: number[];
  onChange: (storeIds: number[]) => void;
  /** 誤りの焦点を受ける先。handleSubmit と setError は登録済みの ref を焦点にする。 */
  ref?: Ref<HTMLElement>;
}

/** 授権の店舗集合を店舗の個別選択で編集する。全選択はその時点の店舗を選ぶだけで、空の集合も選べる。 */
export function StoreSetPicker({
  label = '担当店舗',
  stores,
  isLoading,
  failed,
  onReload,
  storeIds,
  onChange,
  ref,
  ...group
}: StoreSetPickerProps) {
  const labelId = useId();

  return (
    <div {...group} role="group" aria-labelledby={labelId} className="space-y-2">
      <span id={labelId} className="block text-sm font-medium text-foreground">
        {label}
      </span>
      <StoreChecklist
        stores={stores}
        isLoading={isLoading}
        failed={failed}
        onReload={onReload}
        storeIds={storeIds}
        onChange={onChange}
        ref={ref}
      />
    </div>
  );
}
