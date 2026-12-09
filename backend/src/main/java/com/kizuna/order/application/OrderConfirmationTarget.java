package com.kizuna.order.application;

/** 確認値が証明する対象。操作・対象の受注または申請（作成では空文字）・その版（作成では null）・店舗・実行者・入力。 試算と確定が同じ対象を名指したときだけ確認値が一致する。 */
public record OrderConfirmationTarget(
    Long storeId, String operation, String id, Long version, long actorId, Object input) {}
