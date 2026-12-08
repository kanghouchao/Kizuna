package com.kizuna.order.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.customer.application.MemberCustomerConflictException;
import com.kizuna.order.api.dto.OrderMapperImpl;
import com.kizuna.order.application.GuestOrderApplicationCommand;
import com.kizuna.order.application.GuestOrderApplicationReceipt;
import com.kizuna.order.application.GuestOrderApplicationService;
import com.kizuna.order.application.OrderApplicationDetail;
import com.kizuna.order.application.OrderApplicationItem;
import com.kizuna.order.application.OrderDetail;
import com.kizuna.order.application.OrderPreview;
import com.kizuna.order.application.OrderQueryService;
import com.kizuna.order.application.OrderService;
import com.kizuna.order.domain.Order;
import com.kizuna.order.domain.OrderApplication;
import com.kizuna.order.domain.OrderApplicationStatus;
import com.kizuna.order.domain.OrderApplicationView;
import com.kizuna.order.domain.OrderCourses;
import com.kizuna.order.domain.OrderView;
import com.kizuna.order.infrastructure.GuestApplicationRateLimiter;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 予約受付箱（申請の一覧・確定・謝絶）の授権と契約の単体テスト。 */
@WebMvcTest(OrderApplicationController.class)
@Import({
  OrderApplicationControllerTest.MethodSecurityConfig.class,
  StoreScopeHolder.class,
  OrderMapperImpl.class
})
class OrderApplicationControllerTest {

  private static final long USER_ID = 42L;

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  /** ヘッダで名乗る店舗。既定値と紛れない値にして、handler が名乗られた店舗をそのまま渡すことを見る。 */
  private static final Long STORE_ID = 7L;

  private static final String CONFIRMATION_BODY =
      "{\"course_id\":\"course-1\",\"business_date\": \"2026-08-20\", \"pax\": 2}";

  @Autowired private MockMvc mockMvc;

  @MockitoBean private OrderService orderService;
  @MockitoBean private OrderQueryService orderQueryService;
  @MockitoBean private GuestOrderApplicationService guestOrderApplicationService;
  @MockitoBean private GuestApplicationRateLimiter guestApplicationRateLimiter;

