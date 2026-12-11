package com.kizuna.service.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.service.api.dto.ServiceMapperImpl;
import com.kizuna.service.application.ServiceSettingsCommand;
import com.kizuna.service.application.ServiceSettingsService;
import com.kizuna.service.domain.ServiceItem;
import com.kizuna.service.domain.ServiceKind;
import com.kizuna.service.domain.ServiceRevision;
import com.kizuna.service.domain.ServiceTerms;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** handler が X-Store-ID で名乗られた店舗をそのまま service へ渡すことの単体テスト。 */
@WebMvcTest(ServiceSettingsController.class)
@Import({
  ServiceSettingsControllerTest.MethodSecurityConfig.class,
  StoreScopeHolder.class,
  ServiceMapperImpl.class
})
class ServiceSettingsControllerTest {

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  private static final Long STORE_ID = 7L;
  private static final long OPERATOR_ID = 42L;

  private static final String UPDATE_BODY =
      """
      {"name": "基本", "duration_minutes": 60, "price": 12000, "remuneration": 7000}
      """;

  @Autowired private MockMvc mockMvc;

  @MockitoBean private ServiceSettingsService service;

  // CurrentStoreArgumentResolver（引数解決器）は @WebMvcTest に自動で取り込まれるため、
  // その依存もモックで満たす必要がある。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @Test
  @DisplayName("一覧は名乗られた店舗の id で service を呼ぶこと")
  void listPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE_ID)));
    when(service.list(any(), any(), anyBoolean(), any())).thenReturn(Page.empty());

    mockMvc
        .perform(
            get("/services")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(OPERATOR_ID, "PERM_SERVICE_MANAGE")))
        .andExpect(status().isOk());

    verify(service)
        .list(
            STORE_ID,
            null,
            false,
            PageRequest.of(
                0,
                20,
                Sort.by(Sort.Direction.DESC, ServiceItem::getCreatedAt, ServiceItem::getId)));
  }

  @Test
  @DisplayName("削除は名乗られた店舗の id と If-Match の版で service を呼ぶこと")
  void deletePassesTheCurrentStoreAndTheIfMatchVersion() throws Exception {
    allowStore();

    mockMvc
        .perform(
            delete("/services/s1")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"2\"")
                .with(jwtUser(OPERATOR_ID, "PERM_SERVICE_MANAGE")))
        .andExpect(status().isNoContent());

    verify(service).delete(STORE_ID, "s1", 2L, OPERATOR_ID);
  }

  @Test
  @DisplayName("削除はクエリの expected_version を版として受けず、If-Match が無ければ 428 を返すこと")
  void deleteIgnoresTheQueryVersionAndRequiresIfMatch() throws Exception {
    allowStore();

    mockMvc
        .perform(
            delete("/services/s1")
                .param("expected_version", "2")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(OPERATOR_ID, "PERM_SERVICE_MANAGE")))
        .andExpect(status().isPreconditionRequired());
    verifyNoInteractions(service);

    mockMvc
        .perform(
            delete("/services/s1")
                .param("expected_version", "9")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"2\"")
                .with(jwtUser(OPERATOR_ID, "PERM_SERVICE_MANAGE")))
        .andExpect(status().isNoContent());
    verify(service).delete(STORE_ID, "s1", 2L, OPERATOR_ID);
  }

  @Test
  @DisplayName("削除の版が古ければ 412 を返すこと")
  void staleDeleteIsPreconditionFailed() throws Exception {
    allowStore();
    doThrow(new PreconditionFailedException("設定が変更されています。最新の内容を再取得して確認してください"))
        .when(service)
        .delete(STORE_ID, "s1", 1L, OPERATOR_ID);

    mockMvc
        .perform(
            delete("/services/s1")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"1\"")
                .with(jwtUser(OPERATOR_ID, "PERM_SERVICE_MANAGE")))
        .andExpect(status().isPreconditionFailed());
  }

  @Test
  @DisplayName("更新は If-Match の版を本文と別に service へ渡すこと")
  void updateTakesTheVersionFromIfMatch() throws Exception {
    allowStore();
    var item =
        ServiceItem.create(
            STORE_ID, new ServiceTerms(ServiceKind.COURSE, "基本", 60, null, 12000, 7000));
    item.setId("s1");
    var command = new ServiceSettingsCommand.Update("基本", 60, null, 12000, 7000);
    when(service.update(STORE_ID, "s1", 3L, command, OPERATOR_ID)).thenReturn(item);

    mockMvc
        .perform(
            put("/services/s1")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"3\"")
                .with(jwtUser(OPERATOR_ID, "PERM_SERVICE_MANAGE"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(UPDATE_BODY))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(1));
  }

  @Test
  @DisplayName("更新は If-Match が無ければ 428、本文に版が残れば 400 で、service を呼ばないこと")
  void updateRequiresIfMatchAndRejectsAVersionInTheBody() throws Exception {
    allowStore();

    mockMvc
        .perform(
            put("/services/s1")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(OPERATOR_ID, "PERM_SERVICE_MANAGE"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(UPDATE_BODY))
        .andExpect(status().isPreconditionRequired());
    mockMvc
        .perform(
            put("/services/s1")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"3\"")
                .with(jwtUser(OPERATOR_ID, "PERM_SERVICE_MANAGE"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"name": "基本", "duration_minutes": 60, "price": 12000,
                     "remuneration": 7000, "expected_version": 3}
                    """))
        .andExpect(status().isBadRequest());

    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("更新の版が古ければ 412 を返すこと")
  void staleUpdateIsPreconditionFailed() throws Exception {
    allowStore();
    when(service.update(any(), any(), anyLong(), any(), anyLong()))
        .thenThrow(new PreconditionFailedException("設定が変更されています。最新の内容を再取得して確認してください"));

    mockMvc
        .perform(
            put("/services/s1")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"2\"")
                .with(jwtUser(OPERATOR_ID, "PERM_SERVICE_MANAGE"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(UPDATE_BODY))
        .andExpect(status().isPreconditionFailed())
        .andExpect(jsonPath("$.error").value("設定が変更されています。最新の内容を再取得して確認してください"));
  }

  @Test
  @DisplayName("改訂履歴は改訂番号の新しい順の Page で返すこと")
  void revisionsAreAPageNewestFirst() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE_ID)));
    ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
    when(service.history(eq(STORE_ID), eq("s1"), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/services/s1/revisions")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(OPERATOR_ID, "PERM_SERVICE_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(pageable.getValue().getSort())
        .isEqualTo(
            Sort.by(
                Sort.Direction.DESC, ServiceRevision::getRevisionNumber, ServiceRevision::getId));
  }

  private void allowStore() {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE_ID)));
  }
}
