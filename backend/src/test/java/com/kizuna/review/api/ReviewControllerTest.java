package com.kizuna.review.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.receipt.once.Receipt;
import com.kizuna.review.application.ReviewService;
import com.kizuna.review.application.ReviewViews;
import com.kizuna.review.domain.ReviewCommand;
import com.kizuna.review.domain.ReviewDetailsView;
import com.kizuna.review.domain.ReviewHistory;
import com.kizuna.review.domain.ReviewInput;
import com.kizuna.review.domain.ReviewRecord;
import com.kizuna.review.domain.ReviewSearch;
import com.kizuna.review.domain.ReviewValues.Operation;
import com.kizuna.review.domain.ReviewValues.ReceivedVia;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.projection.SpelAwareProxyProjectionFactory;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** handler が X-Store-ID で名乗られた店舗をそのまま service へ渡すことの単体テスト。 */
@WebMvcTest(ReviewController.class)
@Import({ReviewControllerTest.MethodSecurityConfig.class, StoreScopeHolder.class})
class ReviewControllerTest {

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  private static final Long STORE_ID = 7L;

  @Autowired private MockMvc mockMvc;

  @MockitoBean private ReviewService reviews;

  // CurrentStoreArgumentResolver（引数解決器）は @WebMvcTest に自動で取り込まれるため、
  // その依存もモックで満たす必要がある。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @BeforeEach
  void installStoreScope() {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE_ID)));
  }

  @Test
  @DisplayName("口コミ詳細は名乗られた店舗の id で service を呼ぶこと")
  void detailPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(reviews.detail(STORE_ID, "00000000-0000-7000-8000-000000000101")).thenReturn(detail());

    mockMvc
        .perform(
            get("/reviews/00000000-0000-7000-8000-000000000101")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_REVIEW_VIEW")))
        .andExpect(status().isOk());

    verify(reviews).detail(STORE_ID, "00000000-0000-7000-8000-000000000101");
  }

  @Test
  @DisplayName("口コミの審査は名乗られた店舗の id で service を呼ぶこと")
  void decisionPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(reviews.write(eq(STORE_ID), eq(42L), any(ReviewCommand.Decide.class)))
        .thenReturn(
            new ReviewViews.Written(
                detail(),
                new Receipt(
                    "50",
                    Operation.APPROVED.receiptName(),
                    "00000000-0000-7000-8000-000000000101",
                    Map.of("committed_version", 1L),
                    false)));

    mockMvc
        .perform(
            post("/reviews/00000000-0000-7000-8000-000000000101/decisions")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"0\"")
                .contentType("application/json")
                .content("{\"decision\":\"APPROVE\",\"reason\":\"確認\",\"dedupe_key\":\"k\"}")
                .with(jwtUser(42L, "PERM_REVIEW_VIEW", "PERM_REVIEW_MODERATE")))
        .andExpect(status().isOk());

    verify(reviews).write(eq(STORE_ID), eq(42L), any(ReviewCommand.Decide.class));
  }

  @Test
  @DisplayName("口コミの履歴は新しい順の Page で返すこと")
  void historyIsAPageNewestFirst() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
    when(reviews.history(
            eq(STORE_ID), eq("00000000-0000-7000-8000-000000000101"), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/reviews/00000000-0000-7000-8000-000000000101/history")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_REVIEW_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(pageable.getValue().getSort())
        .isEqualTo(Sort.by(Sort.Direction.DESC, ReviewHistory::getId));
  }

  @Test
  @DisplayName("口コミ一覧は order の並びで Page を返し、sort 引数を問い合わせに渡さないこと")
  void listOrdersByTheOrderParameterNotTheRequestSort() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<ReviewSearch> search = ArgumentCaptor.forClass(ReviewSearch.class);
    when(reviews.list(eq(STORE_ID), search.capture())).thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/reviews")
                .param("sort", "CREATED_ASC")
                .param("page", "1")
                .param("size", "0")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_REVIEW_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(search.getValue().pageable())
        .isEqualTo(
            PageRequest.of(
                1,
                20,
                Sort.by(Sort.Direction.ASC, ReviewRecord::getCreatedAt, ReviewRecord::getId)));

    mockMvc
        .perform(
            get("/reviews")
                .param("page", "99999999")
                .param("size", "100")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_REVIEW_VIEW")))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("公開口コミ一覧はページ番号と取得件数を Pageable として service へ渡すこと")
  @WithAnonymousUser
  void publicListBindsThePageRequest() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
    when(reviews.listPublic(eq(STORE_ID), pageable.capture())).thenReturn(Page.empty());

    mockMvc
        .perform(get("/reviews/public?page=2&size=10").header("X-Store-ID", STORE_ID.toString()))
        .andExpect(status().isOk());

    assertThat(pageable.getValue().getPageNumber()).isEqualTo(2);
    assertThat(pageable.getValue().getPageSize()).isEqualTo(10);
  }

  private static final String ID = "00000000-0000-7000-8000-000000000101";
  private static final List<String> ALL =
      List.of(
          "PERM_REVIEW_VIEW", "PERM_REVIEW_MANAGE", "PERM_REVIEW_MODERATE", "PERM_ORDER_MANAGE");

  private record Guarded(MockHttpServletRequestBuilder request, List<String> required) {}

  private static List<Guarded> guarded() {
    var view = List.of("PERM_REVIEW_VIEW");
    var manage = List.of("PERM_REVIEW_VIEW", "PERM_REVIEW_MANAGE");
    var moderate = List.of("PERM_REVIEW_VIEW", "PERM_REVIEW_MODERATE");
    // 引数の解決は権限の判定より先なので、版を求める端点には If-Match を付けて権限の拒否まで届かせる
    String version = "\"0\"";
    return List.of(
        new Guarded(get("/reviews"), view),
        new Guarded(get("/reviews/" + ID), view),
        new Guarded(get("/reviews/" + ID + "/history"), view),
        new Guarded(post("/reviews"), manage),
        new Guarded(post("/reviews/" + ID + "/withdrawals").header("If-Match", version), manage),
        new Guarded(post("/reviews/" + ID + "/permissions").header("If-Match", version), manage),
        new Guarded(
            post("/reviews/" + ID + "/permission-revocations").header("If-Match", version), manage),
        new Guarded(post("/reviews/" + ID + "/corrections").header("If-Match", version), manage),
        new Guarded(post("/reviews/" + ID + "/decisions").header("If-Match", version), moderate),
        new Guarded(put("/reviews/" + ID + "/publication").header("If-Match", version), moderate));
  }

  @Test
  @DisplayName("どの端点も、必要な権限を一つでも欠く要求を 403 で拒み service を呼ばないこと")
  void everyEndpointRejectsACallerMissingARequiredPermission() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    for (var endpoint : guarded())
      for (var missing : endpoint.required())
        mockMvc
            .perform(
                endpoint
                    .request()
                    .with(holding(ALL.stream().filter(p -> !p.equals(missing)).toList()))
                    .header("X-Store-ID", STORE_ID.toString())
                    .contentType("application/json")
                    .content("{}"))
            .andExpect(status().isForbidden());

    verifyNoInteractions(reviews);
  }

  private static final String ORIGIN = "00000000-0000-7000-8000-000000000201";

  private static String intake(String originOrderId, String extra) {
    return "{\"body\":\"本文\",\"received_via\":\"PAPER\",\"received_at\":\"2026-01-01T00:00:00Z\","
        + (originOrderId == null ? "" : "\"origin_order_id\":\"" + originOrderId + "\",")
        + extra
        + "\"dedupe_key\":\"k\"}";
  }

  private static List<MockHttpServletRequestBuilder> intakes(String originOrderId) {
    return List.of(
        post("/reviews").contentType("application/json").content(intake(originOrderId, "")),
        post("/reviews/" + ID + "/corrections")
            .header("If-Match", "\"0\"")
            .contentType("application/json")
            .content(intake(originOrderId, "\"reason\":\"訂正\",")));
  }

  private static ReviewViews.Written written(boolean replayed) {
    return new ReviewViews.Written(
        detail(),
        new Receipt(
            "50", Operation.RECEIVED.receiptName(), ID, Map.of("committed_version", 0L), replayed));
  }

  @Test
  @DisplayName("関連受注を持つ受付・訂正は、受注の管理権限を欠くと 403 で service を呼ばないこと")
  void intakeWithAnOriginOrderRequiresOrderManage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    for (var request : intakes(ORIGIN))
      mockMvc
          .perform(
              request
                  .with(holding(List.of("PERM_REVIEW_VIEW", "PERM_REVIEW_MANAGE")))
                  .header("X-Store-ID", STORE_ID.toString()))
          .andExpect(status().isForbidden());

    verifyNoInteractions(reviews);
  }

  @Test
  @DisplayName("関連受注を持つ受付・訂正は、受注の管理権限があれば service に届くこと")
  void intakeWithAnOriginOrderPassesWithOrderManage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(reviews.write(eq(STORE_ID), eq(42L), any())).thenReturn(written(false));

    for (var request : intakes(ORIGIN))
      mockMvc
          .perform(
              request
                  .with(
                      holding(
                          List.of("PERM_REVIEW_VIEW", "PERM_REVIEW_MANAGE", "PERM_ORDER_MANAGE")))
                  .header("X-Store-ID", STORE_ID.toString()))
          .andExpect(status().isCreated());

    verify(reviews).write(eq(STORE_ID), eq(42L), any(ReviewCommand.Receive.class));
    verify(reviews).write(eq(STORE_ID), eq(42L), any(ReviewCommand.Correct.class));
  }

  @Test
  @DisplayName("関連受注を持たない受付・訂正は、受注の管理権限が無くても初回・再送とも通ること")
  void intakeWithoutAnOriginOrderNeedsNoOrderManage() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(reviews.write(eq(STORE_ID), eq(42L), any()))
        .thenReturn(written(false))
        .thenReturn(written(false))
        .thenThrow(duplicateReceipt());
    when(reviews.replayOnly(eq(STORE_ID), eq(42L), any())).thenReturn(written(true));

    for (var expected : List.of(201, 200))
      for (var request : intakes(null))
        mockMvc
            .perform(
                request
                    .with(holding(List.of("PERM_REVIEW_VIEW", "PERM_REVIEW_MANAGE")))
                    .header("X-Store-ID", STORE_ID.toString()))
            .andExpect(status().is(expected));

    verify(reviews).replayOnly(eq(STORE_ID), eq(42L), any(ReviewCommand.Receive.class));
    verify(reviews).replayOnly(eq(STORE_ID), eq(42L), any(ReviewCommand.Correct.class));
  }

  private static DataIntegrityViolationException duplicateReceipt() {
    return new DataIntegrityViolationException(
        "duplicate",
        new ConstraintViolationException(
            "could not execute statement",
            new SQLException("duplicate key value", "23505"),
            "uq_t_operation_receipts_key"));
  }

  private static RequestPostProcessor holding(List<String> permissions) {
    return jwtUser(42L, permissions.toArray(String[]::new));
  }

  private static ReviewViews.Detail detail() {
    var row =
        ReviewRecord.receive(
            STORE_ID,
            new ReviewInput(
                "本文", null, ReceivedVia.PAPER, OffsetDateTime.parse("2026-01-01T00:00:00Z"), null),
            1L,
            "担当者",
            null,
            null);
    row.setId("00000000-0000-7000-8000-000000000101");
    row.setCreatedAt(OffsetDateTime.parse("2026-01-01T00:00:00Z"));
    ReflectionTestUtils.setField(row, "version", 0L);
    return new ReviewViews.Detail(
        new SpelAwareProxyProjectionFactory().createProjection(ReviewDetailsView.class, row),
        null,
        false);
  }

  private static final String REVIEW = "/reviews/" + ID;
  private static final String DECISION =
      "{\"decision\":\"APPROVE\",\"reason\":\"確認\",\"dedupe_key\":\"k\"}";
  private static final String WITHDRAWAL = "{\"reason\":\"取下げ\",\"dedupe_key\":\"k\"}";
  private static final String GRANT =
      "{\"basis_type\":\"WRITTEN\",\"granted_at\":\"2026-01-01T00:00:00Z\",\"evidence_note\":\"書面\",\"dedupe_key\":\"k\"}";
  private static final String REVOCATION =
      "{\"withdrawal_received_at\":\"2026-01-01T00:00:00Z\",\"reason\":\"撤回\",\"dedupe_key\":\"k\"}";
  private static final String PUBLICATION = "{\"published\":true,\"dedupe_key\":\"k\"}";
  private static final String CORRECTION = intake(null, "\"reason\":\"訂正\",");

  /** 既存の口コミを URL で指す書き込み。If-Match の版が命令の版になる。 */
  private static List<MockHttpServletRequestBuilder> addressed(String field) {
    String version = field == null ? "" : field;
    return List.of(
        post(REVIEW + "/decisions").content(DECISION.replace("{", "{" + version)),
        post(REVIEW + "/withdrawals").content(WITHDRAWAL.replace("{", "{" + version)),
        post(REVIEW + "/permissions").content(GRANT.replace("{", "{" + version)),
        post(REVIEW + "/permission-revocations").content(REVOCATION.replace("{", "{" + version)),
        put(REVIEW + "/publication").content(PUBLICATION.replace("{", "{" + version)),
        post(REVIEW + "/corrections").content(CORRECTION.replace("{", "{" + version)));
  }

  private ResultActions write(MockHttpServletRequestBuilder request, String ifMatch)
      throws Exception {
    request
        .header("X-Store-ID", STORE_ID.toString())
        .contentType("application/json")
        .with(holding(ALL));
    if (ifMatch != null) request.header("If-Match", ifMatch);
    return mockMvc.perform(request);
  }

  @Test
  @DisplayName("審査・取り下げ・公開許可・撤回・公開設定・訂正は、対象の版を If-Match で受け取り命令へ渡すこと")
  void addressedWritesTakeTheVersionFromIfMatch() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(reviews.write(eq(STORE_ID), eq(42L), any())).thenReturn(written(false));
    for (var request : addressed(null))
      write(request, "\"5\"").andExpect(status().is2xxSuccessful());
    var commands = ArgumentCaptor.forClass(ReviewCommand.class);
    verify(reviews, times(6)).write(eq(STORE_ID), eq(42L), commands.capture());
    assertThat(commands.getAllValues())
        .extracting(
            command ->
                switch (command) {
                  case ReviewCommand.Decide c -> c.version();
                  case ReviewCommand.Withdraw c -> c.version();
                  case ReviewCommand.Grant c -> c.version();
                  case ReviewCommand.Revoke c -> c.version();
                  case ReviewCommand.Publish c -> c.version();
                  case ReviewCommand.Correct c -> c.version();
                  case ReviewCommand.Receive c -> -1L;
                })
        .containsOnly(5L);
  }

  @Test
  @DisplayName("If-Match の欠落は 428、形式違いは 400 で、service に届かないこと")
  void missingIfMatchIs428AndMalformedIs400() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    for (var request : addressed(null)) write(request, null).andExpect(status().is(428));
    for (var malformed : List.of("0", "\"0.5\"", "W/\"0\"", "\"-1\"", "\"0\", \"1\""))
      for (var request : addressed(null))
        write(request, malformed).andExpect(status().isBadRequest());
    verifyNoInteractions(reviews);
  }

  @Test
  @DisplayName("本文に残した対象の版は未知の項目として 400 になること")
  void addressedVersionLeftInTheBodyIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    for (var request : addressed("\"version\":5,"))
      write(request, "\"5\"").andExpect(status().isBadRequest());
    verifyNoInteractions(reviews);
  }

  @Test
  @DisplayName("受付は If-Match を求めないこと")
  void receiptTakesNoIfMatch() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(reviews.write(eq(STORE_ID), eq(42L), any())).thenReturn(written(false));
    write(post("/reviews").content(intake(null, "")), null).andExpect(status().isCreated());
  }
}
