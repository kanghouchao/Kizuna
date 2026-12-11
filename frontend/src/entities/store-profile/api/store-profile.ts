import { apiClient, ifMatch } from '@/shared/api';
import { StoreProfileResponse, StoreProfileUpdateRequest } from '../model/types';

export const storeProfileApi = {
  get: async (): Promise<StoreProfileResponse> => {
    const response = await apiClient.get('/config');
    return response.data;
  },
  /** version は店舗設定の版。応答は新しい版を持つ */
  update: async (
    data: StoreProfileUpdateRequest,
    version: number
  ): Promise<StoreProfileResponse> => {
    const response = await apiClient.put('/config', data, ifMatch(version));
    return response.data;
  },
  // 現在店舗（X-Store-ID）を準備中から稼働中へ移す。version は店舗の版。既に稼働中なら 409。
  activate: async (version: number): Promise<void> => {
    await apiClient.post('/config/activation', undefined, ifMatch(version));
  },
};
