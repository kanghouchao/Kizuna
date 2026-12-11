package com.kizuna.user.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.AdminStaffService;
import com.kizuna.user.application.RoleViews;
import com.kizuna.user.application.StaffCommand;
import com.kizuna.user.application.StaffView;
import com.kizuna.user.application.StoreScopeResolver;
import com.kizuna.user.domain.PermissionCode;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(StaffController.class)
@Import({StaffControllerTest.MethodSecurityConfig.class, StoreScopeHolder.class})
class StaffControllerTest {

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  @Autowired private MockMvc mockMvc;

  @MockitoBean private AdminStaffService adminStaffService;

  // CurrentStoreArgumentResolver（引数解決器）は @WebMvcTest に自動で取り込まれるため、
  // その依存もモックで満たす必要がある。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @Test
  @DisplayName("GET /staff?sort=displayName でも id が副キーとして補われること")
  void listAppendsIdTiebreakerWhenCallerOverridesSort() throws Exception {
    ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
    Page<StaffView> empty = new PageImpl<>(List.of());
    when(adminStaffService.list(any(), any(), pageableCaptor.capture(), eq(42L))).thenReturn(empty);

    mockMvc
        .perform(get("/staff?sort=displayName").with(jwtUser(42L, "PERM_STAFF_MANAGE")))
        .andExpect(status().isOk());

    assertThat(pageableCaptor.getValue().getSort().getOrderFor("id")).isNotNull();
  }

  @Test
  @DisplayName("GET /staff?storeId= が店舗絞り込みとしてサービスへ渡ること")
  void listPassesStoreIdFilterToService() throws Exception {
    ArgumentCaptor<Long> storeIdCaptor = ArgumentCaptor.forClass(Long.class);
    Page<StaffView> empty = new PageImpl<>(List.of());
    when(adminStaffService.list(any(), storeIdCaptor.capture(), any(), eq(42L))).thenReturn(empty);

    mockMvc
        .perform(get("/staff?storeId=7").with(jwtUser(42L, "PERM_STAFF_MANAGE")))
        .andExpect(status().isOk());

    assertThat(storeIdCaptor.getValue()).isEqualTo(7L);
  }

  @Test
  @DisplayName("storeId 未指定なら絞り込みなし（null）でサービスへ渡ること")
  void listPassesNullStoreIdWhenParamAbsent() throws Exception {
    ArgumentCaptor<Long> storeIdCaptor = ArgumentCaptor.forClass(Long.class);
    Page<StaffView> empty = new PageImpl<>(List.of());
    when(adminStaffService.list(any(), storeIdCaptor.capture(), any(), eq(42L))).thenReturn(empty);

    mockMvc
        .perform(get("/staff").with(jwtUser(42L, "PERM_STAFF_MANAGE")))
        .andExpect(status().isOk());

    assertThat(storeIdCaptor.getValue()).isNull();
  }

