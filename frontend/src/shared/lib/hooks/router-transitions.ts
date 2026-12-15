// ルータの遷移の開始（instrumentation-client の onRouterTransitionStart）を記録する。遷移の終わりを知らせる
// 口は無く、location.pathname は遷移が描かれるまで元のまま。だから最後に始まった遷移の行き先と比べる
let started = 0;
let lastPath: string | null = null;

/** 戻る・進むは絶対 URL、push / replace は渡した文字列で来るので、パスに解いてから持つ */
export function recordTransitionStart(url: string) {
  started += 1;
  lastPath = new URL(url, window.location.href).pathname;
}

export interface TransitionMark {
  count: number;
  path: string;
}

export const markTransitions = (): TransitionMark => ({
  count: started,
  path: window.location.pathname,
});

/** 印の後に、印の時点と別のパスへの遷移が始まったか。クエリだけの移動と、元のパスへ戻る遷移は離れていない */
export const leftSince = (mark: TransitionMark) => started !== mark.count && lastPath !== mark.path;
