import { getApiErrorMessage, type WriteFailure } from '@/shared/lib';
import { notify } from '@/shared/notify';

/** 連絡先の書き込みの失敗。版の競合と 404 は一覧を取り直した旨を、それ以外は失敗を案内する。 */
export const contactFailure = (fallback: string) => (error: unknown, kind: WriteFailure) => {
  if (kind === 'conflict')
    notify.warning(getApiErrorMessage(error, '他の操作で更新されたため一覧を取り直しました'));
  else if (kind === 'notFound')
    notify.warning(getApiErrorMessage(error, '連絡先が見つからないため一覧を取り直しました'));
  else notify.error(getApiErrorMessage(error, fallback));
};
