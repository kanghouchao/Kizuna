import { apiClient, PageResult, fromSpringPage, ifMatch, toSpringPageParams } from '@/shared/api';
import {
  RoleSummaryResponse,
  ServiceIdentityCreateRequest,
  ServiceIdentityResponse,
  ServiceIdentitySummaryResponse,
  ServiceIdentityUpdateRequest,
} from '../model/types';

/**
 * サービスID管理 API（本人種別 SERVICE の作成・一覧・授権変更・停止・再開）。
 * 全端点 SERVICE_ID_MANAGE 権限限定で、スタッフのアカウント管理とは別の面。
 */
export const serviceIdentityApi = {
  /** 一覧を取得する。page は他一覧と同じ 0 起点（Spring Page 形）。検索軸は表示名だけ（email が無い） */
  list: async (params: {
    page: number;
    size: number;
    search?: string;
  }): Promise<PageResult<ServiceIdentitySummaryResponse>> => {
    const response = await apiClient.get('/service-identities', {
      params: {
        ...toSpringPageParams(params.page, params.size),
        search: params.search,
      },
    });
    return fromSpringPage(response.data);
  },
  /** 1 件取得。授権編集の開始時と、競合後の最新版の取り直しに使う。 */
  get: async (id: number): Promise<ServiceIdentityResponse> => {
    const response = await apiClient.get(`/service-identities/${id}`);
    return response.data;
  },
  create: async (data: ServiceIdentityCreateRequest): Promise<ServiceIdentityResponse> => {
    const response = await apiClient.post('/service-identities', data);
    return response.data;
  },
  update: async (
    id: number,
    data: ServiceIdentityUpdateRequest,
    version: number
  ): Promise<ServiceIdentityResponse> => {
    const response = await apiClient.put(`/service-identities/${id}`, data, ifMatch(version));
    return response.data;
  },
  suspend: async (id: number, version: number): Promise<void> => {
    await apiClient.post(`/service-identities/${id}/suspension`, undefined, ifMatch(version));
  },
  resume: async (id: number, version: number): Promise<void> => {
    await apiClient.post(`/service-identities/${id}/resumption`, undefined, ifMatch(version));
  },
  /** 付与できるロール（自作ロールのみ）。付与可否の述語はサーバ側の単源で、前端では濾さない。 */
  grantableRoles: async (): Promise<RoleSummaryResponse[]> => {
    const response = await apiClient.get('/service-identities/grantable-roles');
    return response.data;
  },
};
