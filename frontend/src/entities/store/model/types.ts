// 店舗
export interface Store {
  id?: string;
  name?: string;
  /** 略称（1〜3 文字） */
  short_name?: string;
  domain?: string;
  /** 稼働状態。準備中の店舗だけが削除できる */
  status?: 'PREPARING' | 'ACTIVE';
  created_at?: string;
  /** 店舗行の版。更新・削除の If-Match に送る */
  version: number;
}

// 店舗作成リクエスト
export interface CreateStoreRequest {
  name: string;
  short_name: string;
  domain: string;
}

// 店舗作成レスポンス（作成された店舗の id だけを返す）
export interface CreateStoreResponse {
  id: number;
}

// 店舗更新リクエスト
export interface UpdateStoreRequest {
  name: string;
  short_name: string;
}
