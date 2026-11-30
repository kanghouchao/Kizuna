package com.kizuna.shared.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * handler 引数（{@code long} / {@code Long}）に、{@code If-Match: "5"} で送られた資源の版を受け取る。付けた handler だけが
 * {@code If-Match} を必須とし、欠落は 428、形式の誤りは 400 になる。版の照合は呼び出し先のドメインが行う。
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface IfMatchVersion {}
