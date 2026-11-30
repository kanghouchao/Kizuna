import type { AxiosRequestConfig } from 'axios';

/**
 * 要求の URL が指す資源の、画面が読んだ版を If-Match で送る axios 設定。値は強い entity-tag（`"5"`）。
 * サーバは版が古ければ 412、欠ければ 428 を返す。
 */
export function ifMatch(version: number): AxiosRequestConfig {
  return { headers: { 'If-Match': `"${version}"` } };
}
