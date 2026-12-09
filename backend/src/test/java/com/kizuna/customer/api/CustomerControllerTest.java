package com.kizuna.customer.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.customer.api.dto.CustomerMapperImpl;
import com.kizuna.customer.application.CustomerService;
import com.kizuna.customer.application.CustomerViews.CustomerDetail;
import com.kizuna.customer.application.CustomerViews.CustomerSummary;
import com.kizuna.customer.domain.Customer;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

/** ハンドラ層で閉じている約束（offset ページングの全順序、生成 201 / 削除 204、名乗られた店舗の受け渡し）の単体テスト。 */
@WebMvcTest(CustomerController.class)
@Import({
  CustomerControllerTest.MethodSecurityConfig.class,
  StoreScopeHolder.class,
  CustomerMapperImpl.class
})
class CustomerControllerTest {

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  private static final Long STORE_ID = 7L;
  private static final long ACTOR_ID = 42L;

  @Autowired private MockMvc mockMvc;

  @MockitoBean private CustomerService customerService;

  // CurrentStoreArgumentResolver（引数解決器）は @WebMvcTest に自動で取り込まれるため、
  // その依存もモックで満たす必要がある。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  /** 利用者の店舗集合に名乗る店舗が含まれている状態。 */
  @BeforeEach
  void storeIsInScope() {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE_ID)));
  }

  @Test
  @DisplayName("GET /customers?sort=name でも id が副キーとして補われること")
  void listAppendsIdTiebreakerWhenCallerOverridesSort() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
    Page<CustomerSummary> empty = new PageImpl<>(List.of());
    when(customerService.list(eq(STORE_ID), any(), any(), pageableCaptor.capture()))
        .thenReturn(empty);

    mockMvc
        .perform(
            get("/customers?sort=name")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isOk());

    assertThat(pageableCaptor.getValue().getSort().getOrderFor("id")).isNotNull();
  }

  @Test
  @DisplayName("検索語の前後の空白は service へ渡る前に落ちること")
  void listTrimsSurroundingWhitespaceOfSearch() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<String> searchCaptor = ArgumentCaptor.forClass(String.class);
    Page<CustomerSummary> empty = new PageImpl<>(List.of());
    when(customerService.list(eq(STORE_ID), searchCaptor.capture(), any(), any()))
        .thenReturn(empty);

    mockMvc
        .perform(
            get("/customers")
                .param("search", " yamada ")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isOk());

    assertThat(searchCaptor.getValue()).isEqualTo("yamada");
  }

  @Test
  @DisplayName("全角スペースだけの検索語も「指定なし」として service へ渡ること")
  void listPassesIdeographicSpaceOnlySearchAsNull() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<String> searchCaptor = ArgumentCaptor.forClass(String.class);
    Page<CustomerSummary> empty = new PageImpl<>(List.of());
    when(customerService.list(eq(STORE_ID), searchCaptor.capture(), any(), any()))
        .thenReturn(empty);

    mockMvc
        .perform(
            get("/customers")
                .param("search", "　　")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isOk());

    assertThat(searchCaptor.getValue()).isNull();
  }

  @Test
  @DisplayName("POST /customers は 201 で生成された顧客を返すこと")
  void createRespondsWithCreated() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(customerService.create(eq(STORE_ID), any(), eq(ACTOR_ID)))
        .thenReturn(new CustomerDetail(customer("c1"), List.of(), null, null));

    mockMvc
        .perform(
            post("/customers")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"山田太郎\"}")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").value("c1"))
        .andExpect(jsonPath("$.member_linked").value(false))
        .andExpect(jsonPath("$.merged").doesNotExist());
  }

  @Test
  @DisplayName("見比べは詳細ではなく専用の読み口へ届き、選んだ順の 2 件が渡ること")
  void mergeComparisonRoutesPastTheDetailHandlerWithBothIdsInOrder() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<List<String>> idsCaptor = ArgumentCaptor.captor();
    when(customerService.mergeComparison(eq(STORE_ID), idsCaptor.capture())).thenReturn(List.of());

    mockMvc
        .perform(
            get("/customers/merge-comparison")
                .param("ids", "c2")
                .param("ids", "c1")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MERGE", "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isOk());

    // 字面セグメントが {id} に食われると、詳細の読み口が "merge-comparison" という顧客を探しに行く
    assertThat(idsCaptor.getValue()).containsExactly("c2", "c1");
  }

  @Test
  @DisplayName("見比べは顧客管理の権限だけでは通らないこと")
  void mergeComparisonRequiresTheMergePermission() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            get("/customers/merge-comparison")
                .param("ids", "c1")
                .param("ids", "c2")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("DELETE /customers/{id} は If-Match の版を運び、本体無しの 204 で返ること")
  void deleteRespondsWithNoContent() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            delete("/customers/c1")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"4\"")
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isNoContent());

    verify(customerService).delete(STORE_ID, "c1", 4L, ACTOR_ID);
  }

  @Test
  @DisplayName("PUT /customers/{id} は If-Match の版を運び、応答の本体に版を載せること")
  void updateCarriesTheIfMatchVersionAndAnswersWithTheVersion() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    var updated = customer("c1");
    ReflectionTestUtils.setField(updated, "version", 5L);
    when(customerService.update(eq(STORE_ID), eq("c1"), eq(4L), any(), eq(ACTOR_ID)))
        .thenReturn(new CustomerDetail(updated, List.of(), null, null));

    mockMvc
        .perform(
            put("/customers/c1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"山田太郎\"}")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"4\"")
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(5));
  }

  @Test
  @DisplayName("If-Match の無い更新・削除は 428 になり、サービスへ届かないこと")
  void customerWritesWithoutIfMatchArePreconditionRequired() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            put("/customers/c1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"山田太郎\"}")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isPreconditionRequired());
    mockMvc
        .perform(
            delete("/customers/c1")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isPreconditionRequired());

    verifyNoInteractions(customerService);
  }

  @Test
  @DisplayName("見た版より顧客が新しければ 412 になること")
  void staleCustomerVersionIsPreconditionFailed() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    doThrow(new PreconditionFailedException("顧客が他の操作で更新されています。最新の状態を取得してやり直してください"))
        .when(customerService)
        .delete(STORE_ID, "c1", 3L, ACTOR_ID);

    mockMvc
        .perform(
            delete("/customers/c1")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"3\"")
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isPreconditionFailed());
  }

  @Test
  @DisplayName("一覧の行は削除に送る版を持つこと")
  void listRowsCarryTheVersion() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    var row = customer("c1");
    ReflectionTestUtils.setField(row, "version", 2L);
    when(customerService.list(any(), any(), any(), any()))
        .thenReturn(
            new PageImpl<>(
                List.of(new CustomerSummary(row, List.of(), List.of(), false, null, null))));

    mockMvc
        .perform(
            get("/customers")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].version").value(2));
  }

  @Test
  @DisplayName("一覧は名乗られた店舗の id で service を呼ぶこと")
  void listPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(customerService.list(any(), any(), any(), any())).thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/customers")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isOk());

    verify(customerService).list(eq(STORE_ID), isNull(), isNull(), any(Pageable.class));
  }

  @Test
  @DisplayName("作成は名乗られた店舗の id で service を呼ぶこと")
  void createPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(customerService.create(any(), any(), anyLong()))
        .thenReturn(new CustomerDetail(customer("c1"), List.of(), null, null));

    mockMvc
        .perform(
            post("/customers")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"山田太郎\"}")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isCreated());

    verify(customerService).create(eq(STORE_ID), any(), eq(ACTOR_ID));
  }

  private static Customer customer(String id) {
    Customer customer = Customer.builder().build();
    customer.setId(id);
    return customer;
  }
}
