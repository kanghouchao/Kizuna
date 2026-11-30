package com.kizuna.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;

class IfMatchVersionArgumentResolverTest {
  private final IfMatchVersionArgumentResolver resolver = new IfMatchVersionArgumentResolver();

  // 注釈の付いた引数は型を問わず引き受ける。既定の解決器へ落ちると、任意のクエリ引数として読まれ 428 にならない。
  @Test
  void everyAnnotatedParameterIsResolvedHereWhateverItsType() throws Exception {
    var handler =
        getClass().getDeclaredMethod("handler", long.class, Long.class, int.class, long.class);

    assertThat(resolver.supportsParameter(new MethodParameter(handler, 0))).isTrue();
    assertThat(resolver.supportsParameter(new MethodParameter(handler, 1))).isTrue();
    assertThat(resolver.supportsParameter(new MethodParameter(handler, 2))).isTrue();
    assertThat(resolver.supportsParameter(new MethodParameter(handler, 3))).isFalse();
  }

  @SuppressWarnings("unused")
  private void handler(
      @IfMatchVersion long primitive,
      @IfMatchVersion Long boxed,
      @IfMatchVersion int mistyped,
      long plain) {}
}
