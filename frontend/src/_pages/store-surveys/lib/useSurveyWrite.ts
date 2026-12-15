import { useState } from 'react';
import { useStoreContext } from '@/entities/user';
import { SurveyCommand, WriteResponse, surveyApi } from '@/entities/survey';
import {
  type Destination,
  isBadRequest,
  isConflict,
  isNotFound,
  isPreconditionFailed,
  memoryOperationStore,
  useOperation,
} from '@/shared/lib';
import { accessError } from '../ui/surveyUi';

/**
 * アンケートの書き込み。操作名を画面ごとに分けないので、結果不明の操作はどのアンケート画面に
 * 移っても同じ要求で再確認できる。
 * 成功の後は destinationOf が結果から選んだ画面へ移り、onDone は遷移以外の反映を持つ。
 */
export function useSurveyWrite(
  destinationOf: (result: WriteResponse) => Destination | null,
  onDone?: (result: WriteResponse) => void
) {
  const operation = useOperation('surveys', {
    storeId: useStoreContext().currentStoreId,
    store: memoryOperationStore,
    send: surveyApi.write,
  });
  const pending = operation.pending;
  const [conflict, setConflict] = useState(false);
  const [missing, setMissing] = useState(false);
  const [denied, setDenied] = useState<string | null>(null);
  const options = {
    success: 'アンケートの操作を記録しました',
    failure: '操作結果が確認できません',
    onSuccess: (result: WriteResponse) => {
      setConflict(false);
      setMissing(false);
      onDone?.(result);
    },
    successTo: destinationOf,
    onFailure: (error: unknown) => {
      const denial = accessError(error);
      // 412 は読んだ版が古いこと、409 は状態の変化。どちらも読み直してから操作し直させる
      const stale = isPreconditionFailed(error) || isConflict(error);
      if (denial) setDenied(denial);
      else if (isBadRequest(error) || stale || isNotFound(error)) {
        setConflict(stale);
        setMissing(isNotFound(error));
      }
    },
  };
  return {
    pending,
    uncertain: pending?.phase === 'unknown',
    busy: operation.busy,
    /** 送信中か、結果不明の操作が残っている間は新しい操作を送らない。 */
    blocked: operation.busy || pending !== null,
    denied,
    deny: setDenied,
    conflict,
    missing,
    /** 読み直しを終えたら 412・409・404 の案内を消す。 */
    settle: () => {
      setConflict(false);
      setMissing(false);
    },
    submit: async (command: SurveyCommand) => {
      if (!denied) await operation.start(command, options);
    },
    replay: async () => {
      if (!denied) await operation.replay(options);
    },
  };
}

export type SurveyWrite = ReturnType<typeof useSurveyWrite>;
