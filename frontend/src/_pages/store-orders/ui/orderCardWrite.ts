import { useState } from 'react';
import { getApiErrorMessage, useVersionedWrite } from '@/shared/lib';
import { notify } from '@/shared/notify';

type CardWriter = Pick<ReturnType<typeof useVersionedWrite>, 'write' | 'reload'>;

/**
 * 一覧のカードがその場で行う書き込み（取消・謝絶）。版の競合ではすぐに取り直す。
 * 書いた理由は一覧の側が持つので（useReasonDrafts）、取り直しでカードが外れても残る。
 * 競合以外の失敗は、サーバが対処方法を含む文言を返す。汎用文言に潰さない。
 */
export async function writeFromCard(
  writer: CardWriter,
  send: () => Promise<void>,
  messages: { success: string; conflict: string; failure: string }
): Promise<void> {
  const outcome = await writer.write(send, {
    success: messages.success,
    failure: (error, kind) =>
      kind === 'conflict'
        ? notify.warning(messages.conflict)
        : notify.error(getApiErrorMessage(error, messages.failure)),
  });
  if (outcome === 'conflict') await writer.reload();
}

/**
 * 行ごとの書きかけの理由。理由の入力を開いているかもこれが表す（未着手の行は持たない）。
 * カードは一覧の取得失敗で外れるので一覧の側で持ち、同じ行が戻れば続きから書ける。
 */
export function useReasonDrafts() {
  const [drafts, setDrafts] = useState<Record<string, string>>({});
  const change = (id: string, reason: string | null) =>
    setDrafts(previous => {
      const rest = Object.fromEntries(Object.entries(previous).filter(([key]) => key !== id));
      return reason === null ? rest : { ...rest, [id]: reason };
    });
  return { drafts, change };
}
