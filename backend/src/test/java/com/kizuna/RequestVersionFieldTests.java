package com.kizuna;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 要求の URL が指す資源の版は {@code If-Match} だけが運ぶことを、全 handler の本文とクエリ引数の列挙で検証する（backend/AGENTS.md の Status
 * codes）。名前に version を含む項目は、URL が指さない前提の対象の版として {@link #PREREQUISITE_VERSIONS} に名指したものだけを認める。
 * 見るのは項目の名前（項目に付いた {@code @JsonProperty} / {@code @JsonAlias} の名前を含む）だけで、version
 * を含まない名前で運ぶ版と、{@code Map} や {@code JsonNode} の中の鍵は見えない。
 */
class RequestVersionFieldTests {

  /** 本文で運んでよい版と、それが URL の指す資源の版ではない理由。食い違いは 409 で返る。 */
  private static final Map<String, String> PREREQUISITE_VERSIONS =
      Map.of(
          "advertising.api.dto.AdvertisingRequests$CopyRequest.sourceVersion",
          "コピー元の月の版。URL が指すのはコピー先の月",
          "order.api.dto.GuestContactConsentRequest.version",
          "同意した文面の版（文字列）。行の版ではない",
          "service.api.dto.OwnConsentRequest.termsVersion",
          "同意する店舗の条件の版。URL が指すのは本人の同意",
          "survey.api.dto.SurveyAnswerCreateRequest.revisionVersion",
          "回答を足す先の設問版の版。回答は配下への追加で、設問版は前提の対象");

  @Test
  @DisplayName("要求の本文とクエリ引数にある版の項目が、名指した前提の対象の版と一致すること")
  void requestVersionsAreExactlyTheNamedPrerequisites() throws Exception {
    Set<String> found = new TreeSet<>();
    Set<Class<?>> bodies = new HashSet<>();
    for (ControllerHandlers.Handler handler : ControllerHandlers.all()) {
      for (Parameter parameter : handler.method().getParameters()) {
        if (parameter.isAnnotationPresent(RequestBody.class)) {
          collect(parameter.getParameterizedType(), bodies, found);
        }
        RequestParam query =
            AnnotatedElementUtils.findMergedAnnotation(parameter, RequestParam.class);
        if (query != null) {
          String name = query.name().isEmpty() ? parameter.getName() : query.name();
          if (namesVersion(name)) found.add(handler.name() + "?" + name);
        }
      }
    }

    // 暗黙の no-op 防止: 走査が本文の型を実際に辿っていること
    assertThat(bodies).as("handler が受ける本文の型").isNotEmpty();

    assertThat(found)
        .as("要求にある版の項目。URL が指す資源の版は @IfMatchVersion で受ける。" + "前提の対象の版なら理由と共に一覧へ足し、無くなった項目は一覧から外す")
        .containsExactlyInAnyOrderElementsOf(PREREQUISITE_VERSIONS.keySet());
  }

  private static boolean namesVersion(String name) {
    return name.toLowerCase().contains("version");
  }

  private static boolean carriesVersion(Field field) {
    JsonProperty property = field.getAnnotation(JsonProperty.class);
    JsonAlias alias = field.getAnnotation(JsonAlias.class);
    return namesVersion(field.getName())
        || (property != null && namesVersion(property.value()))
        || (alias != null
            && Arrays.stream(alias.value()).anyMatch(RequestVersionFieldTests::namesVersion));
  }

  /** 本文の型から届く com.kizuna の型を、項目・型引数・配列の要素を辿って集める。 */
  private static void collect(Type type, Set<Class<?>> seen, Set<String> found) {
    if (type instanceof ParameterizedType parameterized) {
      collect(parameterized.getRawType(), seen, found);
      for (Type argument : parameterized.getActualTypeArguments()) collect(argument, seen, found);
      return;
    }
    if (!(type instanceof Class<?> raw)) return;
    if (raw.isArray()) {
      collect(raw.getComponentType(), seen, found);
      return;
    }
    if (!raw.getName().startsWith("com.kizuna.") || raw.isEnum() || !seen.add(raw)) return;
    for (Class<?> current = raw; current != null; current = current.getSuperclass()) {
      for (Field field : current.getDeclaredFields()) {
        if (Modifier.isStatic(field.getModifiers())) continue;
        if (carriesVersion(field)) {
          found.add(raw.getName().substring("com.kizuna.".length()) + "." + field.getName());
        }
        collect(field.getGenericType(), seen, found);
      }
    }
  }
}
