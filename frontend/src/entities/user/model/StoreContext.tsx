'use client';

import { usePathname } from 'next/navigation';
import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react';
import { storeIdOf } from '@/shared/lib';
import { authApi } from '../api/auth';
import { AuthorizedStore } from './types';

/**
 * 店舗コンテキスト（授権店舗・現在店舗）を一手に担う deep module。管理画面シェルに1つだけ搭載し、
 * stores() を provider で1回だけ呼ぶ（消費者ごとの重複取得を無くす）。
 * 現在店舗は URL の店舗 id（storeIdOf）で、apiClient の X-Store-ID と同じ読みに従う。状態としては持たない。
 */
interface StoreContextValue {
  /** null = 読み込み中（または取得失敗）、[] = 授権店舗なし、非空 = 授権店舗一覧。 */
  stores: AuthorizedStore[] | null;
  /** URL が名指す店舗 id。店舗の文脈の画面でだけ定まり、授権店舗に含まれるかは問わない。 */
  currentStoreId: string | undefined;
  /** currentStoreId の授権店舗。一覧の取得前・授権外の店舗では無い。 */
  currentStore: AuthorizedStore | undefined;
  /**
   * 取得そのものが失敗した（通信断・5xx）。「店舗が無い」という授権の答えとは区別される。
   * 初回の失敗では stores は null のまま、取り直しの失敗では直前の一覧を保つ。
   */
  loadFailed: boolean;
  /**
   * 授権店舗を取り直す。一覧は置き換わるまで保持し、取り直し中に店舗級ページを畳まない。
   * 届いた一覧を反映してから（失敗なら loadFailed を立ててから）解決するので、待てば版が新しくなっている。
   */
  reload: () => Promise<void>;
}

const StoreContext = createContext<StoreContextValue | undefined>(undefined);

interface SpentStoreVersionValue {
  /** 現在店舗の表示中の版が使い切られている。別の版が届くと外れる。 */
  spent: boolean;
  markVersionSpent: (storeId: string, version: number) => void;
}

const SpentStoreVersionContext = createContext<SpentStoreVersionValue | undefined>(undefined);

export function useStoreContext(): StoreContextValue {
  const context = useContext(StoreContext);
  if (context === undefined) {
    throw new Error('useStoreContext must be used within a StoreContextProvider');
  }
  return context;
}

export function StoreContextProvider({ children }: { children: React.ReactNode }) {
  const currentStoreId = storeIdOf(usePathname());
  const [stores, setStores] = useState<AuthorizedStore[] | null>(null);
  const [loadFailed, setLoadFailed] = useState(false);
  const [spentVersions, setSpentVersions] = useState<Record<string, number>>({});
  // 最後に始めた取得だけが反映する。先の取得が後から届いても、新しい一覧を古い一覧で上書きしない
  const latest = useRef(0);

  const load = useCallback(async () => {
    const own = ++latest.current;
    try {
      const list = await authApi.stores();
      if (own === latest.current) setStores(list);
    } catch (reason: unknown) {
      if (own !== latest.current) return;
      // 取得失敗を空一覧へ畳んではいけない。畳むと通信障害が「授権店舗ゼロ」の行き止まりに化ける。
      console.error('Failed to fetch stores', reason);
      setLoadFailed(true);
    }
  }, []);

  useEffect(() => {
    void load();
    return () => {
      latest.current += 1;
    };
  }, [load]);

  const reload = async () => {
    setLoadFailed(false);
    await load();
  };

  const currentStore = stores?.find(store => String(store.id) === currentStoreId);
  const spent =
    currentStoreId !== undefined &&
    currentStore !== undefined &&
    spentVersions[currentStoreId] === currentStore.version;
  const markVersionSpent = useCallback((storeId: string, version: number) => {
    setSpentVersions(previous => ({ ...previous, [storeId]: version }));
  }, []);

  return (
    <StoreContext.Provider value={{ stores, currentStoreId, currentStore, loadFailed, reload }}>
      <SpentStoreVersionContext.Provider value={{ spent, markVersionSpent }}>
        {children}
      </SpentStoreVersionContext.Provider>
    </StoreContext.Provider>
  );
}

/**
 * 店舗の版を運ぶ書き込みが使い切った版（成立した、または 412 で古いと分かった版）。取り直しの失敗では
 * 直前の一覧が残るので、一覧と同じ寿命で持ち、頁を開き直しても同じ版を送り直させない。
 */
export function useSpentStoreVersion(): SpentStoreVersionValue {
  const context = useContext(SpentStoreVersionContext);
  if (context === undefined) {
    throw new Error('useSpentStoreVersion must be used within a StoreContextProvider');
  }
  return context;
}

/**
 * 店舗の文脈の画面（/store/{storeId}/**）が表示している店舗 id。シェルはこの店舗が授権店舗に含まれると
 * 確かめてから店舗の画面を描くので、店舗の画面の中では必ず定まる。それ以外の画面から呼ぶのは誤り。
 */
export function useCurrentStoreId(): string {
  const { currentStoreId } = useStoreContext();
  if (currentStoreId === undefined) {
    throw new Error('useCurrentStoreId must be used on a store page (/store/{storeId}/**)');
  }
  return currentStoreId;
}
