package com.kizuna.user.api.dto;

import com.kizuna.user.application.RoleViews;

/**
 * ロール一覧 1 件の要約応答。権限は個数（permission_count）のみで、権限コードの列挙は詳細（GET /roles/{id}）が持つ。version は一覧からの削除が
 * If-Match で送る版。system は既定ロール（改名・削除不可、権限は編集可）。
 */
public record RoleSummaryResponse(
    Long id, String name, boolean system, long permissionCount, long version) {

  public static RoleSummaryResponse of(RoleViews.Summary s) {
    return new RoleSummaryResponse(s.id(), s.name(), s.system(), s.permissionCount(), s.version());
  }
}