  // CurrentStoreArgumentResolver（引数解決器）は @WebMvcTest に自動で取り込まれるため、
  // その依存もモックで満たす必要がある。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @BeforeEach
  void storeScope() {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(1L, 7L)));
  }

  @Test
  @DisplayName("受付箱が要求された群と希望日の早い順のページを読み口へ渡すこと")
  void listForwardsTheRequestedStatusesAndPage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<Set<OrderApplicationStatus>> statusesCaptor = ArgumentCaptor.captor();
    ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
    when(orderQueryService.listApplications(
            eq(STORE_ID), statusesCaptor.capture(), pageableCaptor.capture()))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            storeGet("/order-applications?statuses=PENDING&page=1&size=5")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(statusesCaptor.getValue()).containsExactly(OrderApplicationStatus.PENDING);
    assertThat(pageableCaptor.getValue().getPageNumber()).isEqualTo(1);
    assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(5);
    assertThat(pageableCaptor.getValue().getSort())
        .isEqualTo(Sort.by(OrderApplication::getBusinessDate, OrderApplication::getId));
  }

  @Test
  @DisplayName("受注管理権限があれば申請を確定・謝絶でき、確定は生成した受注を 201 で返すこと")
  void confirmAndDeclineAreAllowedForOrderManage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.confirmApplication(any(), any(), anyLong(), any(), anyLong(), anyBoolean()))
        .thenReturn(confirmedOrder());

    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation", CONFIRMATION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isCreated());
    // 謝絶は結果を読まれない操作なので 204（本体なし）で返る。
    mockMvc
        .perform(
            storePost("/order-applications/a1/refusal", "{\"reason\": \"満席\"}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isNoContent());
    verify(orderService).declineApplication(STORE_ID, "a1", 4L, "満席", USER_ID);
  }

  @Test
  @DisplayName("申請の確定・試算・謝絶は If-Match が無ければ 428 で撥ね、サービスへ届かないこと")
  void applicationWritesWithoutIfMatchArePreconditionRequired() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    for (var request :
        List.of(
            bareStorePost("/order-applications/a1/confirmation", CONFIRMATION_BODY),
            bareStorePost("/order-applications/a1/confirmation-preview", CONFIRMATION_BODY),
            bareStorePost("/order-applications/a1/refusal", "{\"reason\": \"満席\"}"))) {
      mockMvc
          .perform(request.with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
          .andExpect(status().isPreconditionRequired());
    }
    verifyNoInteractions(orderService);
  }

  @Test
  @DisplayName("申請の詳細は確定・謝絶で送り返す版を返すこと")
  void applicationDetailCarriesTheVersion() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderQueryService.applicationDetail(STORE_ID, "a1"))
        .thenReturn(
            new OrderApplicationDetail(
                pendingApplication(), null, List.of(), List.of(), null, null));

    mockMvc
        .perform(storeGet("/order-applications/a1").with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(4));
  }

  @Test
  @DisplayName("受注管理権限が無ければ受付箱の一覧・確定・謝絶がいずれも拒否されること")
  void everyRouteIsRejectedWithoutOrderManage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            storeGet("/order-applications?statuses=PENDING")
                .with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation", CONFIRMATION_BODY)
                .with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            storePost("/order-applications/a1/refusal", "{\"reason\": \"満席\"}")
                .with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(orderService);
  }

  @Test
  @DisplayName("営業日を伴わない確定は契約で撥ねられること")
  void confirmationRequiresTheBusinessDate() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation", "{\"pax\": 2}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(orderService);
  }

  @Test
  @DisplayName("理由の無い謝絶は契約で撥ねられること")
  void refusalRequiresAReason() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    // 空白だけの理由も「書いていない」と同じに扱う
    mockMvc
        .perform(
            storePost("/order-applications/a1/refusal", "{\"reason\": \"   \"}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(
            storePost("/order-applications/a1/refusal", "{}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(orderService);
  }

  @Test
  @DisplayName("列長を超える謝絶の理由は 400 で撥ねられること（DB のエラーにしない）")
  void refusalWithAnOverlongReasonIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    String body = "{\"reason\": \"" + "あ".repeat(501) + "\"}";

    mockMvc
        .perform(
            storePost("/order-applications/a1/refusal", body)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(orderService);

    // 正向対照: 上限ちょうどは通る（謝絶は結果を読まれない操作なので 204）
    mockMvc
        .perform(
            storePost("/order-applications/a1/refusal", "{\"reason\": \"" + "あ".repeat(500) + "\"}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isNoContent());
  }

  @Test
  @DisplayName("顧客管理権限が無い実行者の確定・試算は、顧客管理権限なしとして service へ渡ること")
  void confirmationAndPreviewPassNoCustomerManagementWithoutThePermission() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.confirmApplication(any(), any(), anyLong(), any(), anyLong(), anyBoolean()))
        .thenReturn(confirmedOrder());

    when(orderService.previewConfirmation(any(), any(), anyLong(), any(), anyLong(), anyBoolean()))
        .thenReturn(emptyPreview());

    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation", CONFIRMATION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isCreated());
    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation-preview", CONFIRMATION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk());

    verify(orderService).confirmApplication(any(), eq("a1"), eq(4L), any(), anyLong(), eq(false));
    verify(orderService).previewConfirmation(any(), eq("a1"), eq(4L), any(), anyLong(), eq(false));
  }

  @Test
  @DisplayName("顧客管理権限がある実行者の確定・試算は、顧客管理権限ありとして service へ渡ること")
  void confirmationAndPreviewPassCustomerManagementWithThePermission() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.confirmApplication(any(), any(), anyLong(), any(), anyLong(), anyBoolean()))
        .thenReturn(confirmedOrder());

    when(orderService.previewConfirmation(any(), any(), anyLong(), any(), anyLong(), anyBoolean()))
        .thenReturn(emptyPreview());

    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation", CONFIRMATION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isCreated());
    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation-preview", CONFIRMATION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isOk());

    verify(orderService).confirmApplication(any(), eq("a1"), eq(4L), any(), anyLong(), eq(true));
    verify(orderService).previewConfirmation(any(), eq("a1"), eq(4L), any(), anyLong(), eq(true));
  }

  @Test
  @DisplayName("関連の並行成立に敗れた確定は取り直され、成功応答になること")
  void confirmationLosingTheLinkRaceIsRetried() throws Exception {
    // 敗者の収束をここで固定する。統合テストの並行確定は「2 つの確定が実際に競った」ことを
    // 保証できない（勝者が先に commit すれば敗者は素直に再利用の枝へ落ちる）ため、取り直しの
    // 配線そのものは決定的なこの単体テストが受け持つ。
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.confirmApplication(any(), any(), anyLong(), any(), anyLong(), anyBoolean()))
        .thenThrow(new MemberCustomerConflictException())
        .thenReturn(confirmedOrder());

    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation", CONFIRMATION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isCreated());

    verify(orderService, times(2))
        .confirmApplication(any(), any(), anyLong(), any(), anyLong(), anyBoolean());
  }

  @Test
  void confirmationReturnsConflictAfterOneRetry() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.confirmApplication(any(), any(), anyLong(), any(), anyLong(), anyBoolean()))
        .thenThrow(new MemberCustomerConflictException());
    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation", CONFIRMATION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isConflict());
    verify(orderService, times(2))
        .confirmApplication(any(), any(), anyLong(), any(), anyLong(), anyBoolean());
  }

  @Test
  @DisplayName("関連以外の整合性違反では確定を取り直さないこと")
  void confirmationDoesNotRetryOnOtherIntegrityViolations() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.confirmApplication(any(), any(), anyLong(), any(), anyLong(), anyBoolean()))
        .thenThrow(integrityViolation("uq_t_users_email"));

    // 写像を持たない違反は実装欠陥として全域ハンドラの分類（一意違反 = 409）へ落とす
    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation", CONFIRMATION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isConflict());

    verify(orderService, times(1))
        .confirmApplication(any(), any(), anyLong(), any(), anyLong(), anyBoolean());
  }

  @Test
  @DisplayName("列長を超える新規顧客の氏名・電話番号は 400 で撥ねられること（DB のエラーにしない）")
  void confirmationWithAnOverlongNewCustomerIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    String overlongName =
        "{\"course_id\":\"course-1\",\"business_date\": \"2026-08-20\", \"pax\": 2, \"new_customer\": {\"name\": \""
            + "あ".repeat(256)
            + "\"}}";
    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation", overlongName)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());

    String overlongPhone =
        "{\"course_id\":\"course-1\",\"business_date\": \"2026-08-20\", \"pax\": 2, \"new_customer\": {\"name\": \"ゲスト花子\","
            + " \"phone_number\": \""
            + "1".repeat(51)
            + "\"}}";
    mockMvc
        .perform(
            storePost("/order-applications/a1/confirmation", overlongPhone)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(orderService);
  }

  @Test
  @DisplayName("受付箱の行に台帳・会計の項目が存在しないこと（申請は受注の前室に閉じる）")
  void applicationRowCarriesOnlyApplicationFields() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderQueryService.listApplications(any(), any(), any()))
        .thenReturn(new PageImpl<>(List.of(pendingApplication())));

    mockMvc
        .perform(
            storeGet("/order-applications?statuses=PENDING")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].id").value("a1"))
        .andExpect(jsonPath("$.content[0].version").value(4))
        .andExpect(jsonPath("$.content[0].total_fee").doesNotExist());
  }

  /** 制約名を持つ整合性違反。全域ハンドラの一意違反判定（SQLSTATE 23505）も通る形にする。 */
  private static DataIntegrityViolationException integrityViolation(String constraintName) {
    return new DataIntegrityViolationException(
        "duplicate",
        new ConstraintViolationException(
            "could not execute statement",
            new SQLException("duplicate key value", "23505"),
            constraintName));
  }

  private static final String GUEST_BODY =
      "{\"contact_consent\":{\"version\":\"1\",\"business_allowed\":true,\"marketing_allowed\":false},"
          + "\"business_date\": \"2026-08-20\", \"pax\": 2,"
          + " \"contact_snapshot\": {\"name\": \"ゲスト花子\", \"phone_number\": \"09012345678\"}}";

  @Test
  @DisplayName("ゲスト予約申請が受け付けられ、受付番号だけが 201 で返ること")
  void guestRequestIsAcceptedAndReturnsOnlyTheIdentifier() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(guestApplicationRateLimiter.tryConsume(any(), any())).thenReturn(true);
    when(guestOrderApplicationService.request(
            eq(STORE_ID), any(GuestOrderApplicationCommand.class)))
        .thenReturn(new GuestOrderApplicationReceipt("app-1"));

    mockMvc
        .perform(guestPost(GUEST_BODY))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").value("app-1"))
        // 申請の内容は返さない — 送った本人だけが読めることを保証する手立てがこの経路には無い
        .andExpect(jsonPath("$.contact_snapshot").doesNotExist());
  }

  @Test
  @DisplayName("連絡先を欠いたゲスト予約申請が 400 で撥ねられること")
  void guestRequestWithoutContactIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(guestApplicationRateLimiter.tryConsume(any(), any())).thenReturn(true);

    mockMvc
        .perform(guestPost("{\"business_date\": \"2026-08-20\", \"pax\": 2}"))
        .andExpect(status().isBadRequest());

    // 折返し先の無い申請は処理のしようがないため、行を起こす前に撥ねる
    verifyNoInteractions(guestOrderApplicationService);
  }

  @Test
  @DisplayName("列長を超えるゲスト予約申請の連絡先は 400 で撥ねられること（DB のエラーにしない）")
  void guestRequestWithAnOverlongContactIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(guestApplicationRateLimiter.tryConsume(any(), any())).thenReturn(true);

    String overlongName =
        "{\"business_date\": \"2026-08-20\", \"pax\": 2, \"contact_snapshot\": {\"name\": \""
            + "あ".repeat(256)
            + "\", \"phone_number\": \"09012345678\"}}";
    mockMvc.perform(guestPost(overlongName)).andExpect(status().isBadRequest());

    String overlongPhone =
        "{\"business_date\": \"2026-08-20\", \"pax\": 2, \"contact_snapshot\": {\"name\": \"ゲスト花子\","
            + " \"phone_number\": \""
            + "1".repeat(51)
            + "\"}}";
    mockMvc.perform(guestPost(overlongPhone)).andExpect(status().isBadRequest());
    verifyNoInteractions(guestOrderApplicationService);
  }

  @Test
  @DisplayName("流量制限を超えたゲスト予約申請が 429 になり、申請が起きないこと")
  void guestRequestOverTheRateLimitIsRefused() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(guestApplicationRateLimiter.tryConsume(any(), any())).thenReturn(false);

    mockMvc.perform(guestPost(GUEST_BODY)).andExpect(status().isTooManyRequests());

    verifyNoInteractions(guestOrderApplicationService);
  }

  @Test
  @DisplayName("流量を数える発信元に X-Forwarded-For の末尾を使うこと（手前の要素は申請者が書ける）")
  void guestRequestCountsTheProxyAppendedHop() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(guestApplicationRateLimiter.tryConsume(any(), any())).thenReturn(true);
    when(guestOrderApplicationService.request(anyLong(), any(GuestOrderApplicationCommand.class)))
        .thenReturn(new GuestOrderApplicationReceipt("app-1"));

    mockMvc
        .perform(guestPost(GUEST_BODY).header("X-Forwarded-For", "10.0.0.9, 203.0.113.7"))
        .andExpect(status().isCreated());

    ArgumentCaptor<String> origin = ArgumentCaptor.forClass(String.class);
    verify(guestApplicationRateLimiter).tryConsume(eq(STORE_ID), origin.capture());
    assertThat(origin.getValue()).isEqualTo("203.0.113.7");
  }

  /** 匿名の来訪者を模す。店舗文脈だけをヘッダで名乗り、認証主体は載せない。 */
  private MockHttpServletRequestBuilder guestPost(String body) {
    return post("/order-applications/public")
        .header("X-Store-ID", STORE_ID.toString())
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private static OrderPreview emptyPreview() {
    return new OrderPreview(
        "token",
        Order.calculateNewWith(OrderCourses.course("基本", 60, 0), List.of(), List.of()),
        null,
        List.of(),
        List.of());
  }

  private static OrderDetail confirmedOrder() {
    // thenReturn の引数の中で作られるので、when を使わない答え方で組む（進行中の stubbing を壊さない）
    OrderView view =
        mock(
            OrderView.class,
            invocation ->
                "getId".equals(invocation.getMethod().getName())
                    ? "order-1"
                    : RETURNS_DEFAULTS.answer(invocation));
    return new OrderDetail(view, null, List.of(), 0, 0, List.of(), List.of());
  }

  private static OrderApplicationItem pendingApplication() {
    OrderApplicationView view =
        mock(
            OrderApplicationView.class,
            invocation ->
                switch (invocation.getMethod().getName()) {
                  case "getId" -> "a1";
                  case "getStatus" -> OrderApplicationStatus.PENDING;
                  case "getVersion" -> 4L;
                  default -> RETURNS_DEFAULTS.answer(invocation);
                });
    return new OrderApplicationItem(view, false);
  }

  /** 申請への書き込みには、画面と同じく読んだ版（4）を {@code If-Match} で添える。 */
  private MockHttpServletRequestBuilder storePost(String path, String body) {
    var request = bareStorePost(path, body);
    return path.matches("/order-applications/a1/(confirmation|confirmation-preview|refusal)")
        ? request.header("If-Match", "\"4\"")
        : request;
  }

  private MockHttpServletRequestBuilder bareStorePost(String path, String body) {
    return post(path)
        .header("X-Store-ID", STORE_ID.toString())
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private MockHttpServletRequestBuilder storeGet(String path) {
    return get(path).header("X-Store-ID", STORE_ID.toString());
  }
}
