// 桶（@/shared/lib）を経ると、hydration の前に読むこのファイルへ共有ライブラリ全体が載る
import { recordTransitionStart } from '@/shared/lib/hooks/router-transitions';

export function onRouterTransitionStart(url: string) {
  recordTransitionStart(url);
}
