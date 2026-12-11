package com.kizuna.store.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.PermissionHolderGuard;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.store.application.AdminStoreService;
import com.kizuna.store.application.StoreRegistryService;
import com.kizuna.store.application.StoreView;
import com.kizuna.store.domain.StoreStatus;
import com.kizuna.user.application.StoreScopeResolver;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

/** グループ級店舗 API のうち、ハンドラ層で閉じている約束（ページングの全順序・要求本文の検査）の単体テスト。 */
@WebMvcTest(StoreController.class)
@Import({StoreControllerTest.MethodSecurityConfig.class, PermissionHolderGuard.class})
class StoreControllerTest {

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  @Autowired private MockMvc mockMvc;

  @MockitoBean private AdminStoreService adminStoreService;
  @MockitoBean private StoreRegistryService storeRegistryService;
  @MockitoBean private StoreScopeHolder storeScopeHolder;

  private static final StoreScope SCOPE = new StoreScope(Set.of(1L));
  private static final String STALE = "店舗が他の操作で更新されています。最新の状態を取得してやり直してください";

  @BeforeEach
  void resolveScope() {
    when(storeScopeHolder.current()).thenReturn(SCOPE);
  }

  // CurrentStoreArgumentResolver（引数解決器）は @WebMvcTest に自動で取り込まれるため、
  // その依存もモックで満たす必要がある。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @Test
  @DisplayName("GET /stores?sort=name でも id が副キーとして補われること")
  void listAppendsIdTiebreakerWhenCallerOverridesSort() throws Exception {
    ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
    Page<StoreView> empty = new PageImpl<>(List.of());
    when(storeRegistryService.list(eq(SCOPE), any(), pageableCaptor.capture())).thenReturn(empty);

    mockMvc
        .perform(get("/stores?sort=name").with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isOk());

    assertThat(pageableCaptor.getValue().getSort().getOrderFor("id")).isNotNull();
  }

  // 更新は全項目の置換。必須項目を欠く要求を通すと既存値が null で潰れるため、
  // ハンドラ引数の検査（@Valid）が効いていることを固定する。
  @Test
  @DisplayName("PUT /stores/{id} は name と short_name の要求を受け付けて 204 を返すこと")
  void updateAcceptsNameAndShortName() throws Exception {
    mockMvc
        .perform(
            put("/stores/1")
                .header("If-Match", "\"3\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"店舗\", \"short_name\": \"店\"}")
                .with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isNoContent());

    verify(storeRegistryService).update(eq(42L), eq(SCOPE), eq("1"), eq(3L), any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "   ", "\u3000\u3000", "ABCD", "新宿西口"})
  @DisplayName("略称が空・空白のみ・4 文字以上なら 400 と日本語の検証メッセージを返すこと")
  void rejectsInvalidShortName(String shortName) throws Exception {
    mockMvc
        .perform(
            put("/stores/1")
                .header("If-Match", "\"3\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"店舗\", \"short_name\": \"" + shortName + "\"}")
                .with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details.short_name").value(containsString("略称")));
  }

  @Test
  @DisplayName("short_name を欠く要求は 400 になること")
  void rejectsMissingShortName() throws Exception {
    mockMvc
        .perform(
            put("/stores/1")
                .header("If-Match", "\"3\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"店舗\"}")
                .with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isBadRequest());
  }

  @ParameterizedTest
  @ValueSource(strings = {"新宿西", "A", "𠮷𠮷𠮷", " 新宿 ", "\u3000新\u3000", "\u00A0新宿西\u00A0"})
  @DisplayName("全角・半角とも 1 文字、前後の空白は除いて数えること")
  void acceptsShortNameCountedByCodePointAfterTrim(String shortName) throws Exception {
    mockMvc
        .perform(
            put("/stores/1")
                .header("If-Match", "\"3\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"店舗\", \"short_name\": \"" + shortName + "\"}")
                .with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isNoContent());
  }

  // 作成応答が id を載せるのは、呼出側が一覧を引き直さずに新しい店舗を名指しできるようにするため。
  @Test
  @DisplayName("POST /stores は 201 で新規 id を返すこと")
  void createRespondsWithCreatedAndTheNewId() throws Exception {
    when(storeRegistryService.create(eq(42L), any())).thenReturn(42L);

    mockMvc
        .perform(
            post("/stores")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\": \"新店舗\", \"short_name\": \"新店\", \"domain\": \"new-store.kizuna.test\"}")
                .with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").value(42));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "   ", "ABCD", "新宿西口"})
  @DisplayName("POST /stores も不正な略称を 400 と日本語の検証メッセージで拒むこと")
  void createRejectsInvalidShortName(String shortName) throws Exception {
    mockMvc
        .perform(
            post("/stores")
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(shortName))
                .with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.details.short_name").value(containsString("略称")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"新宿西", " 新宿西 ", "\u00A0新宿西\u00A0"})
  @DisplayName("POST /stores は空白を除いて全角 3 文字になる略称を受け付けること")
  void createAcceptsThreeFullWidthCharacters(String shortName) throws Exception {
    when(storeRegistryService.create(eq(42L), any())).thenReturn(1L);

    mockMvc
        .perform(
            post("/stores")
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody(shortName))
                .with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isCreated());
  }

  private static String createBody(String shortName) {
    return "{\"name\": \"新店舗\", \"short_name\": \""
        + shortName
        + "\", \"domain\": \"new-store.kizuna.test\"}";
  }

  private static final StoreView STORE =
      new StoreView(
          7L,
          "新宿店",
          "新",
          "shinjuku.example.test",
          StoreStatus.ACTIVE,
          OffsetDateTime.parse("2026-01-02T03:04:05Z"),
          4L);

  // 公開のドメイン照会は frontend の middleware が読む。id は文字列で返す。
  @Test
  @DisplayName("GET /stores/lookup は店舗を id 文字列・snake_case の全項目で返すこと")
  void lookupWritesStoreFields() throws Exception {
    when(storeRegistryService.getByDomain("shinjuku.example.test")).thenReturn(Optional.of(STORE));

    mockMvc
        .perform(get("/stores/lookup?domain=shinjuku.example.test"))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    """
                    {"id":"7","name":"新宿店","short_name":"新","domain":"shinjuku.example.test",
                     "status":"ACTIVE","created_at":"2026-01-02T03:04:05Z","version":4}
                    """,
                    JsonCompareMode.STRICT));
  }

