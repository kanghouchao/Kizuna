package com.kizuna.order.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.customer.domain.Customer;
import com.kizuna.order.api.dto.OrderMapperImpl;
import com.kizuna.order.application.BusinessContactPermissions;
import com.kizuna.order.application.OrderAttributionCorrectionService;
import com.kizuna.order.application.OrderAttributionService;
import com.kizuna.order.application.OrderAttributionState;
import com.kizuna.order.application.OrderCompletionResult;
import com.kizuna.order.application.OrderConfirmationConflict;
import com.kizuna.order.application.OrderCorrectionHistory;
import com.kizuna.order.application.OrderCorrectionOutcome;
import com.kizuna.order.application.OrderCorrectionService;
import com.kizuna.order.application.OrderDetail;
import com.kizuna.order.application.OrderPointRollbackPreview;
import com.kizuna.order.application.OrderPointRollbackService;
import com.kizuna.order.application.OrderPoints;
import com.kizuna.order.application.OrderPreview;
import com.kizuna.order.application.OrderQueryService;
import com.kizuna.order.application.OrderService;
import com.kizuna.order.domain.BusinessContactHistory;
import com.kizuna.order.domain.Order;
import com.kizuna.order.domain.OrderCorrection;
import com.kizuna.order.domain.OrderCorrectionSnapshot;
import com.kizuna.order.domain.OrderCourses;
import com.kizuna.order.domain.OrderFeeLineDraft;
import com.kizuna.order.domain.OrderFeeLineKind;
import com.kizuna.order.domain.OrderQueryCriteria;
import com.kizuna.order.domain.OrderServiceAdoption;
import com.kizuna.order.domain.OrderSortKey;
import com.kizuna.order.domain.OrderStatus;
import com.kizuna.order.domain.OrderView;
import com.kizuna.point.application.PointLedgerService.PointRollbackHistory;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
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
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 呼出側の {@code ?sort=} 上書きで一意な副キー id が消えないことの単体テスト（offset ページングの安定性）。 */
@WebMvcTest(OrderController.class)
@Import({
  OrderControllerTest.MethodSecurityConfig.class,
  StoreScopeHolder.class,
  OrderMapperImpl.class
})
class OrderControllerTest {

  private static final long USER_ID = 42L;

  @Test
  void customerPermissionDoesNotExposeOrderContactHistory() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    mockMvc
        .perform(
            get("/orders/o1/business-contact-permission-history")
                .header("X-Store-ID", "1")
                .with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
  }

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  /** 完了の要求本文。会計金額は受け取らず、会計の場で確定した内訳を送る。 */
  private static final String COMPLETION_BODY =
      "{\"fee_lines\":[{\"kind\":\"CREDIT_SURCHARGE\",\"name\":\"会計\",\"amount\":12000}]}";

  /** 完了後訂正の要求本文。門が直せる三組の全量を毎回送る（省略は「値なし」）。 */
  private static final String CORRECTION_BODY =
      "{\"reason\":\"金額の誤記\","
          + "\"actual_arrival_time\":\"20:15:00\",\"actual_end_time\":\"22:40:00\","
          + "\"course_revision_id\":\"revision\","
          + "\"fee_lines\":[{\"kind\":\"CREDIT_SURCHARGE\",\"name\":\"指名料\",\"amount\":15000}]}";

  /** handler が名乗られた店舗をそのまま渡すことを見る店舗。既定値と紛れない値にする。 */
  private static final Long STORE_ID = 7L;

  @Autowired private MockMvc mockMvc;

  @MockitoBean private OrderCorrectionHistory correctionHistory;
  @MockitoBean private OrderService orderService;
  @MockitoBean private OrderQueryService orderQueryService;
  @MockitoBean private BusinessContactPermissions businessContactPermissions;
  @MockitoBean private OrderAttributionService orderAttributionService;
  @MockitoBean private OrderAttributionCorrectionService orderAttributionCorrectionService;
  @MockitoBean private OrderCorrectionService orderCorrectionService;
  @MockitoBean private OrderPointRollbackService orderPointRollbackService;

