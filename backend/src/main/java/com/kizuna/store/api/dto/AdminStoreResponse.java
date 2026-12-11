package com.kizuna.store.api.dto;

import com.kizuna.store.application.StoreView;
import com.kizuna.store.domain.StoreStatus;

/**
 * 授権店舗一覧の要素。JSON キーは id / name / short_name / status / version。status は店舗設定が準備中・稼働中を示し、 version
 * は店舗設定の画面が稼働の操作の If-Match に送る。
 */
public record AdminStoreResponse(
    Long id, String name, String shortName, StoreStatus status, Long version) {

  public static AdminStoreResponse of(StoreView view) {
    return new AdminStoreResponse(
        view.id(), view.name(), view.shortName(), view.status(), view.version());
  }
}
