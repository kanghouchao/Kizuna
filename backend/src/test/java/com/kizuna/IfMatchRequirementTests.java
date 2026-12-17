package com.kizuna;

import static org.assertj.core.api.Assertions.assertThat;

import com.kizuna.shared.web.IfMatchVersion;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * 既にある資源への書き込みが {@code If-Match} を受けることを、全 handler の列挙で検証する（backend/AGENTS.md の Status codes）。 POST
 * / PUT / PATCH / DELETE のうち版を受けないものは、新規作成も含めてすべて {@link #WITHOUT_IF_MATCH} に理由と共に名指す。 URL
 * からは操作と新規作成を見分けられないので、名指した理由が正しいかはレビューに依る。
 */
class IfMatchRequirementTests {

  private static final String CREATION = "新規作成。照合する版がまだ無い";
  private static final String ADDITION = "配下への追加（新規作成）。照合する版がまだ無い";
  private static final String SESSION = "セッションの開始・更新・終了。読んだ資源の版を持たない";
  private static final String ONE_TIME_TOKEN = "匿名の一度きりのトークン。呼び出し側は対象を読んでいない";
  private static final String OPERATION_KEY = "操作キーを持つ。再送は鍵の命中で答える";
  private static final String REPLACEMENT = "置き換えの操作。最後の 1 回が前の結果を無効にする";
  private static final String READ = "読み取り。状態を変えない";

  /** {@code If-Match} を受けない要求と、その理由。置き換えの操作を足すのはリポジトリの所有者の決定による。 */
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
          Map.entry("POST /advertising-costs", CREATION),
          Map.entry("POST /applicants", CREATION),
          Map.entry("POST /articles", CREATION),
          Map.entry("POST /attendances", CREATION),
          Map.entry("POST /benefit-rules", CREATION),
          Map.entry("POST /bonus-awards", CREATION),
          Map.entry("POST /casts", CREATION),
          Map.entry("POST /casts/fields", CREATION),
          Map.entry("POST /customers", CREATION),
          Map.entry("POST /files", CREATION),
          Map.entry("POST /media", CREATION),
          Map.entry("POST /member-notification-deliveries", CREATION),
          Map.entry("POST /members", CREATION),
          Map.entry("POST /notification-deliveries", CREATION),
          Map.entry("POST /order-applications/public", CREATION),
          Map.entry("POST /orders", CREATION),
          Map.entry("POST /reviews", CREATION),
          Map.entry("POST /roles", CREATION),
          Map.entry("POST /service-identities", CREATION),
          Map.entry("POST /services", CREATION),
          Map.entry("POST /shifts", CREATION),
          Map.entry("POST /staff", CREATION),
          Map.entry("POST /stores", CREATION),
          Map.entry("POST /surveys", CREATION),
          Map.entry("POST /task-executions", CREATION),
          Map.entry("POST /auth/initial-setup", CREATION),
          Map.entry("POST /auth/line/register", CREATION),
          Map.entry("POST /auth/login", SESSION),
          Map.entry("POST /auth/logout", SESSION),
          Map.entry("POST /auth/refresh", SESSION),
          Map.entry("POST /auth/line/login", SESSION),
          Map.entry("POST /auth/email-verification/confirmation", ONE_TIME_TOKEN),
          Map.entry("POST /cast-invitations/acceptance", ONE_TIME_TOKEN),
          Map.entry("POST /cast-invitations/acceptance/existing", ONE_TIME_TOKEN),
          Map.entry("POST /cast-invitations/view", READ),
          Map.entry("POST /orders/preview", READ),
          Map.entry("POST /customers/{customerId}/merge-preview", READ));

  private static final Mappings MAPPINGS = new Mappings();

  private static final Set<RequestMethod> WRITES =
      Set.of(RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE);

  @Test
  @DisplayName("書き込みのうち If-Match を受けないものが、名指した一覧と一致すること")
  void writesWithoutIfMatchAreExactlyTheNamedOnes() throws Exception {
    Set<String> subject = new TreeSet<>();
    // params や headers の条件だけが違う handler は同じ端点になる。重複を残し、一覧の 1 件が 2 つを許さないようにする
    List<String> without = new ArrayList<>();
    for (ControllerHandlers.Handler handler : ControllerHandlers.all()) {
      boolean versioned = takesIfMatch(handler.method());
      for (String endpoint : endpoints(handler)) {
        RequestMethod verb = RequestMethod.valueOf(endpoint.substring(0, endpoint.indexOf(' ')));
        if (!WRITES.contains(verb)) continue;
        subject.add(endpoint);
        if (!versioned) without.add(endpoint);
      }
    }

    // 暗黙の no-op 防止: 走査が If-Match を受ける書き込みを実際に捉えていること
    assertThat(subject).as("書き込みの端点").hasSizeGreaterThan(WITHOUT_IF_MATCH.size());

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

  /** 「POST /orders/{id}/completion」の形で返す。型とメソッドの映射の合成は Spring 自身に任せる。 */
  private static Set<String> endpoints(ControllerHandlers.Handler handler) {
    RequestMappingInfo mapping = MAPPINGS.getMappingForMethod(handler.method(), handler.type());
    assertThat(mapping).as(handler.name() + " の映射").isNotNull();
    // メソッドを指定しない映射は書き込みにも一致するのに、下の列挙には一つも出ない
    Set<RequestMethod> verbs = mapping.getMethodsCondition().getMethods();
    assertThat(verbs).as(handler.name() + " の HTTP メソッドの指定").isNotEmpty();
    Set<String> endpoints = new TreeSet<>();
    for (RequestMethod verb : verbs) {
      for (String path : mapping.getPatternValues()) endpoints.add(verb + " " + path);
    }
    return endpoints;
  }

  private static final class Mappings extends RequestMappingHandlerMapping {
    @Override
    protected RequestMappingInfo getMappingForMethod(Method method, Class<?> handlerType) {
      return super.getMappingForMethod(method, handlerType);
    }
  }
}
