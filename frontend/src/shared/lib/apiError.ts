import { get, type ErrorOption } from 'react-hook-form';

/**
 * 画面が持っているデータでは要求を組めないときの失敗。後端まで行かずにここで止める。
 *
 * <p>応答 DTO の項目はすべて可選なので、識別子を `?? ''` で素通しすると単数の操作が一覧の URI
 * へ飛ぶ。届いた先の 404/405 は「保存に失敗しました」と見分けが付かず、原因が画面側にあることも
 * 消える。文言は {@link getApiErrorMessage} がそのまま出す。
 */
export class ClientDataError extends Error {}

/**
 * 識別子を取り出す。無いまま使わせない。URI へ載せる分は api アダプタの内側で解き、画面側は
 * 可選のまま渡す — 発生源は応答 DTO とアダプタの幅の食い違いなので、そこで殺す。
 *
 * <p>取れないのは応答が壊れているか画面が古いときだけなので、復旧は読み直しである。
 */
export function requireId(id: string | undefined, label: string): string {
  if (!id) {
    throw new ClientDataError(`${label}の識別子が取得できていません。画面を読み直してください`);
  }
  return id;
}

// バックエンドのエラーレスポンス（{ error } または { message }）から表示用メッセージを取り出す。
// 各ページ・フォームで同型の抽出ロジックを複製しないこと（漂流の実績あり）。
export function getApiErrorMessage(error: unknown, fallback: string): string {
  // 自分で投げた失敗は文言そのものが宛先。後端の応答を探しに行っても何も無い
  if (error instanceof ClientDataError) return error.message;
  if (error && typeof error === 'object' && 'response' in error) {
    const data = (error as { response?: { data?: { error?: string; message?: string } } }).response
      ?.data;
    if (typeof data?.error === 'string') return data.error;
    if (typeof data?.message === 'string') return data.message;
  }
  return fallback;
}

/**
 * 要求は正しいが、保存済みのデータと両立しない（409）か。値の重複のように取り直しても変わらない拒否が多いので、
 * 画面が見せているもの（前提の対象の版、試算の条件、同じ一覧の別の行）が変わったと分かる書き込みだけが、
 * これで見分けて取り直す。表示中の対象そのものの版の食い違いは 412（isPreconditionFailed）。
 */
export function isConflict(error: unknown): boolean {
  return statusOf(error) === 409;
}

/**
 * 対象が存在しない（404）か。「見つからない」と「取得そのものの失敗」を同じ表示に潰さないために使う。
 * 潰すと、瞬断で消えたように見える画面から利用者が再試行できなくなる。
 */
export function isNotFound(error: unknown): boolean {
  return statusOf(error) === 404;
}

/** If-Match で送った版が、要求の URL が指す資源の今の版と食い違う（412）か。 */
export function isPreconditionFailed(error: unknown): boolean {
  return statusOf(error) === 412;
}

export function isBadRequest(error: unknown): boolean {
  return statusOf(error) === 400;
}

export function isForbidden(error: unknown): boolean {
  return statusOf(error) === 403;
}

function statusOf(error: unknown): number | undefined {
  if (!error || typeof error !== 'object' || !('response' in error)) return undefined;
  return (error as { response?: { status?: number } }).response?.status;
}

/** 応答の details を写す先。react-hook-form の useForm の戻り値をそのまま渡す。 */
export interface FieldErrorTarget {
  setError(name: string, error: ErrorOption, options?: { shouldFocus: boolean }): void;
  getFieldState(name: string): { error?: { ref?: unknown } };
  clearErrors(name?: string | readonly string[]): void;
  getValues(): unknown;
}

/**
 * 送信時の欄の値。getValues は入れ子の object を書き換えながら使い回すので、JSON で写し取って切り離す。
 * 比べるのも JSON の文字列なので、配列や入れ子の値も中身で比べる。
 */
export function captureFieldValues(form: FieldErrorTarget): unknown {
  return JSON.parse(JSON.stringify(form.getValues()));
}

/**
 * 誤りの付く欄（details の path）ごとの、その誤りを一緒に決める他の欄。複数の欄の組が一つの誤りを作り、
 * 応答がそれを 1 欄に集めて返すときに渡す。送った後にどれかを書き換えた誤りは、今の組の誤りではないので出さない。
 */
export type FieldErrorPeers = Readonly<Record<string, readonly string[]>>;

/**
 * 400 と 409 の details を、同じ path の欄の誤りとして出し、出せた先頭の欄へフォーカスする。
 * すべてを欄に出せたときだけ true で、欄の誤りが失敗の案内を兼ねる。欄の無い path に残した誤りは送信の検証で
 * 消えず以後の送信をすべて止めるので、setError が欄の ref を結び付けなかった誤りは取り消して出せなかったものとする。
 * 送った後に値を書き換えた欄の誤りは今の値の誤りではないので、欄に出さず出せなかったものとする。
 */
export function applyFieldErrors(
  error: unknown,
  form: FieldErrorTarget,
  sent: unknown,
  peers: FieldErrorPeers = {}
): boolean {
  if (!isBadRequest(error) && !isConflict(error)) return false;
  const details = (error as { response?: { data?: { details?: unknown } } }).response?.data
    ?.details;
  if (!details || typeof details !== 'object') return false;
  let landed = false;
  let missed = false;
  const current = form.getValues();
  for (const [path, message] of Object.entries(details)) {
    // details の項目名はサーバが決める。Object の既定の名前（constructor 等）を peers の指定と取り違えない
    const unchanged = [path, ...(Object.hasOwn(peers, path) ? peers[path] : [])].every(name =>
      sameValue(get(sent, name), get(current, name))
    );
    if (typeof message !== 'string' || !unchanged) {
      missed = true;
      continue;
    }
    form.setError(path, { type: 'server', message }, { shouldFocus: !landed });
    const error = form.getFieldState(path).error;
    if (error?.ref) landed = true;
    else {
      // clearErrors は path の下の誤りごと消すので、子の欄の誤りは張り直す
      form.clearErrors(path);
      restoreChildErrors(form, path, error);
      missed = true;
    }
  }
  return landed && !missed;
}

const sameValue = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b);

const OWN_KEYS = new Set(['type', 'message', 'types', 'ref']);

function restoreChildErrors(form: FieldErrorTarget, path: string, tree: unknown) {
  if (!tree || typeof tree !== 'object') return;
  for (const [key, child] of Object.entries(tree)) {
    if (OWN_KEYS.has(key) || !child || typeof child !== 'object') continue;
    const childPath = `${path}.${key}`;
    if ('type' in child) {
      const { type, message, types } = child as ErrorOption;
      form.setError(childPath, { type, message, types });
    }
    restoreChildErrors(form, childPath, child);
  }
}
