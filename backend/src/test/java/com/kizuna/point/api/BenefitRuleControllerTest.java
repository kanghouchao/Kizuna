package com.kizuna.point.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.point.api.dto.BenefitRuleMapperImpl;
import com.kizuna.point.application.BenefitRuleService;
import com.kizuna.point.domain.BenefitRule;
import com.kizuna.point.domain.BenefitRuleDefinition;
import com.kizuna.point.domain.BenefitRuleRepeatPolicy;
import com.kizuna.point.domain.BenefitRuleStoreScopeType;
import com.kizuna.point.domain.BenefitRuleType;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(BenefitRuleController.class)
@Import({
  BenefitRuleControllerTest.MethodSecurityConfig.class,
  StoreScopeHolder.class,
  BenefitRuleMapperImpl.class
})
class BenefitRuleControllerTest {

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  @Autowired private MockMvc mockMvc;

  @MockitoBean private BenefitRuleService benefitRuleService;

  // StoreScopeInstallingInterceptor と CurrentStoreArgumentResolver の依存。
  // @WebMvcTest は interceptor と引数解決器を取り込むため、ポートのモックを用意する。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  private static final long ACTOR_ID = 42L;

  private static final String VISIT_RULE_BODY =
      """
      {"name":"来店ボーナス","type":"VISIT","store_scope_type":"ALL_STORES",
       "repeat_policy":"EVERY_TIME","points":500}
      """;

  private static final String UPDATE_BODY =
      """
      {"name":"来店ボーナス","store_scope_type":"ALL_STORES",
       "repeat_policy":"EVERY_TIME","points":500}
      """;

  @Test
  @DisplayName("BENEFIT_MANAGE 権限があれば規則一覧を取得できること")
  void listWithAuthority() throws Exception {
    when(benefitRuleService.list(any()))
        .thenReturn(new PageImpl<>(List.of(rule(1L, "来店ボーナス", true))));

    mockMvc
        .perform(get("/benefit-rules").with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].name").value("来店ボーナス"))
        .andExpect(jsonPath("$.content[0].store_count").value(0));
  }

  @Test
  @DisplayName("廃止済みの規則も一覧に並ぶこと（削除の口が無いため）")
  void listIncludesDeactivatedRules() throws Exception {
    when(benefitRuleService.list(any()))
        .thenReturn(new PageImpl<>(List.of(rule(2L, "終了した施策", false))));

    mockMvc
        .perform(get("/benefit-rules").with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].enabled").value(false));
  }

  @Test
  @DisplayName("規則の作成は 201 と生成された規則を返すこと")
  void createReturnsCreated() throws Exception {
    when(benefitRuleService.create(any(), any(), anyLong())).thenReturn(rule(9L, "来店ボーナス", true));

    mockMvc
        .perform(
            post("/benefit-rules")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VISIT_RULE_BODY)
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").value(9));

    ArgumentCaptor<BenefitRuleDefinition> captor =
        ArgumentCaptor.forClass(BenefitRuleDefinition.class);
    verify(benefitRuleService).create(eq(BenefitRuleType.VISIT), captor.capture(), eq(ACTOR_ID));
    assertThat(captor.getValue().points()).isEqualTo(500);
  }