  @Test
  @DisplayName("STAFF_CREDENTIAL_MANAGE のみ保持では GET /staff が 403（授権の閲覧・編集は STAFF_MANAGE 門）")
  void accountManageAloneCannotReadGrants() throws Exception {
    mockMvc
        .perform(get("/staff").with(jwtUser(42L, "PERM_STAFF_CREDENTIAL_MANAGE")))
        .andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("GET /staff/grantable-roles は各ロールの権限をコードと表示名で返し、件数は持たないこと")
  void grantableRolesCarryPermissionCodesAndLabels() throws Exception {
    when(adminStaffService.grantableRoles(42L))
        .thenReturn(
            List.of(
                new RoleViews.Grantable(
                    2L,
                    "店長",
                    true,
                    List.of(PermissionCode.ORDER_MANAGE, PermissionCode.ORDER_CORRECT))));

    mockMvc
        .perform(get("/staff/grantable-roles").with(jwtUser(42L, "PERM_STAFF_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].id").value(2))
        .andExpect(jsonPath("$[0].name").value("店長"))
        .andExpect(jsonPath("$[0].system").value(true))
        .andExpect(jsonPath("$[0].permissions[0].code").value("ORDER_MANAGE"))
        .andExpect(
            jsonPath("$[0].permissions[0].label").value(PermissionCode.ORDER_MANAGE.getLabel()))
        .andExpect(jsonPath("$[0].permissions[1].code").value("ORDER_CORRECT"))
        .andExpect(jsonPath("$[0].permission_count").doesNotExist());
  }

  @Test
  @DisplayName("停止・再開は If-Match の版とトークンの利用者 ID をサービスへ渡すこと")
  void suspendAndResumePassTheIfMatchVersionAndTokenUserId() throws Exception {
    var accounts = jwtUser(42L, "PERM_STAFF_CREDENTIAL_MANAGE");
    mockMvc
        .perform(post("/staff/7/suspension").header("If-Match", "\"3\"").with(accounts))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(post("/staff/7/resumption").header("If-Match", "\"4\"").with(accounts))
        .andExpect(status().isNoContent());

    verify(adminStaffService).suspend(7L, 3L, 42L);
    verify(adminStaffService).resume(7L, 4L, 42L);
  }

  @Test
  @DisplayName("授権の更新は版を If-Match で受け、本文には持たないこと")
  void updateTakesTheVersionFromIfMatch() throws Exception {
    when(adminStaffService.update(eq(7L), eq(3L), any(), eq(42L)))
        .thenReturn(
            new StaffView(7L, "a@kizuna.test", "表示名", true, List.of(), Set.of(1L), 4L, true));

    mockMvc
        .perform(update(UPDATE_BODY).header("If-Match", "\"3\""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(4));
    verify(adminStaffService)
        .update(7L, 3L, new StaffCommand.UpdateGrants(Set.of(2L), Set.of(1L)), 42L);

    mockMvc
        .perform(
            update(
                    """
                    {"role_ids":[2],"store_ids":[1],"version":3}
                    """)
                .header("If-Match", "\"3\""))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("If-Match の無い更新・停止・再開は 428 でサービスに届かないこと")
  void versionedWritesWithoutIfMatchArePreconditionRequired() throws Exception {
    var accounts = jwtUser(42L, "PERM_STAFF_CREDENTIAL_MANAGE");
    mockMvc.perform(update(UPDATE_BODY)).andExpect(status().isPreconditionRequired());
    mockMvc
        .perform(post("/staff/7/suspension").with(accounts))
        .andExpect(status().isPreconditionRequired());
    mockMvc
        .perform(post("/staff/7/resumption").with(accounts))
        .andExpect(status().isPreconditionRequired());
    verifyNoInteractions(adminStaffService);
  }

  @Test
  @DisplayName("古い版の更新・停止・再開は 412")
  void staleVersionsArePreconditionFailed() throws Exception {
    var stale = new PreconditionFailedException("古い版");
    when(adminStaffService.update(anyLong(), anyLong(), any(), anyLong())).thenThrow(stale);
    doThrow(stale).when(adminStaffService).suspend(anyLong(), anyLong(), anyLong());
    doThrow(stale).when(adminStaffService).resume(anyLong(), anyLong(), anyLong());
    var accounts = jwtUser(42L, "PERM_STAFF_CREDENTIAL_MANAGE");

    mockMvc
        .perform(update(UPDATE_BODY).header("If-Match", "\"2\""))
        .andExpect(status().isPreconditionFailed());
    mockMvc
        .perform(post("/staff/7/suspension").header("If-Match", "\"2\"").with(accounts))
        .andExpect(status().isPreconditionFailed());
    mockMvc
        .perform(post("/staff/7/resumption").header("If-Match", "\"2\"").with(accounts))
        .andExpect(status().isPreconditionFailed());
  }

  private static final String UPDATE_BODY =
      """
      {"role_ids":[2],"store_ids":[1]}
      """;

  private static MockHttpServletRequestBuilder update(String body) {
    return put("/staff/7")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .with(jwtUser(42L, "PERM_STAFF_MANAGE"));
  }
}
