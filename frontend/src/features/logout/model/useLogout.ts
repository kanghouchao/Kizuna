'use client';

import { useState } from 'react';
import { useAuth } from '@/entities/user';
import { useWrite } from '@/shared/lib';

/**
 * ログアウトの操作部が使う窓口。pending の間は押せない。
 * 成立したらログイン画面が描かれるまで pending のまま残し、失敗して留まったときだけもう一度押せる。
 */
export function useLogout() {
  const { logout } = useAuth();
  const { busy, write } = useWrite();
  const [leaving, setLeaving] = useState(false);

  return {
    pending: busy || leaving,
    logout: () => void write(() => logout(), { failure: () => {}, onSuccess: setLeaving }),
  };
}
