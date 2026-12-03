package com.kizuna.customer.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.customer.application.CustomerCommands.MergeExecution;
import com.kizuna.customer.application.CustomerMergeService;
import com.kizuna.customer.domain.CustomerMerge;
import com.kizuna.customer.domain.CustomerMergeView;
import com.kizuna.shared.exception.CommonExceptionHandler;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

/**
 * 統合履歴の読み口の授権と契約の単体テスト。
 *
 * <p>実行（{@code POST}）と読み（{@code GET}）が同じパスに載るので、権限の要求が両方に掛かっていることと、 続きの位置・件数が素通しで渡ることを固定する。
 */
@WebMvcTest(CustomerMergeController.class)
@Import({
  CustomerMergeControllerTest.MethodSecurityConfig.class,
  StoreScopeHolder.class,
  CommonExceptionHandler.class
})
class CustomerMergeControllerTest {

  private static final Long STORE_ID = 7L;
  private static final long ACTOR_ID = 42L;

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  @Autowired private MockMvc mockMvc;

  @MockitoBean private CustomerMergeService customerMergeService;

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
  @DisplayName("履歴は向き・相手の行・実行者・移した件数を snake_case で返すこと")
  void historyExposesTheEvidenceInSnakeCase() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    var row = historyRow();
    when(customerMergeService.history(eq(STORE_ID), anyString(), any()))
        .thenReturn(new PageImpl<>(List.of(row)));

    mockMvc
        .perform(storeGet("/customers/c1/merges", "PERM_CUSTOMER_MERGE"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].direction").value("SURVIVING"))
        .andExpect(jsonPath("$.content[0].counterpart_customer_id").value("c2"))
        .andExpect(jsonPath("$.content[0].counterpart_customer_name").value("山田太郎"))
        .andExpect(jsonPath("$.content[0].merged_by_name").value("田中花子"))
        .andExpect(jsonPath("$.content[0].moved_order_count").value(3))
        .andExpect(jsonPath("$.content[0].moved_link_count").value(1));
  }

  @Test
  @DisplayName("履歴は新しい統合から並べたページで返ること")
  void historyIsAPageNewestFirst() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    var pageable = ArgumentCaptor.forClass(Pageable.class);
    when(customerMergeService.history(eq(STORE_ID), eq("c1"), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

    mockMvc
        .perform(storeGet("/customers/c1/merges", "PERM_CUSTOMER_MERGE"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(pageable.getValue().getSort())
        .isEqualTo(Sort.by(Sort.Direction.DESC, CustomerMerge::getMergedAt, CustomerMerge::getId));
  }

  @Test
  @DisplayName("統合権限を持たない利用者は履歴を読めず、読み口にも届かないこと")
  void historyIsForbiddenWithoutTheMergePermission() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(storeGet("/customers/c1/merges", "PERM_CUSTOMER_MANAGE"))
        .andExpect(status().isForbidden());

    // 履歴は誰がどの顧客を畳んだかを明かす。拒否は読み取りの手前で成立していること
    verify(customerMergeService, never()).history(any(), anyString(), any());
  }

  @Autowired private ObjectMapper json;

  @Test
  void acceptsFiveHundredCharactersAfterStrippingReason() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    String reason = "理由".repeat(250);
    when(customerMergeService.merge(any(), anyString(), any(), anyLong()))
        .thenReturn(
            CustomerMerge.record(
                STORE_ID,
                "c1",
                "c2",
                1L,
                OffsetDateTime.parse("2026-08-10T10:00:00+09:00"),
                0,
                0,
                0,
                reason,
                null));
    mockMvc.perform(mergeRequest(" \t" + reason + "\n　")).andExpect(status().isOk());
    var captured = ArgumentCaptor.forClass(MergeExecution.class);
    verify(customerMergeService).merge(eq(STORE_ID), anyString(), captured.capture(), eq(ACTOR_ID));
    assertThat(captured.getValue().operationReason()).isEqualTo(reason);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" \t\n　", "too-long"})
  void rejectsEmptyOrOversizedNormalizedReason(String reason) throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    mockMvc
        .perform(mergeRequest("too-long".equals(reason) ? "理".repeat(501) : reason))
        .andExpect(status().isBadRequest());
    verify(customerMergeService, never()).merge(any(), anyString(), any(), anyLong());
  }

  @Test
  @DisplayName("優先指定のキーを欠いた統合は 400 で、null の明示と区別されること")
  void rejectsPreferredContactsMissingAKey() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    var body =
        json.createObjectNode()
            .put("merged_customer_id", "c2")
            .put("preview_token", "proof")
            .put("warnings_acknowledged", true)
            .put("operation_reason", "理由");
    body.putObject("preferred_contacts").putNull("phone").putNull("email");
    mockMvc
        .perform(
            post("/customers/c1/merges")
                .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE", "PERM_CUSTOMER_MERGE"))
                .header("X-Store-ID", STORE_ID.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.toString()))
        .andExpect(status().isBadRequest());
    verify(customerMergeService, never()).merge(any(), anyString(), any(), anyLong());
  }

  private MockHttpServletRequestBuilder mergeRequest(String reason) {
    var body =
        json.createObjectNode()
            .put("merged_customer_id", "c2")
            .put("preview_token", "proof")
            .put("warnings_acknowledged", true)
            .put("operation_reason", reason);
    body.putObject("preferred_contacts").putNull("phone").putNull("email").putNull("line");
    return post("/customers/c1/merges")
        .with(jwtUser(ACTOR_ID, "PERM_CUSTOMER_MANAGE", "PERM_CUSTOMER_MERGE"))
        .header("X-Store-ID", STORE_ID.toString())
        .contentType(MediaType.APPLICATION_JSON)
        .content(body.toString());
  }

  private MockHttpServletRequestBuilder storeGet(String path, String... authorities) {
    return get(path).header("X-Store-ID", STORE_ID.toString()).with(jwtUser(ACTOR_ID, authorities));
  }

  /** パスの c1 が存続行として受けた統合。相手は被統合行の c2。 */
  private static CustomerMergeView historyRow() {
    var view = mock(CustomerMergeView.class);
    when(view.getId()).thenReturn("m1");
    when(view.getSurvivingCustomerId()).thenReturn("c1");
    when(view.getMergedCustomerId()).thenReturn("c2");
    when(view.getSurvivingCustomerName()).thenReturn("佐藤一郎");
    when(view.getMergedCustomerName()).thenReturn("山田太郎");
    when(view.getMergedByName()).thenReturn("田中花子");
    when(view.getMergedAt()).thenReturn(OffsetDateTime.parse("2026-08-10T10:00:00+09:00"));
    when(view.getMovedOrderCount()).thenReturn(3);
    when(view.getMovedLinkCount()).thenReturn(1);
    when(view.getMovedContactCount()).thenReturn(0);
    when(view.getOperationReason()).thenReturn("重複を確認");
    return view;
  }
}