  @Test
  @DisplayName("GET /stores/lookup は未登録ドメインに 404 を返すこと")
  void lookupUnknownDomainIsNotFound() throws Exception {
    when(storeRegistryService.getByDomain("unknown.example.test")).thenReturn(Optional.empty());

    mockMvc
        .perform(get("/stores/lookup?domain=unknown.example.test"))
        .andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("GET /stores/me は授権店舗を id・name・short_name・status・version だけで返すこと")
  void listAuthorizedWritesOnlySummaryFields() throws Exception {
    when(adminStoreService.listAuthorizedStores()).thenReturn(List.of(STORE));

    mockMvc
        .perform(get("/stores/me").with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    """
                    [{"id":7,"name":"新宿店","short_name":"新","status":"ACTIVE","version":4}]
                    """,
                    JsonCompareMode.STRICT));
  }

  @Test
  @DisplayName("GET /stores/{id} は店舗の版を返すこと")
  void getByIdWritesTheVersion() throws Exception {
    when(storeRegistryService.getById(SCOPE, "7")).thenReturn(STORE);

    mockMvc
        .perform(get("/stores/7").with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(4));
  }

  @Test
  @DisplayName("PUT /stores/{id} は If-Match が無ければ 428 で、service を呼ばないこと")
  void updateRequiresIfMatch() throws Exception {
    mockMvc
        .perform(
            put("/stores/1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"店舗\", \"short_name\": \"店\"}")
                .with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isPreconditionRequired());

    verifyNoInteractions(storeRegistryService);
  }

  @Test
  @DisplayName("PUT /stores/{id} の版が古ければ 412 を返すこと")
  void staleUpdateIsPreconditionFailed() throws Exception {
    doThrow(new PreconditionFailedException(STALE))
        .when(storeRegistryService)
        .update(eq(42L), eq(SCOPE), eq("1"), eq(2L), any());

    mockMvc
        .perform(
            put("/stores/1")
                .header("If-Match", "\"2\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"店舗\", \"short_name\": \"店\"}")
                .with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isPreconditionFailed())
        .andExpect(jsonPath("$.error").value(STALE));
  }

  @Test
  @DisplayName("DELETE /stores/{id} は If-Match の版で service を呼び、204 を返すこと")
  void deletePassesTheIfMatchVersion() throws Exception {
    mockMvc
        .perform(
            delete("/stores/1").header("If-Match", "\"5\"").with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isNoContent());

    verify(storeRegistryService).delete(42L, SCOPE, "1", 5L);
  }

  @Test
  @DisplayName("DELETE /stores/{id} は If-Match が無ければ 428 で、service を呼ばないこと")
  void deleteRequiresIfMatch() throws Exception {
    mockMvc
        .perform(delete("/stores/1").with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isPreconditionRequired());

    verifyNoInteractions(storeRegistryService);
  }

  @Test
  @DisplayName("DELETE /stores/{id} の版が古ければ 412 を返すこと")
  void staleDeleteIsPreconditionFailed() throws Exception {
    doThrow(new PreconditionFailedException(STALE))
        .when(storeRegistryService)
        .delete(42L, SCOPE, "1", 2L);

    mockMvc
        .perform(
            delete("/stores/1").header("If-Match", "\"2\"").with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isPreconditionFailed())
        .andExpect(jsonPath("$.error").value(STALE));
  }

  @Test
  @DisplayName("店舗集合を解決できない要求は店舗の管理で 403 になること")
  void unresolvedScopeIsForbidden() throws Exception {
    when(storeScopeHolder.current()).thenReturn(null);

    mockMvc
        .perform(get("/stores/1").with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            delete("/stores/1").header("If-Match", "\"3\"").with(jwtUser(42L, "PERM_STORE_MANAGE")))
        .andExpect(status().isForbidden());

    verifyNoInteractions(storeRegistryService);
  }
}
