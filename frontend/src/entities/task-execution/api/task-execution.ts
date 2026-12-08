import { apiClient, fromSpringPage, ifMatch, PageResult } from '@/shared/api';
import {
  ExecutionSummary,
  ExecutionResponse,
  ExecutionRequest,
  ServiceCandidate,
  TaskType,
  UncoveredStore,
} from '../model/types';
const path = '/task-executions';
export const taskExecutionApi = {
  taskTypes: async (): Promise<TaskType[]> => (await apiClient.get(`${path}/task-types`)).data,
  uncoveredStores: async (): Promise<UncoveredStore[]> =>
    (await apiClient.get(`${path}/uncovered-stores`)).data,
  list: async (page: number): Promise<PageResult<ExecutionSummary>> =>
    fromSpringPage((await apiClient.get(path, { params: { page, size: 50 } })).data),
  get: async (id: number): Promise<ExecutionResponse> =>
    (await apiClient.get(`${path}/${id}`)).data,
  create: async (data: ExecutionRequest): Promise<ExecutionResponse> =>
    (await apiClient.post(path, data)).data,
  retry: async (id: number, version: number, reason: string): Promise<ExecutionResponse> =>
    (await apiClient.post(`${path}/${id}/retries`, { reason }, ifMatch(version))).data,
  interrupt: async (id: number, version: number, reason: string): Promise<ExecutionResponse> =>
    (await apiClient.post(`${path}/${id}/interruption`, { reason }, ifMatch(version))).data,
  candidates: async (
    page: number,
    taskName = 'SERVICE_IDENTITY_CHECK'
  ): Promise<PageResult<ServiceCandidate>> =>
    fromSpringPage(
      (
        await apiClient.get(`${path}/service-identities`, {
          params: { page, size: 20, task_name: taskName },
        })
      ).data
    ),
};
