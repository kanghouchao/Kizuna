import { apiClient } from '@/shared/api';
import {
  applicantApi,
  allowedApplicantDecisions,
  allowedApplicantTransitions,
  applicantPathToInterviewed,
} from '..';
import type { ApplicantIntake } from '..';
jest.mock('@/shared/api', () => ({
  apiClient: { get: jest.fn(), post: jest.fn(), put: jest.fn() },
  fromSpringPage: (data: unknown) => data,
  ifMatch: jest.requireActual('@/shared/api/ifMatch').ifMatch,
}));
const ifMatch = (version: number) => ({ headers: { 'If-Match': `"${version}"` } });
const intake: ApplicantIntake = {
  name: '応募者',
  channel: 'PHONE',
  source_type: 'MEDIA',
  medium_id: 'm1',
  referrer: null,
  assignee: null,
  phone: '000',
  email: null,
  address: null,
  experience: null,
  desired_conditions: null,
};
beforeEach(() => {
  jest.clearAllMocks();
  (apiClient.get as jest.Mock).mockResolvedValue({ data: {} });
  (apiClient.post as jest.Mock).mockResolvedValue({ data: {} });
  (apiClient.put as jest.Mock).mockResolvedValue({ data: {} });
});
test('受付と面接と状態変更と採否は、版を本文ではなく If-Match で送る', async () => {
  await applicantApi.create(intake);
  expect(apiClient.post).toHaveBeenCalledWith('/applicants', intake);
  await applicantApi.update('a', 4, intake);
  expect(apiClient.put).toHaveBeenCalledWith('/applicants/a', { intake }, ifMatch(4));
  const interview = {
    interview_at: '2026-10-01T00:00:00Z',
    interviewer: '担当',
    notes: '面接メモ',
    checklist: { 希望確認: true },
  };
  await applicantApi.interview('a', 5, interview);
  expect(apiClient.put).toHaveBeenCalledWith('/applicants/a/interview', interview, ifMatch(5));
  await applicantApi.transition('a', 6, 'WITHDRAWN', '本人の辞退');
  expect(apiClient.post).toHaveBeenCalledWith(
    '/applicants/a/transitions',
    { status: 'WITHDRAWN', reason: '本人の辞退' },
    ifMatch(6)
  );
  await applicantApi.decide('a', 7, 'HIRED', '面接で合意');
  expect(apiClient.post).toHaveBeenCalledWith(
    '/applicants/a/decision',
    { status: 'HIRED', reason: '面接で合意' },
    ifMatch(7)
  );
});
test('在籍登録はキャスト登録と同じ項目を本文で、版を If-Match で送る', async () => {
  const enrollment = { name: '源氏名', status: 'ENROLLED' as const, started_on: '2026-11-01' };
  await applicantApi.enroll('a', 8, enrollment);
  expect(apiClient.post).toHaveBeenCalledWith('/applicants/a/enrollment', enrollment, ifMatch(8));
});
test('一覧条件と履歴のページ番号を保持する', async () => {
  await applicantApi.list({ page: 2, size: 20, search: '応募者', status: 'SCREENING' });
  expect(apiClient.get).toHaveBeenCalledWith('/applicants', {
    params: { page: 2, size: 20, search: '応募者', status: 'SCREENING' },
  });
  await applicantApi.history('a', 3);
  expect(apiClient.get).toHaveBeenCalledWith('/applicants/a/history', {
    params: { page: 3, size: 20 },
  });
  await applicantApi.get('a');
  await applicantApi.policy();
  expect(apiClient.get).toHaveBeenCalledWith('/applicants/policy');
});
test('通常操作は採否に遷移せず終了済みを再開しない', () => {
  expect(allowedApplicantTransitions('RECEIVED')).toEqual(['SCREENING', 'WITHDRAWN']);
  expect(allowedApplicantTransitions('SCREENING')).toEqual(['INTERVIEWED', 'WITHDRAWN']);
  expect(allowedApplicantTransitions('INTERVIEWED')).toEqual(['SCREENING', 'WITHDRAWN']);
  for (const status of ['HIRED', 'REJECTED', 'WITHDRAWN'] as const)
    expect(allowedApplicantTransitions(status)).toEqual([]);
});
test('採用は面接済だけ、不採用は未終了の全状態から選べる', () => {
  expect(allowedApplicantDecisions('RECEIVED')).toEqual(['REJECTED']);
  expect(allowedApplicantDecisions('SCREENING')).toEqual(['REJECTED']);
  expect(allowedApplicantDecisions('INTERVIEWED')).toEqual(['HIRED', 'REJECTED']);
  for (const status of ['HIRED', 'REJECTED', 'WITHDRAWN'] as const)
    expect(allowedApplicantDecisions(status)).toEqual([]);
});
test('面接済までに経由する状態を遷移規則から辿り、終端状態は届かないとする', () => {
  expect(applicantPathToInterviewed('RECEIVED')).toEqual(['SCREENING', 'INTERVIEWED']);
  expect(applicantPathToInterviewed('SCREENING')).toEqual(['INTERVIEWED']);
  expect(applicantPathToInterviewed('INTERVIEWED')).toEqual([]);
  for (const status of ['HIRED', 'REJECTED', 'WITHDRAWN'] as const)
    expect(applicantPathToInterviewed(status)).toBeNull();
});
