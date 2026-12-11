package com.kizuna.auth.api.dto;

import com.kizuna.auth.application.MeView;
import java.util.List;

/**
 * GET /me の応答。JSON キーは Jackson 設定により snake_case（display_name / user_type / line_linked /
 * email_verified）。
 *
 * <p>{@code permissions} は保持ロールの権限並集（enum 名の昇順）。画面の出し分けはこれと本人種別だけで決まり、 「どのコンソールに着地するか」のような導出値は持たない。
 *
 * <p>{@code lineLinked} は LINE アカウントを連携済みか。LINE ユーザー ID 自体は本人にも返さない（連携の有無だけが 画面の分岐に必要な情報）。
 *
 * <p>{@code emailVerified} はログイン用メールアドレスの検証が済んでいるか（ADR 0040）。権限と本人種別を変えないので、変化しても資格情報の版は進めない。
 *
 * <p>{@code version} は本人行の版で、PUT /me が If-Match で送る。資格情報の版とは別物。
 */
public record MeResponse(
    String email,
    String displayName,
    String userType,
    List<String> permissions,
    boolean lineLinked,
    boolean emailVerified,
    long version) {

  public static MeResponse of(MeView me) {
    return new MeResponse(
        me.email(),
        me.displayName(),
        me.userType(),
        me.permissions(),
        me.lineLinked(),
        me.emailVerified(),
        me.version());
  }
}
