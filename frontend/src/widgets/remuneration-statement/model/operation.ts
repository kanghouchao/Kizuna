import type { AxiosRequestConfig } from 'axios';
import { remunerationApi } from '../api';
import type { Bonus, Guarantee } from './types';
import { memoryOperationStore, useOperation } from '@/shared/lib';

// 登録は本人の時間線の版、訂正・取消は記録の行の版（item.version）を If-Match に送る。
export type EditTarget =
  | { kind: 'guarantee'; item?: undefined; cancel?: undefined; timelineVersion: number }
  | { kind: 'guarantee'; item: Guarantee; cancel?: boolean }
  | { kind: 'bonus'; item?: Bonus; cancel?: boolean };
export interface EditValues {
  date: string;
  amount: number | undefined;
  stopped: boolean;
  reason: string;
  correction_reason: string;
}
export interface Operation {
  personId: number;
  personName: string;
  target: EditTarget;
  values: EditValues;
}

/** 保証・ボーナスの書き込みは本人・店舗ごとに一つ。金額・理由はブラウザの永続領域に置かない。 */
export function useRemunerationOperation(storeId: string | undefined) {
  return useOperation<Operation, void>('remuneration', {
    storeId,
    store: memoryOperationStore,
    send,
  });
}

async function send(
  { personId, target, values }: Operation,
  requestId: string,
  config: AxiosRequestConfig
) {
  const reason = values.reason.trim();
  if (target.cancel && target.item) {
    const body = { reason, request_id: requestId };
    if (target.kind === 'guarantee')
      await remunerationApi.cancelGuarantee(target.item.id, target.item.version, body, config);
    else await remunerationApi.cancelBonus(target.item.id, target.item.version, body, config);
  } else if (target.kind === 'guarantee') {
    const body = {
      effective_from: values.date,
      state: values.stopped ? ('STOPPED' as const) : ('ACTIVE' as const),
      daily_amount: values.stopped ? null : (values.amount ?? 0),
      reason,
      request_id: requestId,
    };
    if (target.item)
      await remunerationApi.correctGuarantee(
        target.item.id,
        target.item.version,
        { ...body, correction_reason: values.correction_reason.trim() },
        config
      );
    else await remunerationApi.createGuarantee(personId, target.timelineVersion, body, config);
  } else {
    const body = {
      award_date: values.date,
      amount: values.amount ?? 0,
      reason,
      request_id: requestId,
    };
    if (target.item)
      await remunerationApi.correctBonus(
        target.item.id,
        target.item.version,
        { ...body, correction_reason: values.correction_reason.trim() },
        config
      );
    else await remunerationApi.createBonus(personId, body, config);
  }
}
