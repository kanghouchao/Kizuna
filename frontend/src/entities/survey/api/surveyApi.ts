import type { AxiosRequestConfig } from 'axios';
import { apiClient, fromSpringPage, ifMatch, PageResult } from '@/shared/api';
import {
  Survey,
  SurveySummary,
  Revision,
  RevisionSummary,
  Answer,
  AnswerSummary,
  Counts,
  SurveyHistory,
  SurveySearch,
  AnswerSearch,
  SurveyCommand,
  WriteResponse,
} from '../model/types';
const surveys = '/surveys';
const responses = '/survey-responses';
const revisionPath = (sid: string, rid: string) => `${surveys}/${sid}/revisions/${rid}`;
export const surveyApi = {
  list: async (page: number, search: SurveySearch): Promise<PageResult<SurveySummary>> =>
    fromSpringPage((await apiClient.get(surveys, { params: { page, size: 20, ...search } })).data),
  survey: async (id: string): Promise<Survey> => (await apiClient.get(`${surveys}/${id}`)).data,
  revisions: async (sid: string, page: number): Promise<PageResult<RevisionSummary>> =>
    fromSpringPage(
      (await apiClient.get(`${surveys}/${sid}/revisions`, { params: { page, size: 20 } })).data
    ),
  revision: async (sid: string, rid: string): Promise<Revision> =>
    (await apiClient.get(revisionPath(sid, rid))).data,
  answers: async (
    sid: string,
    rid: string,
    page: number,
    search: AnswerSearch
  ): Promise<PageResult<AnswerSummary>> =>
    fromSpringPage(
      (
        await apiClient.get(`${revisionPath(sid, rid)}/responses`, {
          params: { page, size: 20, ...search },
        })
      ).data
    ),
  answer: async (aid: string): Promise<Answer> => (await apiClient.get(`${responses}/${aid}`)).data,
  counts: async (sid: string, rid: string): Promise<Counts> =>
    (await apiClient.get(`${revisionPath(sid, rid)}/response-counts`)).data,
  history: async (
    target: { sid: string; rid: string } | { aid: string },
    page = 0
  ): Promise<PageResult<SurveyHistory>> =>
    fromSpringPage(
      (
        await apiClient.get(
          `${'aid' in target ? `${responses}/${target.aid}` : revisionPath(target.sid, target.rid)}/history`,
          { params: { page, size: 20 } }
        )
      ).data
    ),
  write: async (
    command: SurveyCommand,
    dedupeKey: string,
    config?: AxiosRequestConfig
  ): Promise<WriteResponse> => {
    // 要求の URL が指す設問版・回答の版は If-Match で送る。受付の revision_version は前提の版なので本文に残す
    const { version, ...input } = command.input as SurveyCommand['input'] & { version?: number };
    const body = { ...input, dedupe_key: dedupeKey };
    const sent =
      version === undefined
        ? config
        : { ...config, headers: { ...config?.headers, ...ifMatch(version).headers } };
    if (command.kind === 'REPLACE')
      return (await apiClient.put(revisionPath(command.sid, command.rid), body, sent)).data;
    let path: string;
    switch (command.kind) {
      case 'CREATE':
        path = surveys;
        break;
      case 'REVISE':
        path = `${surveys}/${command.sid}/revisions`;
        break;
      case 'OPEN':
        path = `${revisionPath(command.sid, command.rid)}/openings`;
        break;
      case 'CLOSE':
        path = `${revisionPath(command.sid, command.rid)}/closures`;
        break;
      case 'RECEIVE':
        path = `${revisionPath(command.sid, command.rid)}/responses`;
        break;
      case 'CORRECT':
        path = `${responses}/${command.aid}/corrections`;
        break;
      case 'WITHDRAW':
        path = `${responses}/${command.aid}/withdrawals`;
        break;
    }
    return (await apiClient.post(path, body, sent)).data;
  },
};
