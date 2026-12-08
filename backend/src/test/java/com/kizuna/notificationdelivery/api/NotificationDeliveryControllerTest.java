package com.kizuna.notificationdelivery.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.notificationdelivery.application.ContactDecision;
import com.kizuna.notificationdelivery.application.DeliveryView;
import com.kizuna.notificationdelivery.application.NotificationService;
import com.kizuna.notificationdelivery.domain.DeliveryAttempt;
import com.kizuna.notificationdelivery.domain.DeliveryChannel;
import com.kizuna.notificationdelivery.domain.DeliveryContent;
import com.kizuna.notificationdelivery.domain.DeliveryPurpose;
import com.kizuna.notificationdelivery.domain.DeliveryResolution;
import com.kizuna.notificationdelivery.domain.DeliverySourceType;
import com.kizuna.notificationdelivery.domain.DeliveryStatus;
import com.kizuna.notificationdelivery.domain.NotificationDelivery;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** 店舗の通知は X-Store-ID の店舗を、会員宛の通知は店舗なし（null）を service へ渡すことの単体テスト。 */
@WebMvcTest({NotificationDeliveryController.class, MemberNotificationDeliveryController.class})
@Import({NotificationDeliveryControllerTest.MethodSecurityConfig.class, StoreScopeHolder.class})
class NotificationDeliveryControllerTest {

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  private static final Long STORE_ID = 7L;

  @Autowired private MockMvc mockMvc;

  @MockitoBean private NotificationService notifications;

