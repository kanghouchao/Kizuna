import { PageResult, apiClient, fromSpringPage, ifMatch } from '@/shared/api';
import { requireId } from '@/shared/lib';
import {
  CastScheduleItem,
  CastShiftRequestItem,
  CastStoreItem,
  ConfirmedShiftCast,
  ShiftChangeRequestCreateRequest,
  ShiftCreateRequest,
  ShiftRequestCreateRequest,
  ShiftRequestResponse,
  ShiftResponse,
  ShiftUpdateRequest,
  StoreShiftRequestItem,
} from '../model/types';

export const shiftApi = {
  /** 期間内のシフト一覧を取得する（from==to で単日、月初〜月末で月間） */
  list: async (params: { from: string; to: string }): Promise<ShiftResponse[]> => {
    const response = await apiClient.get('/shifts', { params });
    return response.data;
  },
  /** 指定店舗・指定日の確定シフトに入っているキャストを取得する（会員の指名候補）。 */
  confirmedCasts: async (params: {
    store_id: number;
    date: string;
  }): Promise<ConfirmedShiftCast[]> => {
    const response = await apiClient.get('/shifts/casts', { params });
    return response.data;
  },
  /** 本人（キャスト）の週間確定シフトを跨店で取得する（cast_id 単層自限）。 */
  mySchedule: async (params: { from: string; to: string }): Promise<CastScheduleItem[]> => {
    const response = await apiClient.get('/me/schedule', { params });
    return response.data;
  },
  /** シフトを新規作成する */
  create: async (data: ShiftCreateRequest): Promise<ShiftResponse> => {
    const response = await apiClient.post('/shifts', data);
    return response.data;
  },
  /** シフトを更新する */
  update: async (
    id: string | undefined,
    data: ShiftUpdateRequest,
    version: number
  ): Promise<ShiftResponse> => {
    const response = await apiClient.put(
      `/shifts/${requireId(id, 'シフト')}`,
      data,
      ifMatch(version)
    );
    return response.data;
  },
  /** シフトの公開可否を切り替える（承認とは独立の軸 — ADR 0015）。望む状態を明示して送る。 */
  changePublication: async (
    id: string | undefined,
    published: boolean,
    version: number
  ): Promise<ShiftResponse> => {
    const response = await apiClient.put(
      `/shifts/${requireId(id, 'シフト')}/publication`,
      { published },
      ifMatch(version)
    );
    return response.data;
  },
  /** シフトを削除する */
  delete: async (id: string | undefined, version: number): Promise<void> => {
    await apiClient.delete(`/shifts/${requireId(id, 'シフト')}`, ifMatch(version));
  },
  /** 出勤希望を提出する（本人・cast）。 */
  submitShiftRequest: async (data: ShiftRequestCreateRequest): Promise<ShiftRequestResponse> => {
    const response = await apiClient.post('/me/shift-requests', data);
    return response.data;
  },
  /** 確定シフトへの変更申請を提出する（本人・cast）。 */
  submitShiftChangeRequest: async (
    data: ShiftChangeRequestCreateRequest
  ): Promise<ShiftRequestResponse> => {
    const response = await apiClient.post('/me/shift-requests/changes', data);
    return response.data;
  },
  /** 本人（キャスト）の出勤希望履歴を 1 ページ分取得する（全所属店横断・新しい順）。 */
  myShiftRequests: async (page = 0): Promise<PageResult<CastShiftRequestItem>> => {
    const response = await apiClient.get('/me/shift-requests', { params: { page, size: 20 } });
    return fromSpringPage(response.data);
  },
  /** 本人（キャスト）の所属店舗一覧を取得する（提出フォームの店舗セレクタ用）。 */
  myStores: async (): Promise<CastStoreItem[]> => {
    const response = await apiClient.get('/me/stores');
    return response.data;
  },
  /** 店舗側 inbox の出勤希望一覧を取得する（status 省略で全件）。 */
  listShiftRequests: async (params?: { status?: string }): Promise<StoreShiftRequestItem[]> => {
    const response = await apiClient.get('/shift-requests', { params });
    return response.data;
  },
  /**
   * 出勤希望を承認する（確定シフトが新規作成される）。
   *
   * published は生まれるシフトの公開可否を同一トランザクションで決める。省略時は既定の公開可で、
   * 変更申請（CHANGE）の承認では指定できない — 呼び出し側は新規希望にだけ渡す。
   */
  approveShiftRequest: async (
    id: string | undefined,
    version: number,
    published?: boolean
  ): Promise<StoreShiftRequestItem> => {
    const response = await apiClient.post(
      `/shift-requests/${requireId(id, '出勤希望')}/approval`,
      published === undefined ? undefined : { published },
      ifMatch(version)
    );
    return response.data;
  },
  /** 出勤希望を却下する。 */
  declineShiftRequest: async (
    id: string | undefined,
    version: number
  ): Promise<StoreShiftRequestItem> => {
    const response = await apiClient.post(
      `/shift-requests/${requireId(id, '出勤希望')}/rejection`,
      undefined,
      ifMatch(version)
    );
    return response.data;
  },
};
