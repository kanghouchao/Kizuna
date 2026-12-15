package com.kizuna;

import static org.assertj.core.api.Assertions.assertThat;

import com.kizuna.shared.web.IfMatchVersion;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

/**
 * 既にある資源への書き込みが {@code If-Match} を受けることを、全 handler の列挙で検証する（backend/AGENTS.md の Status codes）。 対象は
 * PUT / PATCH / DELETE のすべてと、URL が資源を指す POST（パス変数を持つか {@code /me/} 配下）。 版を受けない書き込みは {@link
 * #WITHOUT_IF_MATCH} に理由と共に名指す。パス変数も {@code /me/} も持たない POST は新規作成として見ない。
 */
class IfMatchRequirementTests {

  private static final String ADDITION = "配下への追加（新規作成）。照合する版がまだ無い";
  private static final String OPERATION_KEY = "操作キーを持つ。再送は鍵の命中で答える";
  private static final String REPLACEMENT = "置き換えの操作。最後の 1 回が前の結果を無効にする";
  private static final String READ = "読み取り。状態を変えない";

  /** {@code If-Match} を受けない書き込みと、その理由。足すのはリポジトリの所有者の決定による。 */
  private static final Map<String, String> WITHOUT_IF_MATCH =
      Map.ofEntries(
          Map.entry("POST /casts/{id}/invitation", REPLACEMENT),
          Map.entry("POST /orders/{id}/receipt-token", REPLACEMENT),
          Map.entry("POST /staff/{id}/password-reset", REPLACEMENT),
          Map.entry("POST /me/email-verification", REPLACEMENT),
          Map.entry("PUT /me/password", "本文の現在のパスワードが前提条件になる"),
          Map.entry("PUT /me/member/notification-settings/{purpose}", "設定の行がまだ無いことがあり、照合する版が無い"),
          Map.entry("POST /customers/{customerId}/point-adjustments", OPERATION_KEY),
          Map.entry("POST /orders/{id}/attribution/correction", OPERATION_KEY),
          Map.entry("POST /applicants/{id}/attachments", OPERATION_KEY),
          Map.entry("PUT /applicants/{id}/attachment-uploads/{uploadId}/content", OPERATION_KEY),
          Map.entry("POST /customers/{customerId}/contacts", ADDITION),
          Map.entry("POST /customers/{customerId}/member-link", ADDITION),
          Map.entry("POST /customers/{customerId}/merges", ADDITION),
          Map.entry("POST /surveys/{sid}/revisions", ADDITION),
          Map.entry("POST /surveys/{sid}/revisions/{rid}/responses", ADDITION),
          Map.entry("POST /me/line", ADDITION),
          Map.entry("POST /me/order-applications", ADDITION),
          Map.entry("POST /me/receipts", ADDITION),
          Map.entry("POST /me/shift-requests", ADDITION),
          Map.entry("POST /me/shift-requests/changes", ADDITION),
          Map.entry("POST /me/statement-acceptances", ADDITION),
          Map.entry("POST /customers/{customerId}/merge-preview", READ));

  private static final Set<RequestMethod> ALWAYS =
      Set.of(RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE);

  @Test
  @DisplayName("既にある資源への書き込みのうち If-Match を受けないものが、名指した一覧と一致すること")
  void writesWithoutIfMatchAreExactlyTheNamedOnes() throws Exception {
    Set<String> subject = new TreeSet<>();
    Set<String> without = new TreeSet<>();
    for (ControllerHandlers.Handler handler : ControllerHandlers.all()) {
      boolean versioned = takesIfMatch(handler.method());
      for (String endpoint : endpoints(handler)) {
        if (!addressesExistingResource(endpoint)) continue;
        subject.add(endpoint);
        if (!versioned) without.add(endpoint);
      }
    }

    // 暗黙の no-op 防止: 走査が If-Match を受ける書き込みを実際に捉えていること
    assertThat(subject).as("既にある資源への書き込み").hasSizeGreaterThan(WITHOUT_IF_MATCH.size());

    assertThat(without)
        .as(
            "If-Match を受けない書き込み。一覧に無いものは @IfMatchVersion を受ける（欠落は 428）。"
                + "一覧にあって実在しない・既に版を受けるものは一覧から外す")
        .containsExactlyInAnyOrderElementsOf(WITHOUT_IF_MATCH.keySet());
  }

  private static boolean takesIfMatch(Method method) {
    return Arrays.stream(method.getParameters())
        .anyMatch(p -> p.isAnnotationPresent(IfMatchVersion.class));
  }

  private static boolean addressesExistingResource(String endpoint) {
    String[] parts = endpoint.split(" ", 2);
    if (ALWAYS.contains(RequestMethod.valueOf(parts[0]))) return true;
    return parts[0].equals("POST") && (parts[1].contains("{") || parts[1].startsWith("/me/"));
  }

  /** 型と方法の映射を Spring と同じく合成し、「POST /orders/{id}/completion」の形で返す。 */
  private static Set<String> endpoints(ControllerHandlers.Handler handler) {
    RequestMapping onType =
        AnnotatedElementUtils.findMergedAnnotation(handler.type(), RequestMapping.class);
    RequestMapping onMethod =
        AnnotatedElementUtils.findMergedAnnotation(handler.method(), RequestMapping.class);
    Set<String> endpoints = new TreeSet<>();
    if (onMethod == null) return endpoints;
    String[] prefixes = onType == null ? new String[0] : onType.path();
    for (RequestMethod verb : onMethod.method()) {
      for (String prefix : prefixes.length == 0 ? new String[] {""} : prefixes) {
        String[] paths = onMethod.path();
        for (String path : paths.length == 0 ? new String[] {""} : paths) {
          endpoints.add(verb + " " + prefix + path);
        }
      }
    }
    return endpoints;
  }
}
