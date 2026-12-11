import { apiClient, fromSpringPage, ifMatch, type Page, type PageResult } from '@/shared/api';
import { requireId } from '@/shared/lib';
import type {
  ApplicantDecision,
  ApplicantDetail,
  ApplicantEnrollmentInput,
  ApplicantHistory,
  ApplicantIntake,
  ApplicantInterview,
  ApplicantStatus,
  ApplicantSummary,
  RecruitmentPolicy,
} from '../model/types';
const resource = (id: string) => `/applicants/${requireId(id, '応募者')}`;
export const applicantApi = {
  list: async (params: {
    page: number;
    size: number;
    search?: string;
    status?: ApplicantStatus;
  }): Promise<PageResult<ApplicantSummary>> =>
    fromSpringPage((await apiClient.get('/applicants', { params })).data),
  get: async (id: string): Promise<ApplicantDetail> => (await apiClient.get(resource(id))).data,
  create: async (data: ApplicantIntake): Promise<ApplicantDetail> =>
    (await apiClient.post('/applicants', data)).data,
  update: async (id: string, version: number, intake: ApplicantIntake): Promise<ApplicantDetail> =>
    (await apiClient.put(resource(id), { intake }, ifMatch(version))).data,
  interview: async (
    id: string,
    version: number,
    interview: ApplicantInterview
  ): Promise<ApplicantDetail> =>
    (await apiClient.put(`${resource(id)}/interview`, interview, ifMatch(version))).data,
  transition: async (
    id: string,
    version: number,
    status: ApplicantStatus,
    reason: string
  ): Promise<ApplicantDetail> =>
    (await apiClient.post(`${resource(id)}/transitions`, { status, reason }, ifMatch(version)))
      .data,
  decide: async (
    id: string,
    version: number,
    status: ApplicantDecision,
    reason: string
  ): Promise<ApplicantDetail> =>
    (await apiClient.post(`${resource(id)}/decision`, { status, reason }, ifMatch(version))).data,
  enroll: async (
    id: string,
    version: number,
    enrollment: ApplicantEnrollmentInput
  ): Promise<ApplicantDetail> =>
    (await apiClient.post(`${resource(id)}/enrollment`, enrollment, ifMatch(version))).data,
  history: async (id: string, page = 0): Promise<PageResult<ApplicantHistory>> =>
    fromSpringPage(
      (
        await apiClient.get<Page<ApplicantHistory>>(`${resource(id)}/history`, {
          params: { page, size: 20 },
        })
      ).data
    ),
  policy: async (): Promise<RecruitmentPolicy> => (await apiClient.get('/applicants/policy')).data,
};
