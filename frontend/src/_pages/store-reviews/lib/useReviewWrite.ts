import { useState } from 'react';
import { useStoreContext } from '@/entities/user';
import { Review, ReviewCommand, ReviewWriteResponse, reviewApi } from '@/entities/content/review';
import {
  type Destination,
  isConflict,
  isNotFound,
  isPreconditionFailed,
  memoryOperationStore,
  useOperation,
} from '@/shared/lib';
import { accessError } from '../ui/reviewErrors';

/**
 * 口コミの書込み。結果不明の操作はタブ内のメモリに（操作名・本人・店舗）ごとに一つ残るので、
 * 一覧・詳細・受付・訂正のどの画面からも同じ要求で結果を確認できる。
 * 成功の後は destinationOf が結果の口コミから選んだ画面へ移り、onDone は遷移以外の反映を持つ。
 */
export function useReviewWrite(
  destinationOf: (review: Review) => Destination | null,
  onDone?: (review: Review) => void
) {
  const storeId = useStoreContext().currentStoreId;
  const operation = useOperation('reviews', {
    storeId,
    store: memoryOperationStore,
    send: reviewApi.write,
  });
  const pending = operation.pending;
  const [denied, setDenied] = useState<string | null>(null);
  const [conflict, setConflict] = useState(false);
  const [missing, setMissing] = useState(false);
  const options = (command: ReviewCommand) => ({
    success: '口コミの操作を記録しました',
    failure: '口コミの操作結果が確認できません',
    onSuccess: (result: ReviewWriteResponse) => {
      setDenied(null);
      setConflict(false);
      setMissing(false);
      onDone?.(result.review);
    },
    successTo: (result: ReviewWriteResponse) => destinationOf(result.review),
    // 照会を返すので、照会が終わるまで busy が残る
    onFailure: async (error: unknown) => {
      // 受付は表示中の口コミを持たないので、409（関連受注の状態）は入力を残したまま応答の文言で伝える。
      if (isPreconditionFailed(error) || (isConflict(error) && command.kind !== 'CREATE'))
        setConflict(true);
      let deniedReason = accessError(error);
      let reviewMissing = false;
      if (isNotFound(error)) {
        // 受付の 404 は関連受注の不在。訂正は元の口コミと関連受注のどちらが無いかを照会で分ける
        reviewMissing = command.kind !== 'CREATE';
        if (command.kind === 'CORRECT') {
          try {
            await reviewApi.get(command.id);
            reviewMissing = false;
          } catch (lookupError) {
            reviewMissing = isNotFound(lookupError);
            deniedReason = accessError(lookupError);
          }
        }
      }
      if (reviewMissing) setMissing(true);
      if (deniedReason !== null) setDenied(deniedReason);
    },
  });
  return {
    pending,
    uncertain: pending?.phase === 'unknown',
    /** 送信中か、結果不明の操作が残っている間は新しい操作を送らない。 */
    blocked: operation.busy || pending !== null,
    busy: operation.busy,
    denied,
    conflict,
    missing,
    submit: async (command: ReviewCommand) => {
      await operation.start(command, options(command));
    },
    replay: async () => {
      // 失敗の後の照会に送った内容が要るので、送る前に取っておく
      if (pending) await operation.replay(options(pending.payload));
    },
    clearConflict: () => setConflict(false),
  };
}
