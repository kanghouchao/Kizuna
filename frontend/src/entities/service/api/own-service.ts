import { apiClient, fromSpringPage, ifMatch, PageResult } from '@/shared/api';
import { OwnConsentRequest, OwnServiceConditionSummary } from '../model/types';

export const ownServiceApi = {
  async list(storeId: string, page: number): Promise<PageResult<OwnServiceConditionSummary>> {
    return fromSpringPage(
      (
        await apiClient.get('/me/service-conditions', {
          params: { store_id: storeId, page, size: 20 },
        })
      ).data
    );
  },
  /** 意思版（consent_version）は If-Match、条件版（terms_version）は本文で送る */
  async decide(
    storeId: string,
    id: string,
    body: OwnConsentRequest,
    consentVersion: number
  ): Promise<OwnServiceConditionSummary> {
    return (
      await apiClient.put(`/me/service-conditions/${encodeURIComponent(id)}/consent`, body, {
        params: { store_id: storeId },
        ...ifMatch(consentVersion),
      })
    ).data;
  },
};
