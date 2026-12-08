package com.kizuna.order.application;

/** 巻き戻しの実行内容。相殺額は画面が下見で確認した台帳の値で、現物とずれていれば実行しない。 */
public record OrderPointRollbackCommand(Integer expectedOffsetAmount, String reason) {}
