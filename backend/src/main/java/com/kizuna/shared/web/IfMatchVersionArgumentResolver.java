package com.kizuna.shared.web;

import com.kizuna.shared.exception.PreconditionRequiredException;
import com.kizuna.shared.exception.ServiceException;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/**
 * {@link IfMatchVersion} 引数へ {@code If-Match} の版を渡す。受け付けるのは強い entity-tag ちょうど一つで、中身が 0 以上の 10
 * 進整数のものだけ。Spring の {@code ETag.parse} は後続の屑を黙って受け入れ、引用符なしや閉じていない値を欠落と同じ空に読むため使わない。
 */
public class IfMatchVersionArgumentResolver implements HandlerMethodArgumentResolver {

  private static final Pattern STRONG_NUMERIC_TAG = Pattern.compile("\"([0-9]+)\"");

  @Override
  public boolean supportsParameter(@NonNull MethodParameter parameter) {
    return parameter.hasParameterAnnotation(IfMatchVersion.class);
  }

  @Override
  public Long resolveArgument(
      @NonNull MethodParameter parameter,
      @Nullable ModelAndViewContainer mavContainer,
      @NonNull NativeWebRequest webRequest,
      @Nullable WebDataBinderFactory binderFactory) {
    String[] values = webRequest.getHeaderValues(HttpHeaders.IF_MATCH);
    if (values == null || values.length == 0) {
      throw new PreconditionRequiredException("対象の版が指定されていません。画面を再読み込みしてやり直してください");
    }
    if (values.length > 1) throw malformed();
    var matcher = STRONG_NUMERIC_TAG.matcher(values[0].strip());
    if (!matcher.matches()) throw malformed();
    try {
      return Long.parseLong(matcher.group(1));
    } catch (NumberFormatException e) {
      throw malformed();
    }
  }

  private static ServiceException malformed() {
    return new ServiceException(
        "対象の版の形式が正しくありません", Map.of(HttpHeaders.IF_MATCH, "引用符で囲んだ版を一つだけ指定してください"));
  }
}
