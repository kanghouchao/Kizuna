import { apiClient, PageResult, fromSpringPage, ifMatch, toSpringPageParams } from '@/shared/api';
import {
  BenefitRuleCreateRequest,
  BenefitRuleResponse,
  BenefitRuleSummaryResponse,
  BenefitRuleUpdateRequest,
} from '../model/types';

const BASE_URL = '/benefit-rules';

/** 特典規則の管理 API（BENEFIT_MANAGE 限定）。削除の口は無く、退場は停用で表す。 */
export const benefitRuleApi = {
  /** 一覧を取得する。page は他一覧と同じ 0 起点（Spring Page 形）で、停用済みも並ぶ。 */
  list: async (params: {
    page: number;
    size: number;
  }): Promise<PageResult<BenefitRuleSummaryResponse>> => {
    const response = await apiClient.get(BASE_URL, {
      params: toSpringPageParams(params.page, params.size),
    });
    return fromSpringPage(response.data);
  },
  get: async (id: number): Promise<BenefitRuleResponse> => {
    const response = await apiClient.get(`${BASE_URL}/${id}`);
    return response.data;
  },
  create: async (data: BenefitRuleCreateRequest): Promise<BenefitRuleResponse> => {
    const response = await apiClient.post(BASE_URL, data);
    return response.data;
  },
  update: async (
    id: number,
    data: BenefitRuleUpdateRequest,
    version: number
  ): Promise<BenefitRuleResponse> => {
    const response = await apiClient.put(`${BASE_URL}/${id}`, data, ifMatch(version));
    return response.data;
  },
  /** 停用（退場）。再開の口が無いので、確認した行の版を送り、見ていない規則を消させない。 */
  deactivate: async (id: number, version: number): Promise<void> => {
    await apiClient.post(`${BASE_URL}/${id}/deactivation`, undefined, ifMatch(version));
  },
};