  // CurrentStoreArgumentResolver（引数解決器）は @WebMvcTest に自動で取り込まれるため、
  // その依存もモックで満たす必要がある。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @BeforeEach
  void installStoreScope() {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE_ID)));
  }

  @Test
  @DisplayName("通知詳細は名乗られた店舗の id で service を呼ぶこと")
  void detailPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(notifications.get(STORE_ID, "101")).thenReturn(view());

    mockMvc
        .perform(
            get("/notification-deliveries/101")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_NOTIFICATION_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value("101"))
        .andExpect(jsonPath("$.contact_decision").value("ALLOWED"))
        .andExpect(jsonPath("$.transport_availability").value("AVAILABLE"));

    verify(notifications).get(STORE_ID, "101");
  }

  @Test
  @DisplayName("送信予約は名乗られた店舗の id で service を呼ぶこと")
  void queuePassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(notifications.queue(STORE_ID, 42L, "101", 0L, "確認済み", false)).thenReturn(view());

    mockMvc
        .perform(
            post("/notification-deliveries/101/queue")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"0\"")
                .contentType("application/json")
                .content("{\"reason\":\"確認済み\"}")
                .with(jwtUser(42L, "PERM_NOTIFICATION_VIEW", "PERM_NOTIFICATION_SEND")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value("101"))
        .andExpect(jsonPath("$.contact_decision").value("ALLOWED"))
        .andExpect(jsonPath("$.transport_availability").value("AVAILABLE"));

    verify(notifications).queue(STORE_ID, 42L, "101", 0L, "確認済み", false);
  }

  @Test
  @DisplayName("同じ重複排除キーの同時作成に敗れた要求は、既存の下書きの読み直しとして 200 を返すこと")
  void losingTheDedupeKeyRaceReplaysTheExistingDraft() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(notifications.create(eq(STORE_ID), eq(42L), any()))
        .thenThrow(
            new DataIntegrityViolationException(
                "duplicate",
                new ConstraintViolationException(
                    "could not execute statement",
                    new SQLException("duplicate key value", "23505"),
                    "uq_t_notification_deliveries_key")));
    when(notifications.replay(eq(STORE_ID), any()))
        .thenReturn(new NotificationService.Created(view(), false));

    mockMvc
        .perform(
            post("/notification-deliveries")
                .header("X-Store-ID", STORE_ID.toString())
                .contentType("application/json")
                .content(
                    """
                    {"source_type":"ORDER","source_id":"00000000-0000-7000-8000-000000000001","channel":"EMAIL","purpose":"BUSINESS",
                     "subject":"件名","body":"本文","scheduled_at":"2026-10-07T00:00:00Z",
                     "dedupe_key":"race"}
                    """)
                .with(jwtUser(42L, "PERM_NOTIFICATION_VIEW", "PERM_NOTIFICATION_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value("101"))
        .andExpect(jsonPath("$.contact_decision").value("ALLOWED"))
        .andExpect(jsonPath("$.transport_availability").value("AVAILABLE"));

    verify(notifications).replay(eq(STORE_ID), any());
  }

  @Test
  @DisplayName("作成口は販促の通知を 400 で拒み、service を呼ばないこと")
  void creationRejectsMarketing() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            post("/notification-deliveries")
                .header("X-Store-ID", STORE_ID.toString())
                .contentType("application/json")
                .content(
                    """
                    {"source_type":"ORDER","source_id":"00000000-0000-7000-8000-000000000001","channel":"EMAIL","purpose":"MARKETING",
                     "subject":"件名","body":"本文","scheduled_at":"2026-10-07T00:00:00Z",
                     "dedupe_key":"promo"}
                    """)
                .with(jwtUser(42L, "PERM_NOTIFICATION_VIEW", "PERM_NOTIFICATION_MANAGE")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("作成できる通知は業務連絡だけです"));

    verify(notifications, never()).create(any(), anyLong(), any());
  }

  @Test
  @DisplayName("作成口は未定義のチャネルを 400 で拒むこと")
  void creationRejectsUnknownChannel() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            post("/notification-deliveries")
                .header("X-Store-ID", STORE_ID.toString())
                .contentType("application/json")
                .content(
                    """
                    {"source_type":"ORDER","source_id":"00000000-0000-7000-8000-000000000001","channel":"SMS","purpose":"BUSINESS",
                     "subject":"件名","body":"本文","scheduled_at":"2026-10-07T00:00:00Z",
                     "dedupe_key":"sms"}
                    """)
                .with(jwtUser(42L, "PERM_NOTIFICATION_VIEW", "PERM_NOTIFICATION_MANAGE")))
        .andExpect(status().isBadRequest());

    verify(notifications, never()).create(any(), anyLong(), any());
  }

  @Test
  @DisplayName("通知一覧は新しい順を既定の並びとして名乗られた店舗で service を呼び、Page で返すこと")
  void listIsAPageNewestFirst() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    var pageable = ArgumentCaptor.forClass(Pageable.class);
    when(notifications.list(eq(STORE_ID), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 50), 0));

    mockMvc
        .perform(
            get("/notification-deliveries")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_NOTIFICATION_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(pageable.getValue().getPageSize()).isEqualTo(50);
    assertThat(pageable.getValue().getSort())
        .isEqualTo(Sort.by(Sort.Direction.DESC, NotificationDelivery::getId));
  }

  @Test
  @DisplayName("送信履歴は新しい順を既定の並びとして名乗られた店舗で service を呼び、Page で返すこと")
  void historyIsAPageNewestFirst() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    var pageable = ArgumentCaptor.forClass(Pageable.class);
    when(notifications.history(eq(STORE_ID), eq("101"), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 50), 0));

    mockMvc
        .perform(
            get("/notification-deliveries/101/attempts")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_NOTIFICATION_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(pageable.getValue().getSort())
        .isEqualTo(Sort.by(Sort.Direction.DESC, DeliveryAttempt::getId));
  }

  @Test
  @DisplayName("結果不明の判定は名乗られた店舗・版・判定・理由で service を呼び、201 で通知を返すこと")
  void resolutionPassesTheCurrentStoreAndOutcome() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(notifications.resolve(STORE_ID, 42L, "101", 3L, DeliveryResolution.FAILED, "未配信を確認"))
        .thenReturn(view());

    mockMvc
        .perform(
            post("/notification-deliveries/101/resolutions")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"3\"")
                .contentType("application/json")
                .content("{\"outcome\":\"FAILED\",\"reason\":\"未配信を確認\"}")
                .with(jwtUser(42L, "PERM_NOTIFICATION_VIEW", "PERM_NOTIFICATION_SEND")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").value("101"))
        .andExpect(jsonPath("$.attempt_count").value(0));

    verify(notifications).resolve(STORE_ID, 42L, "101", 3L, DeliveryResolution.FAILED, "未配信を確認");
  }

  @Test
  @DisplayName("送信権限の無い職員の判定は 403 で、service を呼ばないこと")
  void resolutionRequiresSendPermission() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            post("/notification-deliveries/101/resolutions")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"3\"")
                .contentType("application/json")
                .content("{\"outcome\":\"SENT\",\"reason\":\"確認\"}")
                .with(jwtUser(42L, "PERM_NOTIFICATION_VIEW", "PERM_NOTIFICATION_MANAGE")))
        .andExpect(status().isForbidden());

    verify(notifications, never()).resolve(any(), anyLong(), any(), anyLong(), any(), any());
  }

  @Test
  @DisplayName("判定は送達済み・未送達の二つだけで、結果不明や空の理由、本文に残った版は 400 で拒むこと")
  void resolutionRejectsOtherOutcomesAndBlankReason() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    for (var body :
        List.of(
            "{\"outcome\":\"UNKNOWN\",\"reason\":\"確認\"}",
            "{\"outcome\":\"BLOCKED\",\"reason\":\"確認\"}",
            "{\"reason\":\"確認\"}",
            "{\"outcome\":\"SENT\",\"reason\":\"  \"}",
            "{\"version\":3,\"outcome\":\"SENT\",\"reason\":\"確認\"}"))
      mockMvc
          .perform(
              post("/notification-deliveries/101/resolutions")
                  .header("X-Store-ID", STORE_ID.toString())
                  .header("If-Match", "\"3\"")
                  .contentType("application/json")
                  .content(body)
                  .with(jwtUser(42L, "PERM_NOTIFICATION_VIEW", "PERM_NOTIFICATION_SEND")))
          .andExpect(status().isBadRequest());

    verify(notifications, never()).resolve(any(), anyLong(), any(), anyLong(), any(), any());
  }

  @Test
  @DisplayName("職員の判定の試行は実行 ID を持たず、失敗コード MANUAL_RESOLUTION で返ること")
  void historyShowsManualResolutionWithoutExecution() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    var row = view().row();
    ReflectionTestUtils.setField(row, "status", DeliveryStatus.UNKNOWN);
    row.resolve(DeliveryResolution.FAILED, "未配信を確認");
    var attempt =
        DeliveryAttempt.resolution(
            row, 9L, "通知担当", OffsetDateTime.parse("2026-10-07T09:00:00+09:00"));
    when(notifications.history(eq(STORE_ID), eq("101"), any()))
        .thenReturn(new PageImpl<>(List.of(attempt), PageRequest.of(0, 50), 1));

    mockMvc
        .perform(
            get("/notification-deliveries/101/attempts")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_NOTIFICATION_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].status").value("FAILED"))
        .andExpect(jsonPath("$.content[0].failure_code").value("MANUAL_RESOLUTION"))
        .andExpect(jsonPath("$.content[0].task_execution_id").doesNotExist())
        .andExpect(jsonPath("$.content[0].reason").value("未配信を確認"))
        .andExpect(jsonPath("$.content[0].actor_name").doesNotExist());
  }

  @Test
  @DisplayName("店舗の通知は X-Store-ID を要し、名乗らなければどの端点も 400 で service に届かないこと")
  void storeRowsRequireTheStoreHeader() throws Exception {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(1L)));
    var all =
        jwtUser(
            42L, "PERM_NOTIFICATION_VIEW", "PERM_NOTIFICATION_MANAGE", "PERM_NOTIFICATION_SEND");
    for (var request : requests("/notification-deliveries", all))
      mockMvc.perform(request).andExpect(status().isBadRequest());

    verifyNoInteractions(notifications);
  }

  @Test
  @DisplayName("会員宛の通知は店舗集合に関わらず会員宛通知の権限で、店舗を持たない（null）として service を呼ぶこと")
  void memberRowsPassNoStoreForMemberNotificationHolders() throws Exception {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of()));
    when(notifications.list(isNull(), any()))
        .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 50), 0));
    when(notifications.queue(null, 42L, "101", 0L, "確認済み", false)).thenReturn(view());

    mockMvc
        .perform(
            get("/member-notification-deliveries")
                .with(jwtUser(42L, "PERM_MEMBER_NOTIFICATION_VIEW")))
        .andExpect(status().isOk());
    mockMvc
        .perform(
            post("/member-notification-deliveries/101/queue")
                .with(
                    jwtUser(42L, "PERM_MEMBER_NOTIFICATION_VIEW", "PERM_MEMBER_NOTIFICATION_SEND"))
                .header("If-Match", "\"0\"")
                .contentType("application/json")
                .content("{\"reason\":\"確認済み\"}"))
        .andExpect(status().isOk());

    verify(notifications).list(isNull(), any());
    verify(notifications).queue(null, 42L, "101", 0L, "確認済み", false);
  }

  @Test
  @DisplayName("店舗の通知の権限だけでは、どの端点でも会員宛の通知に到達できないこと")
  void storeNotificationPermissionsDoNotOpenMemberRows() throws Exception {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(1L)));
    var store =
        jwtUser(
            42L, "PERM_NOTIFICATION_VIEW", "PERM_NOTIFICATION_MANAGE", "PERM_NOTIFICATION_SEND");
    for (var request : requests("/member-notification-deliveries", store))
      mockMvc.perform(request).andExpect(status().isForbidden());

    verifyNoInteractions(notifications);
  }

  @Test
  @DisplayName("会員宛の通知の権限だけでは、どの端点でも店舗の通知に到達できないこと")
  void memberNotificationPermissionsDoNotOpenStoreRows() throws Exception {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE_ID)));
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    var member =
        jwtUser(
            42L,
            "PERM_MEMBER_NOTIFICATION_VIEW",
            "PERM_MEMBER_NOTIFICATION_MANAGE",
            "PERM_MEMBER_NOTIFICATION_SEND");
    for (var request : requests("/notification-deliveries", member))
      mockMvc
          .perform(request.header("X-Store-ID", STORE_ID.toString()))
          .andExpect(status().isForbidden());

    verifyNoInteractions(notifications);
  }

  @Test
  @DisplayName("店舗の行・会員宛の行のどの端点も、必要な権限を一つでも欠く要求を 403 で拒み service を呼ばないこと")
  void everyEndpointRejectsACallerMissingARequiredPermission() throws Exception {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE_ID)));
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    for (var prefix : List.of("PERM_NOTIFICATION_", "PERM_MEMBER_NOTIFICATION_")) {
      String base =
          prefix.contains("MEMBER")
              ? "/member-notification-deliveries"
              : "/notification-deliveries";
      for (var missing : List.of("VIEW", "MANAGE", "SEND")) {
        var held =
            jwtUser(
                42L,
                Stream.of("VIEW", "MANAGE", "SEND")
                    .filter(p -> !p.equals(missing))
                    .map(prefix::concat)
                    .toArray(String[]::new));
        var all = requests(base, held);
        var needing =
            switch (missing) {
              case "VIEW" -> all;
              case "SEND" -> all.subList(3, 6);
              default -> all.subList(6, 7);
            };
        for (var request : needing)
          mockMvc
              .perform(request.header("X-Store-ID", STORE_ID.toString()))
              .andExpect(status().isForbidden());
      }
    }

    verifyNoInteractions(notifications);
  }

  private static List<MockHttpServletRequestBuilder> requests(
      String base, RequestPostProcessor principal) {
    var actions = actions(base);
    return List.of(
        get(base).with(principal),
        get(base + "/101").with(principal),
        get(base + "/101/attempts").with(principal),
        actions.get(0).header("If-Match", "\"0\"").with(principal),
        actions.get(1).header("If-Match", "\"0\"").with(principal),
        actions.get(2).header("If-Match", "\"0\"").with(principal),
        post(base)
            .with(principal)
            .contentType("application/json")
            .content(
                "{\"source_type\":\"MEMBER\",\"source_id\":\"1\",\"channel\":\"EMAIL\","
                    + "\"purpose\":\"BUSINESS\",\"subject\":\"件名\",\"body\":\"本文\","
                    + "\"scheduled_at\":\"2026-10-07T09:00:00+09:00\",\"dedupe_key\":\"k\"}"));
  }

  /** 送信待ち・再試行・判定。版を If-Match で受ける端点の、If-Match を除いた要求。 */
  private static List<MockHttpServletRequestBuilder> actions(String base) {
    var action = "{\"reason\":\"確認済み\"}";
    return List.of(
        post(base + "/101/queue").contentType("application/json").content(action),
        post(base + "/101/retries").contentType("application/json").content(action),
        post(base + "/101/resolutions")
            .contentType("application/json")
            .content("{\"outcome\":\"SENT\",\"reason\":\"確認\"}"));
  }

  @Test
  @DisplayName("店舗の行・会員宛の行の送信待ち・再試行・判定は、If-Match が無ければ 428、形が誤っていれば 400 で、service を呼ばないこと")
  void everyActionRequiresAWellFormedIfMatch() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    var store = jwtUser(42L, "PERM_NOTIFICATION_VIEW", "PERM_NOTIFICATION_SEND");
    var member = jwtUser(42L, "PERM_MEMBER_NOTIFICATION_VIEW", "PERM_MEMBER_NOTIFICATION_SEND");
    for (var base : List.of("/notification-deliveries", "/member-notification-deliveries")) {
      var principal = base.startsWith("/member") ? member : store;
      for (var request : actions(base))
        mockMvc
            .perform(request.header("X-Store-ID", STORE_ID.toString()).with(principal))
            .andExpect(status().isPreconditionRequired())
            .andExpect(jsonPath("$.error").isNotEmpty());
      for (var malformed : List.of("0", "W/\"0\"", "\"-1\"", "*"))
        for (var request : actions(base))
          mockMvc
              .perform(
                  request
                      .header("X-Store-ID", STORE_ID.toString())
                      .header("If-Match", malformed)
                      .with(principal))
              .andExpect(status().isBadRequest());
    }

    verifyNoInteractions(notifications);
  }

  private static DeliveryView view() {
    var row =
        NotificationDelivery.draft(
            STORE_ID,
            new DeliveryContent(
                DeliverySourceType.ORDER,
                "00000000-0000-7000-8000-000000000001",
                DeliveryChannel.EMAIL,
                DeliveryPurpose.BUSINESS,
                "件名",
                "本文",
                OffsetDateTime.parse("2026-10-07T09:00:00+09:00"),
                "race"));
    ReflectionTestUtils.setField(row, "id", "101");
    return new DeliveryView(row, ContactDecision.ALLOWED, true);
  }
}