  // CurrentStoreArgumentResolver（引数解決器）は @WebMvcTest に自動で取り込まれるため、
  // その依存もモックで満たす必要がある。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @BeforeEach
  void storeScope() {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(1L, 7L)));
  }

  @Test
  @DisplayName("顧客の注文履歴は名乗られた店舗の id で service を呼ぶこと")
  void listPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderQueryService.list(any(), any(), any())).thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/orders")
                .param("customer_id", "c1")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk());

    verify(orderQueryService).list(eq(STORE_ID), eq("c1"), any());
  }

  @Test
  @DisplayName("完了は名乗られた店舗の id で service を呼ぶこと")
  void completionPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.complete(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(new OrderCompletionResult(null));

    mockMvc
        .perform(
            post("/orders/o1/completion")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"3\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content(COMPLETION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk());

    verify(orderService).complete(eq(STORE_ID), eq("o1"), eq(3L), any(), eq(USER_ID));
  }

  @Test
  @DisplayName("伝票の再発行は名乗られた店舗の id で service を呼ぶこと")
  void receiptTokenReissuePassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderPointRollbackService.reissueReceiptTokenUnlessRolledBack(any(), any(), anyLong()))
        .thenReturn("raw-token");

    mockMvc
        .perform(
            post("/orders/o1/receipt-token")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isCreated());

    verify(orderPointRollbackService)
        .reissueReceiptTokenUnlessRolledBack(eq(STORE_ID), eq("o1"), eq(USER_ID));
  }

  @Test
  @DisplayName("訂正履歴は名乗られた店舗の id で service を呼ぶこと")
  void correctionHistoryPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
    when(correctionHistory.store(eq(STORE_ID), eq("o1"), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/orders/o1/corrections")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(pageable.getValue().getSort())
        .isEqualTo(
            Sort.by(Sort.Direction.DESC, OrderCorrection::getAfterVersion, OrderCorrection::getId));
  }

  @Test
  @DisplayName("GET /orders?sort=businessDate でも id が副キーとして補われること")
  void listAppendsIdTiebreakerWhenCallerOverridesSort() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
    Page<OrderView> empty = new PageImpl<>(List.of());
    when(orderQueryService.list(any(), any(), pageableCaptor.capture())).thenReturn(empty);

    mockMvc
        .perform(
            get("/orders?sort=businessDate")
                .header("X-Store-ID", "1")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk());

    assertThat(pageableCaptor.getValue().getSort().getOrderFor("id")).isNotNull();
  }

  @Test
  @DisplayName("作業キューが要求された群・検索・並び・ページを読み口へ渡すこと")
  void workQueueForwardsTheRequestedCriteriaAndPage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<OrderQueryCriteria> criteriaCaptor =
        ArgumentCaptor.forClass(OrderQueryCriteria.class);
    ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
    when(orderQueryService.listWorkQueue(any(), criteriaCaptor.capture(), pageableCaptor.capture()))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/orders/work-queue?statuses=CONFIRMED,COMPLETED&customer_name=山田"
                    + "&business_date=2026-08-15&sort_key=PAX&desc=true&page=2&size=5")
                .header("X-Store-ID", "1")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(criteriaCaptor.getValue().statuses())
        .containsExactlyInAnyOrder(OrderStatus.CONFIRMED, OrderStatus.COMPLETED);
    assertThat(criteriaCaptor.getValue().customerName()).isEqualTo("山田");
    assertThat(criteriaCaptor.getValue().businessDate()).isEqualTo(LocalDate.of(2026, 8, 15));
    assertThat(criteriaCaptor.getValue().sortKey()).isEqualTo(OrderSortKey.PAX);
    assertThat(criteriaCaptor.getValue().descending()).isTrue();
    assertThat(pageableCaptor.getValue().getPageNumber()).isEqualTo(2);
    assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(5);
  }

  @Test
  @DisplayName("作業キューの行に伝票トークンとドライバー連絡事項のキーが存在しないこと")
  void workQueueRowCarriesNeitherTheReceiptTokenNorTheDriverMessage() throws Exception {
    // 抑制ではなく型から消えていることを見る。NON_NULL 下では値が null でもキーは消えるので、
    // isNull() では「型に残ったまま詰め忘れただけ」の状態と区別できない。
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderQueryService.listWorkQueue(any(), any(), any()))
        .thenReturn(new PageImpl<>(List.of(view("o1", OrderStatus.CONFIRMED))));

    mockMvc
        .perform(
            storeGet("/orders/work-queue?statuses=CONFIRMED")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].id").value("o1"))
        // 行から取消すとき If-Match で送り返す版
        .andExpect(jsonPath("$.content[0].version").value(6))
        .andExpect(jsonPath("$.content[0].receipt_token").doesNotExist())
        .andExpect(jsonPath("$.content[0].cast_driver_message").doesNotExist());
  }

  @Test
  @DisplayName("アーカイブの行に伝票トークンとドライバー連絡事項のキーが存在しないこと")
  void archiveRowCarriesNeitherTheReceiptTokenNorTheDriverMessage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderQueryService.listArchive(any(), any(), any()))
        .thenReturn(new PageImpl<>(List.of(view("o1", OrderStatus.COMPLETED))));

    mockMvc
        .perform(
            storeGet("/orders/archive?statuses=COMPLETED")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].id").value("o1"))
        .andExpect(jsonPath("$.content[0].receipt_token").doesNotExist())
        .andExpect(jsonPath("$.content[0].cast_driver_message").doesNotExist());
  }

  @Test
  @DisplayName("完了の応答は伝票トークンだけを持ち、受注の項目を載せないこと")
  void completionResponseCarriesOnlyTheReceiptToken() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.complete(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(new OrderCompletionResult("raw-token"));

    mockMvc
        .perform(
            storePost("/orders/o1/completion", COMPLETION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.receipt_token").value("raw-token"))
        .andExpect(jsonPath("$.id").doesNotExist())
        .andExpect(jsonPath("$.status").doesNotExist());
  }

  @Test
  @DisplayName("明細の要素が null の完了要求は 400 で撥ねられること")
  void completionRejectsANullFeeLineElement() throws Exception {
    // 要素の null は契約の段で止める。素通しすると写像が null を触って 500 に化ける
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            storePost("/orders/o1/completion", "{\"fee_lines\":[null]}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());

    verify(orderService, never()).complete(any(), any(), anyLong(), any(), anyLong());
  }

  @Test
  @DisplayName("会員へ帰属した完了では伝票トークンのキーごと消えること")
  void completionOfAMemberOrderOmitsTheReceiptTokenKey() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.complete(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(new OrderCompletionResult(null));

    mockMvc
        .perform(
            storePost("/orders/o1/completion", COMPLETION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.receipt_token").doesNotExist());
  }

  @Test
  @DisplayName("ページと検索を指定しない作業キューは先頭ページを絞り込みなしで読むこと")
  void workQueueStartsFromTheFirstPageWithoutFilters() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<OrderQueryCriteria> criteriaCaptor =
        ArgumentCaptor.forClass(OrderQueryCriteria.class);
    ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
    when(orderQueryService.listWorkQueue(any(), criteriaCaptor.capture(), pageableCaptor.capture()))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/orders/work-queue?statuses=CONFIRMED&customer_name=")
                .header("X-Store-ID", "1")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk());

    assertThat(pageableCaptor.getValue().getPageNumber()).isZero();
    assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(20);
    // 空欄の検索語は「送っていない」と同じ。述語を組むと全件が条件から漏れる
    assertThat(criteriaCaptor.getValue().customerName()).isNull();
    assertThat(criteriaCaptor.getValue().businessDate()).isNull();
  }

  @Test
  @DisplayName("アーカイブが群と並びを読み口へ渡し、ページャで辿れること")
  void archiveForwardsTheRequestedCriteriaAndPage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<OrderQueryCriteria> criteriaCaptor =
        ArgumentCaptor.forClass(OrderQueryCriteria.class);
    ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
    when(orderQueryService.listArchive(any(), criteriaCaptor.capture(), pageableCaptor.capture()))
        .thenReturn(Page.empty());

    mockMvc
        .perform(
            get("/orders/archive?statuses=CANCELLED&sort_key=BUSINESS_DATE&page=2&size=5")
                .header("X-Store-ID", "1")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk());

    assertThat(criteriaCaptor.getValue().statuses()).containsExactly(OrderStatus.CANCELLED);
    assertThat(pageableCaptor.getValue().getPageNumber()).isEqualTo(2);
    assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(5);
  }

  @Test
  @DisplayName("受注管理権限が無ければ群読み口を読めないこと")
  void groupReadsAreRejectedWithoutOrderManage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            get("/orders/work-queue?statuses=CONFIRMED")
                .header("X-Store-ID", "1")
                .with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            get("/orders/archive?statuses=COMPLETED")
                .header("X-Store-ID", "1")
                .with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(orderService);
  }

  @Test
  @DisplayName("受注管理権限があれば完了処理と事前計算を呼べること")
  void completionAndPreviewAreAllowedForOrderManage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.complete(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(new OrderCompletionResult(null));
    when(orderService.completionPreview(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(
            new OrderPreview(
                "token",
                Order.calculateNewWith(OrderCourses.course("基本", 60, 0), List.of(), List.of()),
                null,
                List.of(),
                List.of()));

    mockMvc
        .perform(
            storePost("/orders/o1/completion", COMPLETION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk());
    mockMvc
        .perform(
            storePost("/orders/o1/completion-preview", COMPLETION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName("試算の応答は確認値・残高・利用資格を返し、新しく採用する明細の採用時刻は返さないこと")
  void completionPreviewMapsTheResultIntoTheResponse() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    var quote =
        Order.calculateNewWith(
            OrderCourses.course("基本", 60, 12000),
            List.of(),
            List.of(
                new OrderFeeLineDraft(
                    null,
                    OrderFeeLineKind.SURCHARGE,
                    "加算",
                    1000,
                    null,
                    0,
                    new OrderServiceAdoption(
                        "s1", "r1", 2, "CURRENT_SETTING", OffsetDateTime.now()))));
    when(orderService.completionPreview(any(), eq("o1"), eq(3L), any(), eq(USER_ID)))
        .thenReturn(
            new OrderPreview(
                "token",
                quote,
                new OrderPoints(true, 800L, "123456789012", 100, 300, 130),
                List.of(),
                List.of()));

    mockMvc
        .perform(
            storePost("/orders/o1/completion-preview", COMPLETION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.confirmation_token").value("token"))
        .andExpect(jsonPath("$.course.name").value("基本"))
        .andExpect(jsonPath("$.fee_lines[1].revision_number").value(2))
        .andExpect(jsonPath("$.fee_lines[1].adopted_at").doesNotExist())
        .andExpect(jsonPath("$.points.point_balance").value(800))
        .andExpect(jsonPath("$.points.redemption_eligible").value(true))
        .andExpect(jsonPath("$.points.grant_points").value(130))
        .andExpect(jsonPath("$.requires_attention").value(false));
  }

  @Test
  @DisplayName("受注管理権限が無ければ完了処理と事前計算が拒否されること")
  void completionAndPreviewAreRejectedWithoutOrderManage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            storePost("/orders/o1/completion", COMPLETION_BODY)
                .with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            storePost("/orders/o1/completion-preview", COMPLETION_BODY)
                .with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("会計金額を伴わない完了要求は契約で撥ねられること")
  void completionRequiresTheTotalFee() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    // 未指定を 0 として黙って通すと、付与なしの完了が事故として成立する
    mockMvc
        .perform(
            storePost("/orders/o1/completion", "{\"use_points\": 100}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("汎用更新の契約はキャスト・受付担当の省略を受け付けること（可否は受注の状態が決める）")
  void orderUpdateContractAcceptsAnOmittedCastAndReceptionist() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.update(any(), any(), anyLong(), any(), anyLong(), anyBoolean()))
        .thenReturn(
            new OrderDetail(
                view("o1", OrderStatus.CONFIRMED), null, List.of(), 0, 0, List.of(), List.of()));

    // 省略を契約で撥ねると、指名・受付担当が未設定のまま確定した受注が編集できなくなる。
    // 「既にある指名・受付担当は外せない」判定は受注の状態を見るサービス層が持つ（OrderServiceTest）。
    // 店舗起点の受注に対する 400 が経路として維持されることは MemberOrderIT が通しで固定する。
    mockMvc
        .perform(storePut("/orders/o1", "{\"pax\": 3}").with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk());
    mockMvc
        .perform(
            storePut("/orders/o1", "{\"cast_id\": \"cast-1\", \"pax\": 3}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName("列に収まらない連絡先は契約で撥ねられること")
  void orderCreateRejectsContactLongerThanItsColumn() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    // 受付時の連絡先が t_orders へ入る。契約で撥ねないと、溢れた値は
    // 挿入時の SQLSTATE 22001 になり、理由の分かる 400 ではなく 500 で返る
    String body =
        "{\"receptionist_id\": 1, \"business_date\": \"2026-08-12\", \"cast_id\": \"cast-1\""
            + ", \"customer_selection\":{\"mode\":\"NONE\"},\"contact_snapshot\": {\"name\": \""
            + "あ".repeat(256)
            + "\"}}";

    mockMvc
        .perform(storePost("/orders", body).with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(orderService);
  }

  @Test
  @DisplayName("汎用更新の契約でも人数の下限は撥ねられること")
  void orderUpdateStillRejectsAnInvalidPax() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(storePut("/orders/o1", "{\"pax\": 0}").with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("受注管理も店長権限も無ければ帰属の閲覧・無効化・伝票の再発行がいずれも拒否されること")
  void attributionCorrectionIsRejectedWithoutOrderManage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(storeGet("/orders/o1/attribution").with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            storePost(
                    "/orders/o1/attribution/invalidation",
                    "{\"attribution_id\": 1, \"reason\": \"取り違え\"}")
                .with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            storePost("/orders/o1/receipt-token").with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(orderAttributionService);
  }

  @Test
  @DisplayName("伝票トークンの再発行は新たな資源を生むので 201 で返ること")
  void receiptTokenReissueRespondsCreated() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderPointRollbackService.reissueReceiptTokenUnlessRolledBack(any(), any(), anyLong()))
        .thenReturn("raw-token");

    mockMvc
        .perform(storePost("/orders/o1/receipt-token").with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.receipt_token").value("raw-token"));
  }

  @Test
  @DisplayName("受注管理だけの店員は帰属を無効化できず、台帳の訂正にも届かないこと")
  void invalidationAndCorrectionRequirePointAdjust() throws Exception {
    // 不可逆で準金銭的な訂正の一段目だけを店員に許すと、二段目の台帳訂正を実行できない者が訂正を始められ、
    // やり残しが人を跨いで残る（ADR 0012）。要求そのものは妥当な形なので、撥ねているのは権限だけである。
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            storePost(
                    "/orders/o1/attribution/invalidation",
                    "{\"attribution_id\": 1, \"reason\": \"取り違え\"}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            storePost(
                    "/orders/o1/attribution/correction",
                    "{\"attribution_id\": 1, \"points\": 100, \"reason\": \"取り違え\","
                        + " \"idempotency_key\": \"k1\"}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            storeGet("/orders/o1/attribution/correction?attribution_id=1")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(orderAttributionService);
    verifyNoInteractions(orderAttributionCorrectionService);
  }

  @Test
  @DisplayName("理由の無い無効化は撥ねられ、サービスへ届かないこと")
  void invalidationWithoutAReasonIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            storePost(
                    "/orders/o1/attribution/invalidation",
                    "{\"attribution_id\": 1, \"reason\": \" \"}")
                .with(jwtUser(USER_ID, "PERM_POINT_ADJUST")))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(
            storePost("/orders/o1/attribution/invalidation", "{}")
                .with(jwtUser(USER_ID, "PERM_POINT_ADJUST")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(orderAttributionService);
  }

  @Test
  @DisplayName("対象の帰属記録を名指さない無効化は撥ねられ、サービスへ届かないこと")
  void invalidationWithoutATargetIsRejected() throws Exception {
    // 受注から対象を導く形へ戻ると、画面が見ていた記録と別の記録を消しうる
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            storePost("/orders/o1/attribution/invalidation", "{\"reason\": \"取り違え\"}")
                .with(jwtUser(USER_ID, "PERM_POINT_ADJUST")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(orderAttributionService);
  }

  @Test
  @DisplayName("列長を超える取消の理由は 400 で撥ねられること（DB のエラーにしない）")
  void cancellationWithAnOverlongReasonIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    String body = "{\"reason\": \"" + "あ".repeat(501) + "\"}";

    mockMvc
        .perform(
            storePost("/orders/o1/cancellation", body).with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(orderService);

    // 正向対照: 上限ちょうどは通る（取消は結果を読まれない操作なので 204）
    mockMvc
        .perform(
            storePost("/orders/o1/cancellation", "{\"reason\": \"" + "あ".repeat(500) + "\"}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isNoContent());
  }

  @Test
  @DisplayName("理由の無い取消は 400 で撥ねられること")
  void cancellationWithoutAReasonIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    // 理由は取消の根拠そのもの。空白だけの理由も「書いていない」と同じに扱う
    mockMvc
        .perform(
            storePost("/orders/o1/cancellation", "{\"reason\": \"   \"}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(orderService);
  }

  @Test
  @DisplayName("受注管理権限が無ければ取消が拒否されること")
  void cancellationIsRejectedWithoutOrderManage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            storePost("/orders/o1/cancellation", "{\"reason\": \"客都合\"}")
                .with(jwtUser(USER_ID, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(orderService);
  }

  @Test
  @DisplayName("列長を超える理由は 400 で撥ねられること（DB のエラーにしない）")
  void invalidationWithAnOverlongReasonIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    String body = "{\"attribution_id\": 1, \"reason\": \"" + "あ".repeat(501) + "\"}";

    mockMvc
        .perform(
            storePost("/orders/o1/attribution/invalidation", body)
                .with(jwtUser(USER_ID, "PERM_POINT_ADJUST")))
        .andExpect(status().isBadRequest());

    // 正向対照: 上限ちょうどは通る
    when(orderAttributionService.invalidate(any(), any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(OrderAttributionState.none());
    mockMvc
        .perform(
            storePost(
                    "/orders/o1/attribution/invalidation",
                    "{\"attribution_id\": 1, \"reason\": \"" + "あ".repeat(500) + "\"}")
                .with(jwtUser(USER_ID, "PERM_POINT_ADJUST")))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName("巻き戻し済みの受注へは伝票を再発行しないこと（使えない QR を店舗へ渡さない）")
  void receiptTokenIsNotReissuedForARolledBackOrder() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderPointRollbackService.reissueReceiptTokenUnlessRolledBack(eq(1L), eq("o1"), anyLong()))
        .thenThrow(new ServiceException("ポイントを巻き戻した受注には伝票を再発行できません"));

    mockMvc
        .perform(
            storePost("/orders/o1/receipt-token", "").with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
    verify(orderAttributionService, never()).reissueReceiptToken(any(), any(), anyLong());
  }

  @Test
  @DisplayName("巻き戻しと下見は POINT_ADJUST が無ければ拒否されること")
  void pointRollbackIsRejectedWithoutPointAdjust() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            storePost(
                    "/orders/o1/point-rollback",
                    "{\"reason\": \"誤完了\",\"expected_offset_amount\":300}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            storeGet("/orders/o1/point-rollback-preview")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(orderPointRollbackService);
  }

  @Test
  @DisplayName("受注管理を持たない救済担当者は下見にも実行にも届かないこと")
  void rollbackRequiresOrderManage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    mockMvc
        .perform(
            storeGet("/orders/o1/point-rollback-preview")
                .with(jwtUser(USER_ID, "PERM_POINT_ADJUST")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            storePost(
                    "/orders/o1/point-rollback", "{\"reason\":\"返還\",\"expected_offset_amount\":0}")
                .with(jwtUser(USER_ID, "PERM_POINT_ADJUST")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(orderPointRollbackService);
  }

  @Test
  @DisplayName("理由の無い巻き戻しと列長を超える理由は 400 で撥ねられること")
  void pointRollbackWithoutAValidReasonIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            storePost(
                    "/orders/o1/point-rollback",
                    "{\"reason\": \"   \",\"expected_offset_amount\":0}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_POINT_ADJUST")))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(
            storePost(
                    "/orders/o1/point-rollback",
                    "{\"reason\": \"" + "あ".repeat(501) + "\",\"expected_offset_amount\":0}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_POINT_ADJUST")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(orderPointRollbackService);

    // 正向対照: 上限ちょうどは通る（400 が端点の不在でない証明）。新たな操作記録を生むので 201
    when(orderPointRollbackService.rollback(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(new PointRollbackHistory("1", "理由", 1L, null, 120, 300, 11700, 12000));
    mockMvc
        .perform(
            storePost(
                    "/orders/o1/point-rollback",
                    "{\"reason\": \""
                        + " ".repeat(2)
                        + "あ".repeat(500)
                        + " ".repeat(2)
                        + "\",\"expected_offset_amount\":300}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_POINT_ADJUST")))
        .andExpect(status().isCreated());
  }

  @Test
  @DisplayName("完了後訂正は ORDER_CORRECT を持てば到達でき、新たな痕を生むので 201 で返ること")
  void correctionIsReachableWithOrderCorrect() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderCorrectionService.correct(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(correctionOutcome(12000, 15000));

    mockMvc
        .perform(
            storePost("/orders/o1/corrections", CORRECTION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_ORDER_CORRECT")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.previous_total_fee").value(12000))
        .andExpect(jsonPath("$.total_fee").value(15000));
  }

  @Test
  @DisplayName("店舗集合を跨ぐ照会の権限では訂正履歴にも受注の詳細・訂正操作にも届かないこと")
  void crossStoreViewerDoesNotReachStoreOrders() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(storeGet("/orders/o1/corrections").with(jwtUser(USER_ID, "PERM_ORDER_SET_VIEW")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(correctionHistory);
    mockMvc
        .perform(storeGet("/orders/o1").with(jwtUser(USER_ID, "PERM_ORDER_SET_VIEW")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            storePost("/orders/o1/corrections", CORRECTION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_SET_VIEW")))
        .andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("受注管理だけの店員は完了後訂正に届かないこと")
  void correctionIsRejectedWithOrderManageAlone() throws Exception {
    // 日常権限で門を守ると「権限のある利用者のみが訂正できる」が空文になる
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            storePost("/orders/o1/corrections", CORRECTION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(orderCorrectionService);
  }

  @Test
  @DisplayName("凍結字段を載せた訂正は契約で撥ねられ、サービスへ届かないこと")
  void correctionCarryingAFrozenFieldIsRejected() throws Exception {
    // 凍結は要求の型に項目が無いことで成立する（未知の項目は撥ねられる設定）。指名は給与計算へ波及するため特に動かさない
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    for (String frozen : List.of("\"pax\":3", "\"cast_id\":\"c1\"", "\"remarks\":\"覚書\"")) {
      mockMvc
          .perform(
              storePost(
                      "/orders/o1/corrections",
                      "{\"reason\":\"金額の誤記\",\"fee_lines\":[]," + frozen + "}")
                  .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_ORDER_CORRECT")))
          .andExpect(status().isBadRequest());
    }
    verifyNoInteractions(orderCorrectionService);

    // 正向対照: 凍結字段を外した同じ本文は通る（400 が「内訳が空だから」でない証明）
    when(orderCorrectionService.correct(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(correctionOutcome(12000, 0));
    mockMvc
        .perform(
            storePost("/orders/o1/corrections", "{\"reason\":\"金額の誤記\",\"fee_lines\":[]}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_ORDER_CORRECT")))
        .andExpect(status().isCreated());
  }

  @Test
  @DisplayName("理由の無い訂正と内訳を伴わない訂正は 400 で撥ねられること")
  void correctionWithoutAReasonOrFeeLinesIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    // 理由は凍結済みの記録を動かす根拠そのもの。空白だけの理由も「書いていない」と同じに扱う
    mockMvc
        .perform(
            storePost("/orders/o1/corrections", "{\"reason\":\"  \",\"fee_lines\":[]}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_ORDER_CORRECT")))
        .andExpect(status().isBadRequest());
    // 内訳の省略を「内訳なし」として通すと、合計 0 の訂正が事故として成立する
    mockMvc
        .perform(
            storePost("/orders/o1/corrections", "{\"reason\":\"金額の誤記\"}")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_ORDER_CORRECT")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(orderCorrectionService);
  }

  /** 顧客を新規登録できるか・連絡先で検索できるかは顧客管理権限の有無で決まり、controller が判じて service へ渡す。 */
  private static final String CREATE_BODY =
      "{\"course_id\":\"c1\",\"business_date\":\"2026-10-28\",\"cast_id\":\"cast-1\","
          + "\"customer_selection\":{\"mode\":\"NONE\"}}";

  @Test
  @DisplayName("受注管理権限だけの実行者が作成・試算しても、顧客管理権限なしとして service へ渡ること")
  void createAndPreviewPassNoCustomerManagementWithoutThePermission() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.create(any(), any(), anyLong(), anyBoolean()))
        .thenReturn(
            new OrderDetail(
                view("o1", OrderStatus.CONFIRMED), null, List.of(), 0, 0, List.of(), List.of()));

    when(orderService.previewCreate(any(), any(), anyLong(), anyBoolean()))
        .thenReturn(emptyPreview());

    mockMvc
        .perform(storePost("/orders", CREATE_BODY).with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isCreated());
    mockMvc
        .perform(
            storePost("/orders/preview", CREATE_BODY).with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk());

    verify(orderService).create(any(), any(), eq(USER_ID), eq(false));
    verify(orderService).previewCreate(any(), any(), eq(USER_ID), eq(false));
  }

  @Test
  @DisplayName("顧客管理権限があれば作成・試算で顧客管理権限ありとして service へ渡ること")
  void createAndPreviewPassCustomerManagementWithThePermission() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.create(any(), any(), anyLong(), anyBoolean()))
        .thenReturn(
            new OrderDetail(
                view("o1", OrderStatus.CONFIRMED), null, List.of(), 0, 0, List.of(), List.of()));

    when(orderService.previewCreate(any(), any(), anyLong(), anyBoolean()))
        .thenReturn(emptyPreview());

    mockMvc
        .perform(
            storePost("/orders", CREATE_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isCreated());
    mockMvc
        .perform(
            storePost("/orders/preview", CREATE_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isOk());

    verify(orderService).create(any(), any(), eq(USER_ID), eq(true));
    verify(orderService).previewCreate(any(), any(), eq(USER_ID), eq(true));
  }

  @Test
  @DisplayName("顧客候補の連絡先検索は顧客管理権限が無ければ使えない形で service へ渡ること")
  void customerCandidatesDoNotSearchContactsWithoutCustomerManagement() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
    when(orderQueryService.customerCandidates(any(), any(), anyBoolean(), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            storeGet("/orders/customer-candidates?search=090")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    verify(orderQueryService).customerCandidates(any(), eq("090"), eq(false), any());
    assertThat(pageable.getValue().getSort()).isEqualTo(Sort.by(Customer::getId));
  }

  @Test
  @DisplayName("顧客候補の連絡先検索は顧客管理権限があれば使える形で service へ渡ること")
  void customerCandidatesSearchContactsWithCustomerManagement() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderQueryService.customerCandidates(any(), any(), anyBoolean(), any()))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            storeGet("/orders/customer-candidates?search=090")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isOk());

    verify(orderQueryService).customerCandidates(any(), eq("090"), eq(true), any());
  }

  @Test
  @DisplayName("業務連絡の許可履歴は新しい順の Page で返ること")
  void businessContactHistoryIsANewestFirstPage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
    when(businessContactPermissions.history(eq(1L), eq("o1"), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            storeGet("/orders/o1/business-contact-permission-history")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(pageable.getValue().getSort())
        .isEqualTo(Sort.by(Sort.Direction.DESC, BusinessContactHistory::getId));
  }

  /** 版を {@code If-Match} で照合する受注の書き込み。本文はどれも契約を満たし、版だけを持たない。 */
  private List<MockHttpServletRequestBuilder> versionedWrites() {
    String fee = "\"fee_lines\":[{\"kind\":\"CREDIT_SURCHARGE\",\"name\":\"会計\",\"amount\":12000}]";
    return List.of(
        bareStorePut("/orders/o1", "{\"pax\":3}"),
        bareStorePost("/orders/o1/preview", "{\"pax\":3}"),
        bareStorePost("/orders/o1/completion", "{" + fee + "}"),
        bareStorePost("/orders/o1/completion-preview", "{" + fee + "}"),
        bareStorePost("/orders/o1/corrections", "{\"reason\":\"金額の誤記\",\"fee_lines\":[]}"),
        bareStorePost("/orders/o1/correction-preview", "{\"reason\":\"金額の誤記\",\"fee_lines\":[]}"),
        bareStorePost("/orders/o1/completion-invalidation", "{\"reason\":\"誤完了\"}"),
        bareStorePost("/orders/o1/cancellation", "{\"reason\":\"客都合\"}"),
        bareStorePost(
            "/orders/o1/point-rollback", "{\"reason\":\"返還\",\"expected_offset_amount\":0}"),
        bareStorePost(
            "/orders/o1/attribution/invalidation", "{\"attribution_id\":1,\"reason\":\"取り違え\"}"));
  }

  private static final String[] EVERY_ORDER_WRITE_PERMISSION = {
    "PERM_ORDER_MANAGE", "PERM_ORDER_CORRECT", "PERM_POINT_ADJUST"
  };

  @Test
  @DisplayName("版を照合する受注の書き込みは If-Match が無ければ 428 で撥ね、サービスへ届かないこと")
  void everyVersionedWriteWithoutIfMatchIsPreconditionRequired() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    for (var request : versionedWrites()) {
      mockMvc
          .perform(request.with(jwtUser(USER_ID, EVERY_ORDER_WRITE_PERMISSION)))
          .andExpect(status().isPreconditionRequired());
    }
    verifyNoInteractions(
        orderService, orderCorrectionService, orderPointRollbackService, orderAttributionService);
  }

  @Test
  @DisplayName("本文に残した版と巻き戻しの請求額は未知の項目として 400 で撥ねること")
  void aVersionLeftInTheBodyIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    String fee = "\"fee_lines\":[{\"kind\":\"CREDIT_SURCHARGE\",\"name\":\"会計\",\"amount\":12000}]";
    var requests =
        List.of(
            bareStorePut("/orders/o1", "{\"expected_version\":3,\"pax\":3}"),
            bareStorePost("/orders/o1/preview", "{\"expected_version\":3,\"pax\":3}"),
            bareStorePost("/orders/o1/completion", "{\"expected_version\":3," + fee + "}"),
            bareStorePost("/orders/o1/completion-preview", "{\"expected_version\":3," + fee + "}"),
            bareStorePost(
                "/orders/o1/corrections",
                "{\"expected_version\":3,\"reason\":\"金額の誤記\",\"fee_lines\":[]}"),
            bareStorePost(
                "/orders/o1/correction-preview",
                "{\"expected_version\":3,\"reason\":\"金額の誤記\",\"fee_lines\":[]}"),
            bareStorePost(
                "/orders/o1/completion-invalidation",
                "{\"expected_version\":3,\"reason\":\"誤完了\"}"),
            bareStorePost(
                "/orders/o1/point-rollback",
                "{\"reason\":\"返還\",\"expected_total_fee\":0,\"expected_offset_amount\":0}"));
    for (var request : requests) {
      mockMvc
          .perform(
              request
                  .header("If-Match", "\"3\"")
                  .with(jwtUser(USER_ID, EVERY_ORDER_WRITE_PERMISSION)))
          .andExpect(status().isBadRequest());
    }
    verifyNoInteractions(
        orderService, orderCorrectionService, orderPointRollbackService, orderAttributionService);
  }

  @Test
  @DisplayName("If-Match の版がそのまま各サービスへ渡ること")
  void theIfMatchVersionReachesEveryService() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.update(any(), any(), anyLong(), any(), anyLong(), anyBoolean()))
        .thenReturn(
            new OrderDetail(
                view("o1", OrderStatus.CONFIRMED), null, List.of(), 0, 0, List.of(), List.of()));
    when(orderService.previewUpdate(any(), any(), anyLong(), any(), anyLong(), anyBoolean()))
        .thenReturn(emptyPreview());
    when(orderService.complete(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(new OrderCompletionResult(null));
    when(orderService.completionPreview(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(emptyPreview());
    when(orderCorrectionService.correct(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(correctionOutcome(0, 0));
    when(orderCorrectionService.preview(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(emptyPreview());
    when(orderPointRollbackService.rollback(any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(new PointRollbackHistory("1", "理由", 1L, null, 0, 0, 0, 0));
    when(orderAttributionService.invalidate(any(), any(), any(), anyLong(), any(), anyLong()))
        .thenReturn(OrderAttributionState.none());

    for (var request : versionedWrites()) {
      mockMvc
          .perform(
              request
                  .header("If-Match", "\"3\"")
                  .with(jwtUser(USER_ID, EVERY_ORDER_WRITE_PERMISSION)))
          .andExpect(status().is2xxSuccessful());
    }

    verify(orderService).update(eq(1L), eq("o1"), eq(3L), any(), eq(USER_ID), anyBoolean());
    verify(orderService).previewUpdate(eq(1L), eq("o1"), eq(3L), any(), eq(USER_ID), anyBoolean());
    verify(orderService).complete(eq(1L), eq("o1"), eq(3L), any(), eq(USER_ID));
    verify(orderService).completionPreview(eq(1L), eq("o1"), eq(3L), any(), eq(USER_ID));
    verify(orderService).cancel(1L, "o1", 3L, "客都合", USER_ID);
    verify(orderCorrectionService).correct(eq(1L), eq("o1"), eq(3L), any(), eq(USER_ID));
    verify(orderCorrectionService).preview(eq(1L), eq("o1"), eq(3L), any(), eq(USER_ID));
    verify(orderCorrectionService).invalidateCompletion(1L, "o1", 3L, "誤完了", USER_ID);
    verify(orderPointRollbackService).rollback(eq(1L), eq("o1"), eq(3L), any(), eq(USER_ID));
    verify(orderAttributionService).invalidate(1L, "o1", 1L, 3L, "取り違え", USER_ID);
  }

  @Test
  @DisplayName("版の不一致は 412、試算後の変化は details の無い 409、利用ポイントの不足は details.use_points 付きの 409 で返ること")
  void staleAndPreviewConflictsMapToTheirStatuses() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderService.complete(any(), any(), anyLong(), any(), anyLong()))
        .thenThrow(new PreconditionFailedException("この受注は別の操作者が更新しました。最新の内容を読み直してからやり直してください"))
        .thenThrow(new OrderConfirmationConflict())
        .thenThrow(OrderConfirmationConflict.usePoints("ポイントが足りません"));

    mockMvc
        .perform(
            storePost("/orders/o1/completion", COMPLETION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isPreconditionFailed())
        .andExpect(jsonPath("$.error").isNotEmpty())
        .andExpect(jsonPath("$.details").doesNotExist());
    mockMvc
        .perform(
            storePost("/orders/o1/completion", COMPLETION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.details").doesNotExist());
    mockMvc
        .perform(
            storePost("/orders/o1/completion", COMPLETION_BODY)
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error").value("ポイントが足りません"))
        .andExpect(jsonPath("$.details.use_points").value("ポイントが足りません"));
  }

  @Test
  @DisplayName("巻き戻しの下見と帰属の現況は、実行時に If-Match で送り返す版を返すこと")
  void rollbackPreviewAndAttributionCarryTheVersion() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(orderPointRollbackService.preview(1L, "o1"))
        .thenReturn(new OrderPointRollbackPreview(false, null, 0, 0, 0, 0, 0, null, 8L));
    when(orderAttributionService.currentAttribution(1L, "o1"))
        .thenReturn(new OrderAttributionState(5L, true, "M1", "COMPLETION", null, null, null, 2L));

    mockMvc
        .perform(
            storeGet("/orders/o1/point-rollback-preview")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_POINT_ADJUST")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(8));
    mockMvc
        .perform(storeGet("/orders/o1/attribution").with(jwtUser(USER_ID, "PERM_ORDER_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(5))
        .andExpect(jsonPath("$.version").value(2));
  }

  private static OrderPreview emptyPreview() {
    return new OrderPreview(
        "token",
        Order.calculateNewWith(OrderCourses.course("基本", 60, 0), List.of(), List.of()),
        null,
        List.of(),
        List.of());
  }

  private static OrderView view(String id, OrderStatus status) {
    // thenReturn の引数の中で作られるので、when を使わない答え方で組む（進行中の stubbing を壊さない）
    return mock(
        OrderView.class,
        invocation ->
            switch (invocation.getMethod().getName()) {
              case "getId" -> id;
              case "getStatus" -> status;
              case "getVersion" -> 6L;
              default -> RETURNS_DEFAULTS.answer(invocation);
            });
  }

  private static OrderCorrectionOutcome correctionOutcome(int previousTotalFee, int totalFee) {
    OrderCorrection correction =
        mock(
            OrderCorrection.class,
            invocation ->
                switch (invocation.getMethod().getName()) {
                  case "getId" -> "correction";
                  case "getOrderId" -> "o1";
                  case "getReason" -> "訂正";
                  default -> RETURNS_DEFAULTS.answer(invocation);
                });
    return new OrderCorrectionOutcome(
        correction,
        snapshotWithTotalFee(previousTotalFee),
        snapshotWithTotalFee(totalFee),
        List.of());
  }

  private static OrderCorrectionSnapshot snapshotWithTotalFee(int totalFee) {
    return new OrderCorrectionSnapshot(
        null, null, null, List.of(), List.of(), totalFee, 0, 0, 0, false);
  }

  private MockHttpServletRequestBuilder storePost(String path) {
    return post(path).header("X-Store-ID", "1");
  }

  /** 版を照合する書き込みには、画面と同じく読んだ版（3）を {@code If-Match} で添える。 */
  private MockHttpServletRequestBuilder storePost(String path, String body) {
    return withReadVersion(path, bareStorePost(path, body));
  }

  private MockHttpServletRequestBuilder bareStorePost(String path, String body) {
    return storePost(path).contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private static final Pattern VERSIONED_PATH =
      Pattern.compile(
          "/orders/o1(/(preview|completion|completion-preview|corrections|correction-preview"
              + "|completion-invalidation|cancellation|point-rollback|attribution/invalidation))?");

  private static MockHttpServletRequestBuilder withReadVersion(
      String path, MockHttpServletRequestBuilder request) {
    return VERSIONED_PATH.matcher(path).matches() ? request.header("If-Match", "\"3\"") : request;
  }

  private MockHttpServletRequestBuilder storeGet(String path) {
    return get(path).header("X-Store-ID", "1");
  }

  private MockHttpServletRequestBuilder storePut(String path, String body) {
    return withReadVersion(path, bareStorePut(path, body));
  }

  private MockHttpServletRequestBuilder bareStorePut(String path, String body) {
    return put(path)
        .header("X-Store-ID", "1")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }
}