  @Test
  @DisplayName("目録に無い種別は束縛の段階で 400 になること")
  void unknownTypeIsRejected() throws Exception {
    mockMvc
        .perform(
            post("/benefit-rules")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"name":"謎の特典","type":"BIRTHDAY","store_scope_type":"ALL_STORES",
                     "repeat_policy":"EVERY_TIME","points":500}
                    """)
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isBadRequest());

    verify(benefitRuleService, never()).create(any(), any(), anyLong());
  }

  @Test
  @DisplayName("更新の要求に種別を載せると 400 になること（種別は作成後に動かない）")
  void updateRejectsTypeField() throws Exception {
    mockMvc
        .perform(
            put("/benefit-rules/1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"name":"来店ボーナス","type":"LOGIN","store_scope_type":"ALL_STORES",
                     "repeat_policy":"EVERY_TIME","points":500}
                    """)
                .header("If-Match", "\"0\"")
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isBadRequest());

    verify(benefitRuleService, never()).update(any(), anyLong(), any(), anyLong());
  }

  @Test
  @DisplayName("規則の更新は If-Match の版で 200 と更新後の規則を返すこと")
  void updateReturnsOk() throws Exception {
    when(benefitRuleService.update(eq(1L), eq(3L), any(), anyLong()))
        .thenReturn(rule(1L, "来店ボーナス", true));

    mockMvc
        .perform(
            put("/benefit-rules/1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(UPDATE_BODY)
                .header("If-Match", "\"3\"")
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(1))
        .andExpect(jsonPath("$.version").value(0));

    ArgumentCaptor<BenefitRuleDefinition> captor =
        ArgumentCaptor.forClass(BenefitRuleDefinition.class);
    verify(benefitRuleService).update(eq(1L), eq(3L), captor.capture(), eq(ACTOR_ID));
    assertThat(captor.getValue().name()).isEqualTo("来店ボーナス");
  }

  @Test
  @DisplayName("本体に version を載せた更新は 400 になること（版は If-Match だけが運ぶ）")
  void updateRejectsVersionInBody() throws Exception {
    mockMvc
        .perform(
            put("/benefit-rules/1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"name":"来店ボーナス","store_scope_type":"ALL_STORES",
                     "repeat_policy":"EVERY_TIME","points":500,"version":0}
                    """)
                .header("If-Match", "\"0\"")
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isBadRequest());

    verify(benefitRuleService, never()).update(any(), anyLong(), any(), anyLong());
  }

  @Test
  @DisplayName("If-Match の無い更新・廃止は 428 になり、サービスへ届かないこと")
  void versionedWritesWithoutIfMatchArePreconditionRequired() throws Exception {
    mockMvc
        .perform(
            put("/benefit-rules/1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(UPDATE_BODY)
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isPreconditionRequired());
    mockMvc
        .perform(
            post("/benefit-rules/1/deactivation").with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isPreconditionRequired());

    verifyNoInteractions(benefitRuleService);
  }

  @Test
  @DisplayName("見た版より規則が新しければ更新・廃止とも 412 になること")
  void staleVersionIsPreconditionFailed() throws Exception {
    when(benefitRuleService.update(eq(1L), eq(3L), any(), anyLong()))
        .thenThrow(new PreconditionFailedException("他の管理者が更新しました。最新の内容を確認してください"));
    doThrow(new PreconditionFailedException("他の管理者が更新しました。最新の内容を確認してください"))
        .when(benefitRuleService)
        .deactivate(1L, 3L, ACTOR_ID);

    mockMvc
        .perform(
            put("/benefit-rules/1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(UPDATE_BODY)
                .header("If-Match", "\"3\"")
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isPreconditionFailed());
    mockMvc
        .perform(
            post("/benefit-rules/1/deactivation")
                .header("If-Match", "\"3\"")
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isPreconditionFailed());
  }

  @Test
  @DisplayName("廃止は本体なしで If-Match の版を運んで 204 を返し、二度目は 409 になること")
  void deactivationReturnsNoContentAndRejectsSecondTime() throws Exception {
    mockMvc
        .perform(
            post("/benefit-rules/1/deactivation")
                .header("If-Match", "\"4\"")
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isNoContent());
    verify(benefitRuleService).deactivate(1L, 4L, ACTOR_ID);

    doThrow(new ConflictException("廃止済みの規則です"))
        .when(benefitRuleService)
        .deactivate(eq(1L), anyLong(), anyLong());

    mockMvc
        .perform(
            post("/benefit-rules/1/deactivation")
                .header("If-Match", "\"4\"")
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error").value("廃止済みの規則です"));
  }

  @Test
  @DisplayName("有効な規則と同じ名前の作成・更新は 409 で、details に name を載せること")
  void duplicateNameIsConflictNamingTheField() throws Exception {
    String message = "この規則名は有効な特典規則で既に使われています";
    when(benefitRuleService.create(any(), any(), anyLong()))
        .thenThrow(new DuplicateValueException("name", message));
    when(benefitRuleService.update(eq(1L), eq(3L), any(), anyLong()))
        .thenThrow(new DuplicateValueException("name", message));

    mockMvc
        .perform(
            post("/benefit-rules")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VISIT_RULE_BODY)
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.details.name").value(message));
    mockMvc
        .perform(
            put("/benefit-rules/1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(UPDATE_BODY)
                .header("If-Match", "\"3\"")
                .with(jwtUser(ACTOR_ID, "PERM_BENEFIT_MANAGE")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.details.name").value(message));
  }

  @Test
  @DisplayName("削除の口を宣言しないこと（退場は廃止で表す）")
  void noDeleteHandlerIsDeclared() {
    // HTTP で確かめられない — 未対応メソッドは全域ハンドラの兜底に落ちて 500 になり、
    // 「口が無い」ことと「口が壊れている」ことを区別できないため、宣言そのものを見る。
    assertThat(BenefitRuleController.class.getDeclaredMethods())
        .noneMatch(
            method ->
                method.isAnnotationPresent(
                    org.springframework.web.bind.annotation.DeleteMapping.class));
  }

  @Test
  @DisplayName("BENEFIT_MANAGE 権限が無ければ規則管理の全端点が 403 を返すこと")
  void everyEndpointRejectsWithoutAuthority() throws Exception {
    mockMvc
        .perform(get("/benefit-rules").with(jwtUser(ACTOR_ID, "PERM_SYSTEM_CONFIG_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(get("/benefit-rules/1").with(jwtUser(ACTOR_ID, "PERM_SYSTEM_CONFIG_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            post("/benefit-rules")
                .contentType(MediaType.APPLICATION_JSON)
                .content(VISIT_RULE_BODY)
                .with(jwtUser(ACTOR_ID, "PERM_SYSTEM_CONFIG_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            put("/benefit-rules/1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(UPDATE_BODY)
                .header("If-Match", "\"0\"")
                .with(jwtUser(ACTOR_ID, "PERM_SYSTEM_CONFIG_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            post("/benefit-rules/1/deactivation")
                .header("If-Match", "\"0\"")
                .with(jwtUser(ACTOR_ID, "PERM_SYSTEM_CONFIG_MANAGE")))
        .andExpect(status().isForbidden());
  }

  private static BenefitRule rule(Long id, String name, boolean enabled) {
    var rule =
        BenefitRule.define(
            BenefitRuleType.VISIT,
            BenefitRuleDefinition.builder()
                .name(name)
                .storeScopeType(BenefitRuleStoreScopeType.ALL_STORES)
                .repeatPolicy(BenefitRuleRepeatPolicy.EVERY_TIME)
                .points(500)
                .build());
    if (!enabled) rule.deactivate();
    ReflectionTestUtils.setField(rule, "id", id);
    ReflectionTestUtils.setField(rule, "version", 0L);
    return rule;
  }
}
