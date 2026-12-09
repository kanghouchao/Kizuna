import { getApiErrorMessage, useVersionedWrite } from '@/shared/lib';
import { notify } from '@/shared/notify';

type CardWriter = Pick<ReturnType<typeof useVersionedWrite>, 'write' | 'reload'>;

/**
 * 一覧のカードがその場で行う書き込み（取消・謝絶）。版の競合ではすぐに取り直す。
 * 取り直しはカードを外さず理由の欄も播き直さないので、書いた理由は残る。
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
