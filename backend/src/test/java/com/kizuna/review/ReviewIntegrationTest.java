package com.kizuna.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.audit.recording.AuditWriter;
import com.kizuna.order.domain.Order;
import com.kizuna.order.domain.OrderCourse;
import com.kizuna.order.domain.OrderRepository;
import com.kizuna.order.domain.OrderStatus;
import com.kizuna.order.revieworigin.ReviewOriginLookup;
import com.kizuna.receipt.once.OperationReceipts;
import com.kizuna.review.api.ReviewController;
import com.kizuna.review.application.ReviewService;
import com.kizuna.service.domain.ServiceItem;
import com.kizuna.service.domain.ServiceItemRepository;
import com.kizuna.service.domain.ServiceKind;
import com.kizuna.service.domain.ServiceRevision;
import com.kizuna.service.domain.ServiceRevisionRepository;
import com.kizuna.service.domain.ServiceTerms;
import com.kizuna.shared.config.AppProperties;
import com.kizuna.shared.exception.CommonExceptionHandler;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.IntegrationTestDatabase;
import com.kizuna.shared.publication.Publication;
import com.kizuna.shared.storescope.CurrentStoreArgumentResolver;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.shared.web.JwtClaims;
import com.kizuna.shared.web.StrictScalarJsonModule;
import com.kizuna.shared.web.WebBindingConfig;
import com.kizuna.store.StoreShortNames;
import com.kizuna.user.application.ActorIdentityService;
import com.kizuna.user.application.BusinessAudit;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.data.web.config.EnableSpringDataWebSupport.PageSerializationMode;
import org.springframework.data.web.config.SpringDataJackson3Configuration.PageModule;
import org.springframework.data.web.config.SpringDataWebSettings;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ReviewIntegrationTest {
  private ConfigurableApplicationContext context;
  private JdbcTemplate jdbc;
  private Long currentStore;
  private MockMvc mvc;
  private final JsonMapper json =
      JsonMapper.builder()
          .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
          .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
          // 本番（application.yml）と同じく未知の項目を拒み、本文に残した版を 400 にする
          .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          .addModule(new StrictScalarJsonModule())
          .addModule(new PageModule(new SpringDataWebSettings(PageSerializationMode.VIA_DTO)))
          .build();
  private Long storeId, otherStore, actorId, roleId;
  private String email;
  private Authentication auth;
  private SettableClock clock;

  @BeforeAll
  void connect() {
    context =
        new SpringApplicationBuilder(Config.class)
            .web(WebApplicationType.NONE)
            .properties(
                IntegrationTestDatabase.springDataSourceProperties(ReviewIntegrationTest.class))
            .properties(
                Map.ofEntries(
                    Map.entry("spring.config.name", "review-test"),
                    Map.entry(
                        "spring.liquibase.change-log",
                        "classpath:db/changelog/db.changelog-master.yaml"),
                    Map.entry("spring.jpa.hibernate.ddl-auto", "validate"),
                    Map.entry("spring.jpa.open-in-view", "false"),
                    Map.entry("logging.level.root", "WARN")))
            .run();
    jdbc = context.getBean(JdbcTemplate.class);
    clock = context.getBean(SettableClock.class);
    mvc =
        MockMvcBuilders.standaloneSetup(context.getBean(ReviewController.class))
            .setCustomArgumentResolvers(argumentResolvers())
            .defaultRequest(
                get("/")
                    .with(
                        request -> {
                          if (currentStore != null)
                            request.addHeader("X-Store-ID", currentStore.toString());
                          return request;
                        }))
            .setControllerAdvice(new CommonExceptionHandler())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(json))
            .build();
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
    currentStore = null;
    clock.set(null);
  }

  @BeforeEach
  void fixtures() {
    String suffix = UUID.randomUUID().toString();
    email = suffix + "@example.invalid";
    storeId =
        jdbc.queryForObject(
            "insert into t_stores(name,short_name,domain) values ('受付検証',?,?) returning id",
            Long.class,
            StoreShortNames.next(),
            suffix + ".invalid");
    otherStore =
        jdbc.queryForObject(
            "insert into t_stores(name,short_name,domain) values ('別店舗',?,?) returning id",
            Long.class,
            StoreShortNames.next(),
            suffix + "-other.invalid");
    actorId =
        jdbc.queryForObject(
            "insert into t_users(email,display_name,user_type) values (?,'受付担当','STAFF') returning id",
            Long.class,
            email);
    jdbc.update(
        "insert into t_user_stores(user_id,store_id) values (?,?),(?,?)",
        actorId,
        storeId,
        actorId,
        otherStore);
    roleId =
        jdbc.queryForObject(
            "insert into t_roles(name,is_system) values (?,false) returning id",
            Long.class,
            "受付" + suffix);
    jdbc.update(
        "insert into t_role_permissions(role_id,permission_id) select ?,id from t_permissions where code in ('REVIEW_VIEW','REVIEW_MANAGE','REVIEW_MODERATE','ORDER_MANAGE')",
        roleId);
    jdbc.update("insert into t_user_roles(user_id,role_id) values (?,?)", actorId, roleId);
    auth =
        bearer(
            List.of(
                new SimpleGrantedAuthority("PERM_REVIEW_VIEW"),
                    new SimpleGrantedAuthority("PERM_REVIEW_MANAGE"),
                new SimpleGrantedAuthority("PERM_REVIEW_MODERATE"),
                    new SimpleGrantedAuthority("PERM_ORDER_MANAGE")));
    SecurityContextHolder.getContext().setAuthentication(auth);
    currentStore = storeId;
  }

  @Test
  void staffRecordsImmutableIntakeWithoutClaimingCustomerVerification() throws Exception {
    var result =
        mvc.perform(
                post("/reviews")
                    .principal(auth)
                    .contentType("application/json")
                    .content(
                        """
        {"body":"  原文\\r\\n次の行  ","display_name":"  匿名希望  ","received_via":"PAPER",
        "received_at":"2026-01-01T09:00:00+09:00","dedupe_key":"first-receipt"}
        """))
            .andExpect(status().isCreated())
            .andReturn();
    var row = json.readTree(result.getResponse().getContentAsString()).get("review");
    assertThat(row.get("intake_source").asString()).isEqualTo("STAFF_RECORDED");
    assertThat(row.get("body").asString()).isEqualTo("  原文\n次の行  ");
    assertThat(row.get("display_name").asString()).isEqualTo("匿名希望");
    assertThat(row.get("status").asString()).isEqualTo("PENDING");
    assertThat(row.get("permission_status").asString()).isEqualTo("NOT_GRANTED");
    assertThat(row.get("publication_eligible").asBoolean()).isFalse();
    assertThat(row.has("verified_customer")).isFalse();
    assertThat(row.get("publication_connection").asString()).isEqualTo("NOT_CONFIGURED");
  }

  @Test
  void sameReceiptRequestReplaysOneRecordAndRejectsDifferentStoredContent() throws Exception {
    String input =
        """
        {"body":"原文","display_name":"表示名","received_via":"VERBAL",
        "received_at":"2026-01-01T00:00:00Z","dedupe_key":"replayed-receipt"}
        """;
    var first =
        json.readTree(
            mvc.perform(
                    post("/reviews").principal(auth).contentType("application/json").content(input))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
    var replay =
        json.readTree(
            mvc.perform(
                    post("/reviews")
                        .principal(auth)
                        .contentType("application/json")
                        .content(input.replace("表示名", "  表示名  ")))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    assertThat(replay.get("review").get("id")).isEqualTo(first.get("review").get("id"));
    assertThat(replay.get("operation").get("id")).isEqualTo(first.get("operation").get("id"));
    assertThat(replay.get("operation").get("replayed").asBoolean()).isTrue();
    mvc.perform(
            post("/reviews")
                .principal(auth)
                .contentType("application/json")
                .content(input.replace("原文", "異なる原文")))
        .andExpect(status().isConflict());
  }

  @Test
  void approvalIsIndependentOfPublicationPermissionAndReplayReflectsWithdrawal() throws Exception {
    var receipt =
        send(
            "",
            """
        {"body":"承認対象","received_via":"PAPER","received_at":"2026-01-01T00:00:00Z","dedupe_key":"approval-intake"}
        """,
            201);
    String id = receipt.get("review").get("id").asString();
    String decision =
        """
        {"decision":"APPROVE","reason":"  内容確認  ","dedupe_key":"approval"}
        """;
    var approved = send("/" + id + "/decisions", 0, decision, 200);
    assertThat(approved.get("review").get("status").asString()).isEqualTo("APPROVED");
    assertThat(approved.get("review").get("publication_eligible").asBoolean()).isFalse();
    assertThat(approved.get("review").get("publication_blockers").toString())
        .isEqualTo("[\"NO_PERMISSION\"]");
    send(
        "/" + id + "/withdrawals",
        1,
        """
        {"reason":"受付取消","dedupe_key":"withdrawal"}
        """,
        200);
    var replay = send("/" + id + "/decisions", 0, decision, 200);
    assertThat(replay.get("operation").get("id")).isEqualTo(approved.get("operation").get("id"));
    assertThat(replay.get("operation").get("committed_version").asLong()).isEqualTo(1);
    assertThat(replay.get("review").get("version").asLong()).isEqualTo(2);
    assertThat(replay.get("review").get("status").asString()).isEqualTo("WITHDRAWN");
    send("/" + id + "/decisions", 0, decision.replace("approval\"", "another\""), 412);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from t_review_history where review_id=?", Integer.class, id))
        .isEqualTo(3);
    without("PERM_REVIEW_MODERATE");
    send("/" + id + "/decisions", 0, decision, 403);
  }

  @Test
  @DisplayName("既存の口コミへの書き込みは古い If-Match で 412、欠落で 428。同じ操作キーの再送は古い If-Match でも記録した結果を返すこと")
  void staleIfMatchIsPreconditionFailedButAReplayOfTheSameKeyAnswersFromItsReceipt()
      throws Exception {
    String id = intake("stale-intake");
    var writes =
        Map.of(
            "/decisions",
            "{\"decision\":\"APPROVE\",\"reason\":\"確認\",\"dedupe_key\":\"stale-decide\"}",
            "/withdrawals",
            "{\"reason\":\"取下げ\",\"dedupe_key\":\"stale-withdraw\"}",
            "/permissions",
            "{\"basis_type\":\"WRITTEN\",\"granted_at\":\"2026-01-02T00:00:00Z\",\"evidence_note\":\"書面\",\"dedupe_key\":\"stale-grant\"}",
            "/permission-revocations",
            "{\"withdrawal_received_at\":\"2026-01-03T00:00:00Z\",\"reason\":\"撤回\",\"dedupe_key\":\"stale-revoke\"}",
            "/corrections",
            "{\"reason\":\"訂正\",\"body\":\"訂正本文\",\"received_via\":\"PAPER\",\"received_at\":\"2026-01-02T00:00:00Z\",\"dedupe_key\":\"stale-correct\"}");
    String publication = "{\"published\":true,\"dedupe_key\":\"stale-publish\"}";
    for (var write : writes.entrySet()) {
      send("/" + id + write.getKey(), write.getValue(), 428);
      send("/" + id + write.getKey(), 1, write.getValue(), 412);
    }
    mvc.perform(
            put("/reviews/" + id + "/publication")
                .principal(auth)
                .contentType("application/json")
                .content(publication))
        .andExpect(status().is(428));
    publish(id, 1, publication, 412);
    var approved =
        send(
            "/" + id + "/decisions",
            0,
            "{\"decision\":\"APPROVE\",\"reason\":\"確認\",\"dedupe_key\":\"approve\"}",
            200);
    publish(id, 1, "{\"published\":true,\"dedupe_key\":\"publish\"}", 200);
    var replay =
        send(
            "/" + id + "/decisions",
            0,
            "{\"decision\":\"APPROVE\",\"reason\":\"確認\",\"dedupe_key\":\"approve\"}",
            200);
    assertThat(replay.get("operation").get("id")).isEqualTo(approved.get("operation").get("id"));
    assertThat(replay.get("operation").get("replayed").asBoolean()).isTrue();
    assertThat(replay.get("review").get("version").asLong()).isEqualTo(2);
    send(
        "/" + id + "/decisions",
        "{\"decision\":\"APPROVE\",\"reason\":\"確認\",\"dedupe_key\":\"approve\"}",
        428);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from t_operation_receipts where store_id=? and operation_key like 'stale-%' and operation_key <> 'stale-intake'",
                Integer.class, storeId))
        .isZero();
  }

  @Test
  void permissionAndApprovalGateNarrowStoreBoundPublicationAndRevocationIsImmediate()
      throws Exception {
    var intake =
        send(
            "",
            """
        {"body":"  公開を許可した原文  ","display_name":"名前","received_via":"ELECTRONIC","received_at":"2026-01-01T00:00:00Z","dedupe_key":"permission-intake"}
        """,
            201);
    String id = intake.get("review").get("id").asString();
    send(
        "/" + id + "/decisions",
        0,
        """
        {"decision":"APPROVE","reason":"確認","dedupe_key":"permission-approve"}
        """,
        200);
    String grant =
        """
        {"basis_type":"WRITTEN","granted_at":"2026-01-02T09:00:00+09:00","evidence_note":"  書面の記録  ","dedupe_key":"permission-grant"}
        """;
    var granted = send("/" + id + "/permissions", 1, grant, 201);
    assertThat(granted.get("review").get("publication_eligible").asBoolean()).isTrue();
    assertThat(granted.get("review").get("permission").get("scope").asString())
        .isEqualTo("OWN_STORE_WEBSITE");
    assertThat(granted.get("review").get("permission").get("evidence_note").asString())
        .isEqualTo("書面の記録");
    var statistics =
        context.getBean(EntityManagerFactory.class).unwrap(SessionFactory.class).getStatistics();
    statistics.setStatisticsEnabled(true);
    statistics.clear();
    read("", 200);
    read("/" + id, 200);
    read("/" + id + "/history", 200);
    for (String entity : List.of("ReviewRecord", "ReviewPermission", "ReviewHistory"))
      assertThat(
              statistics.getEntityStatistics("com.kizuna.review.domain." + entity).getLoadCount())
          .as("読取APIは%s全体をロードしない", entity)
          .isZero();
    publish(
        id,
        2,
        """
        {"published":true,"dedupe_key":"permission-publish"}
        """,
        200);
    var shown = publicReviews(storeId, "").get("content");
    assertThat(shown).hasSize(1);
    assertThat(shown.get(0).get("body").asString()).isEqualTo("  公開を許可した原文  ");
    assertThat(shown.get(0).get("display_name").asString()).isEqualTo("名前");
    assertThat(shown.get(0).get("received_on").asString()).isEqualTo("2026-01-01");
    assertThat(shown.get(0).properties())
        .extracting(Map.Entry::getKey)
        .containsExactlyInAnyOrder("display_name", "body", "received_on");
    assertThat(publicReviews(otherStore, "").get("content")).isEmpty();
    var revoked =
        send(
            "/" + id + "/permission-revocations",
            3,
            """
        {"withdrawal_received_at":"2026-01-03T00:00:00Z","reason":"本人から撤回","dedupe_key":"permission-revoke"}
        """,
            200);
    assertThat(revoked.get("review").get("status").asString()).isEqualTo("APPROVED");
    assertThat(revoked.get("review").get("permission_status").asString()).isEqualTo("REVOKED");
    assertThat(publicReviews(storeId, "").get("content")).isEmpty();
    var replay = send("/" + id + "/permissions", 1, grant, 200);
    assertThat(replay.get("review").get("permission_status").asString()).isEqualTo("REVOKED");
    assertThat(replay.get("review").get("permission").get("revocation").get("reason").asString())
        .isEqualTo("本人から撤回");
    send("/" + id + "/permissions", 4, grant.replace("permission-grant", "regrant"), 409);
  }

  @Test
  void correctionWithdrawsOldTextAndStartsFreshWithStableReceiptAndPrivateHistory()
      throws Exception {
    var intake =
        send(
            "",
            """
        {"body":"元の本文","received_via":"PAPER","received_at":"2026-01-01T00:00:00Z","dedupe_key":"correction-intake"}
        """,
            201);
    String id = intake.get("review").get("id").asString();
    send(
        "/" + id + "/permissions",
        0,
        """
        {"basis_type":"VERBAL","granted_at":"2026-01-01T00:00:00Z","evidence_note":"口頭確認","dedupe_key":"correction-permission"}
        """,
        201);
    send(
        "/" + id + "/decisions",
        1,
        """
        {"decision":"APPROVE","reason":"確認済み","dedupe_key":"correction-approve"}
        """,
        200);
    String correction =
        """
        {"reason":"誤記の訂正","body":"訂正した本文","received_via":"VERBAL","received_at":"2026-01-02T00:00:00Z","dedupe_key":"correction"}
        """;
    var corrected = send("/" + id + "/corrections", 2, correction, 201);
    String next = corrected.get("review").get("id").asString();
    assertThat(corrected.get("review").get("supersedes_id").asString()).isEqualTo(id);
    assertThat(corrected.get("review").get("status").asString()).isEqualTo("PENDING");
    assertThat(corrected.get("review").get("permission_status").asString())
        .isEqualTo("NOT_GRANTED");
    assertThat(corrected.get("operation").get("review_id").asString()).isEqualTo(next);
    assertThat(corrected.get("operation").get("committed_version").asLong()).isZero();
    var old = read("/" + id, 200);
    assertThat(old.get("body").asString()).isEqualTo("元の本文");
    assertThat(old.get("status").asString()).isEqualTo("WITHDRAWN");
    assertThat(old.get("permission_status").asString()).isEqualTo("GRANTED");
    assertThat(
            jdbc.queryForObject(
                "select after_values->>'permission_status' from t_audit_events where target_id=? and action='REVIEW_CORRECTION_LINKED'",
                String.class,
                id))
        .isEqualTo("GRANTED");
    assertThat(old.get("superseded_by_id").asString()).isEqualTo(next);
    send(
        "/" + next + "/withdrawals",
        0,
        """
        {"reason":"訂正版も取り下げ","dedupe_key":"withdraw-correction"}
        """,
        200);
    var replay = send("/" + id + "/corrections", 2, correction, 200);
    assertThat(replay.get("operation").get("id")).isEqualTo(corrected.get("operation").get("id"));
    assertThat(replay.get("review").get("status").asString()).isEqualTo("WITHDRAWN");
    send(
        "/" + id + "/corrections",
        3,
        correction.replace(
            "\"dedupe_key\":\"correction\"", "\"dedupe_key\":\"another-correction\""),
        409);
    var events = read("/" + id + "/history?size=2", 200);
    assertThat(events.get("content").size()).isEqualTo(2);
    assertThat(events.get("content").get(0).get("type").asString()).isEqualTo("CORRECTION_LINKED");
    assertThat(events.get("page").get("total_pages").asInt()).isGreaterThan(1);
    var earlier = read("/" + id + "/history?size=2&page=1", 200);
    assertThat(earlier.get("content").get(0).get("permission_record_id").asString())
        .isEqualTo(old.get("permission").get("id").asString());
    assertThat(earlier.toString()).doesNotContain("口頭確認", "元の本文");
    currentStore = otherStore;
    read("/" + id, 404);
    read("/" + id + "/history", 404);
  }

  @Test
  void originRequiresCurrentOrderAccessAndEligibleSameStoreOrderButReplayDoesNotRevalidateIt()
      throws Exception {
    String orderId = order();
    String input =
        json.writeValueAsString(
            Map.of(
                "body",
                "関連受注あり",
                "received_via",
                "PAPER",
                "received_at",
                "2026-01-01T00:00:00Z",
                "origin_order_id",
                orderId,
                "dedupe_key",
                "origin-intake"));
    send("", input, 400);
    jdbc.update("update t_orders set status='COMPLETED', completed_at=now() where id=?", orderId);
    var received = send("", input, 201);
    assertThat(received.get("review").get("origin_order_version").asLong()).isZero();
    assertThat(received.get("review").get("origin_checked_at").isNull()).isFalse();
    jdbc.update("update t_orders set completion_invalidated=true where id=?", orderId);
    send("", input, 200);
    send("", input.replace("origin-intake", "new-ineligible"), 400);
    currentStore = otherStore;
    send("", input, 404);
    currentStore = storeId;
    without("PERM_ORDER_MANAGE");
    send("", input, 403);
    read("/" + received.get("review").get("id").asString(), 200);
    Map<String, Object> unlinked =
        new HashMap<>(json.readValue(input, new TypeReference<Map<String, Object>>() {}));
    unlinked.remove("origin_order_id");
    unlinked.put("dedupe_key", "unlinked-intake");
    send("", json.writeValueAsString(unlinked), 201);
    send("", json.writeValueAsString(unlinked), 200);
  }

  @Test
  void listSearchesOnlyLiteralDisplayNamesWithBoundedStablePagesAndNoPrivateDetail()
      throws Exception {
    var one =
        send(
            "",
            """
        {"body":"秘密の本文","display_name":"A%_名","received_via":"PAPER","received_at":"2026-01-01T00:00:00Z","dedupe_key":"list-one"}
        """,
            201);
    var two =
        send(
            "",
            """
        {"body":"A%_名","display_name":"AxY名","received_via":"VERBAL","received_at":"2026-01-01T00:00:00Z","dedupe_key":"list-two"}
        """,
            201);
    String firstId = one.get("review").get("id").asString();
    String secondId = two.get("review").get("id").asString();
    var searched =
        json.readTree(
            mvc.perform(get("/reviews").principal(auth).param("q", "%_"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    assertThat(searched.get("page").get("total_elements").asLong()).isEqualTo(1);
    assertThat(searched.get("content").get(0).get("id").asString()).isEqualTo(firstId);
    assertThat(searched.get("content").get(0).properties())
        .extracting(Map.Entry::getKey)
        .containsExactlyInAnyOrder(
            "id",
            "intake_source",
            "display_name",
            "received_via",
            "received_at",
            "created_at",
            "status",
            "permission_status",
            "version",
            "publication",
            "displayed");
    assertThat(read("?q=秘密の本文", 200).get("page").get("total_elements").asLong()).isZero();
    assertThat(read("?sort=RECEIVED_ASC&size=1", 200).get("content").get(0).get("id").asString())
        .isEqualTo(firstId);
    assertThat(
            read("?sort=RECEIVED_ASC&size=1&page=1", 200)
                .get("content")
                .get(0)
                .get("id")
                .asString())
        .isEqualTo(secondId);
    for (String sort : List.of("RECEIVED_DESC", "CREATED_DESC")) {
      assertThat(read("?sort=" + sort, 200).get("content").get(0).get("id").asString())
          .isEqualTo(secondId);
    }
    assertThat(read("?sort=CREATED_ASC", 200).get("content").get(0).get("id").asString())
        .isEqualTo(firstId);
    assertThat(
            read("?review_id=" + firstId + "&status=APPROVED", 200)
                .get("page")
                .get("total_elements")
                .asLong())
        .isZero();
    var normalized = read("?page=-1&size=0", 200);
    assertThat(normalized.get("page").get("number").asInt()).isZero();
    assertThat(normalized.get("page").get("size").asInt()).isEqualTo(20);
    for (String bad :
        List.of(
            "?page=99999999&size=100",
            "?sort=WRONG",
            "?status=WRONG",
            "/" + firstId + "/history?page=99999999&size=100")) read(bad, 400);
    currentStore = otherStore;
    assertThat(read("", 200).get("page").get("total_elements").asLong()).isZero();
    currentStore = storeId;
  }

  @Test
  void concurrentSameKeyAndCompetingCorrectionsCommitOnlyOnce() throws Exception {
    String input =
        """
        {"body":"並行受付","received_via":"PAPER","received_at":"2026-01-01T00:00:00Z","dedupe_key":"concurrent-intake"}
        """;
    var receipts = concurrent(() -> send("", input, 0), () -> send("", input, 0));
    assertThat(receipts.get(0).get("operation").get("id"))
        .isEqualTo(receipts.get(1).get("operation").get("id"));
    String id = receipts.get(0).get("review").get("id").asString();
    String correction =
        """
        {"reason":"訂正理由","body":"訂正本文","received_via":"PAPER","received_at":"2026-01-01T00:00:00Z","dedupe_key":"race-correction"}
        """;
    var corrections =
        concurrent(
            () -> send("/" + id + "/corrections", 0, correction, 0),
            () -> send("/" + id + "/corrections", 0, correction, 0));
    assertThat(corrections.get(0).get("operation").get("id"))
        .isEqualTo(corrections.get(1).get("operation").get("id"));
    assertThat(
            jdbc.queryForObject(
                "select count(*) from t_reviews where store_id=?", Integer.class, storeId))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from t_review_history where store_id=?", Integer.class, storeId))
        .isEqualTo(3);
    String next = corrections.get(0).get("review").get("id").asString();
    var competing =
        concurrent(
            () ->
                send(
                    "/" + next + "/corrections",
                    0,
                    correction.replace("race-correction", "race-a"),
                    -2),
            () ->
                send(
                    "/" + next + "/corrections",
                    0,
                    correction.replace("race-correction", "race-b"),
                    -2));
    assertThat(competing.stream().filter(result -> result.has("operation")).count()).isEqualTo(1);
    assertThat(competing.stream().filter(result -> result.has("error")).count()).isEqualTo(1);
  }

  @Test
  void auditFailureRollsBackCorrectionAndItsKeyWithoutLeakingPrivateInputToAudit()
      throws Exception {
    var receipt =
        send(
            "",
            """
        {"body":"機密の原文","display_name":"機密の表示名","received_via":"PAPER","received_at":"2026-01-01T00:00:00Z","dedupe_key":"rollback-intake"}
        """,
            201);
    String id = receipt.get("review").get("id").asString();
    String correction =
        """
        {"reason":"機密の訂正理由","body":"機密の新本文","received_via":"PAPER","received_at":"2026-01-01T00:00:00Z","dedupe_key":"rollback-correction"}
        """;
    jdbc.execute(
        "create function fail_review_audit() returns trigger language plpgsql as $$ begin if NEW.action='REVIEW_CORRECTION_RECEIVED' then raise exception '検証用の監査失敗'; end if; return NEW; end $$");
    jdbc.execute(
        "create trigger fail_review_audit before insert on t_audit_events for each row execute function fail_review_audit()");
    try {
      send("/" + id + "/corrections", 0, correction, 500);
    } finally {
      jdbc.execute("drop trigger fail_review_audit on t_audit_events");
      jdbc.execute("drop function fail_review_audit()");
    }
    assertThat(read("/" + id, 200).get("status").asString()).isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from t_reviews where store_id=?", Integer.class, storeId))
        .isEqualTo(1);
    send("/" + id + "/corrections", 0, correction, 201);
    assertThat(
            jdbc.queryForObject(
                "select string_agg(before_values::text || after_values::text, ' ') from t_audit_events where originating_store_id=?",
                String.class,
                storeId))
        .doesNotContain("機密", "本文", "訂正理由", "表示名");
  }

  @Test
  void rejectedAndWithdrawnRecordsCannotRegainEligibility() throws Exception {
    var receipt =
        send(
            "",
            """
        {"body":"却下対象","received_via":"PAPER","received_at":"2026-01-01T00:00:00Z","dedupe_key":"reject-intake"}
        """,
            201);
    String id = receipt.get("review").get("id").asString();
    send(
        "/" + id + "/decisions",
        0,
        """
        {"decision":"REJECT","reason":"対象外","dedupe_key":"reject"}
        """,
        200);
    send(
        "/" + id + "/permissions",
        1,
        """
        {"basis_type":"WRITTEN","granted_at":"2026-01-01T00:00:00Z","evidence_note":"記録","dedupe_key":"rejected-grant"}
        """,
        409);
    send(
        "/" + id + "/withdrawals",
        1,
        """
        {"reason":"元の取り下げ理由","dedupe_key":"rejected-withdraw"}
        """,
        200);
    send(
        "/" + id + "/corrections",
        2,
        """
        {"reason":"別の訂正理由","body":"新しい受付","received_via":"PAPER","received_at":"2026-01-01T00:00:00Z","dedupe_key":"withdrawn-correction"}
        """,
        201);
    var events = read("/" + id + "/history", 200);
    assertThat(events.get("content").get(1).get("reason").asString()).isEqualTo("元の取り下げ理由");
  }

  private List<JsonNode> concurrent(Callable<JsonNode> first, Callable<JsonNode> second)
      throws Exception {
    var barrier = new CyclicBarrier(2);
    var authentication = auth;
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var calls =
          List.of(first, second).stream()
              .map(
                  call ->
                      executor.submit(
                          () -> {
                            SecurityContextHolder.getContext().setAuthentication(authentication);
                            try {
                              barrier.await(10, TimeUnit.SECONDS);
                              return call.call();
                            } finally {
                              SecurityContextHolder.clearContext();
                            }
                          }))
              .toList();
      return List.of(
          calls.get(0).get(20, TimeUnit.SECONDS), calls.get(1).get(20, TimeUnit.SECONDS));
    }
  }

  @Test
  @DisplayName("対象の版は引用符で囲んだ 10 進整数の If-Match だけを受け付け、本文の版は未知の項目として拒むこと")
  void versionTravelsOnlyAsAStrongNumericIfMatch() throws Exception {
    var receipt =
        send(
            "",
            """
        {"body":"版を確認","received_via":"PAPER","received_at":"2026-01-01T00:00:00Z","dedupe_key":"integer-version"}
        """,
            201);
    String id = receipt.get("review").get("id").asString();
    String decision =
        "{\"decision\":\"APPROVE\",\"reason\":\"確認\",\"dedupe_key\":\"strict-version\"}";
    for (String tag : List.of("0", "\"0.5\"", "W/\"0\"", "\"-1\"", "\"true\"", "\"0\", \"1\""))
      send(post("/reviews/" + id + "/decisions").header("If-Match", tag), decision, 400);
    send("/" + id + "/decisions", decision, 428);
    send("/" + id + "/decisions", 0, decision.replace("{", "{\"version\":0,"), 400);
    assertThat(read("/" + id, 200).get("status").asString()).isEqualTo("PENDING");
  }

  @Test
  void moderatorSetsPublicationIndependentlyAndDisplayedFollowsEveryPrerequisite()
      throws Exception {
    String id = intake("publication-intake");
    var hidden = read("/" + id, 200);
    assertThat(hidden.get("publication").get("published").asBoolean()).isFalse();
    assertThat(hidden.get("publication").get("publish_from").isNull()).isTrue();
    assertThat(hidden.get("displayed").asBoolean()).isFalse();
    var published =
        publish(
            id,
            0,
            """
            {"published":true,"display_order":3,"dedupe_key":"publish"}
            """,
            200);
    assertThat(published.get("operation").get("type").asString()).isEqualTo("PUBLICATION_CHANGED");
    assertThat(published.get("review").get("publication").get("published").asBoolean()).isTrue();
    assertThat(published.get("review").get("publication").get("display_order").asInt())
        .isEqualTo(3);
    assertThat(published.get("review").get("displayed").asBoolean()).isFalse();
    send(
        "/" + id + "/decisions",
        1,
        """
        {"decision":"APPROVE","reason":"確認","dedupe_key":"publication-approve"}
        """,
        200);
    assertThat(read("/" + id, 200).get("displayed").asBoolean()).isFalse();
    var granted =
        send(
            "/" + id + "/permissions",
            2,
            """
            {"basis_type":"WRITTEN","granted_at":"2026-01-02T00:00:00Z","evidence_note":"書面","dedupe_key":"publication-grant"}
            """,
            201);
    assertThat(granted.get("review").get("displayed").asBoolean()).isTrue();
    assertThat(read("?review_id=" + id, 200).get("content").get(0).get("displayed").asBoolean())
        .isTrue();
    var scheduled =
        publish(
            id,
            3,
            "{\"published\":true,\"publish_from\":\""
                + OffsetDateTime.now().plusDays(1)
                + "\",\"dedupe_key\":\"schedule\"}",
            200);
    assertThat(scheduled.get("review").get("displayed").asBoolean()).isFalse();
    var ended =
        publish(
            id,
            4,
            "{\"published\":true,\"publish_until\":\""
                + OffsetDateTime.now().minusMinutes(2)
                + "\",\"dedupe_key\":\"ended\"}",
            200);
    assertThat(ended.get("review").get("displayed").asBoolean()).isFalse();
    publish(
        id,
        5,
        """
        {"published":true,"display_order":3,"dedupe_key":"again"}
        """,
        200);
    var revoked =
        send(
            "/" + id + "/permission-revocations",
            6,
            """
            {"withdrawal_received_at":"2026-01-03T00:00:00Z","reason":"撤回","dedupe_key":"publication-revoke"}
            """,
            200);
    assertThat(revoked.get("review").get("publication").get("published").asBoolean()).isTrue();
    assertThat(revoked.get("review").get("displayed").asBoolean()).isFalse();
    var latestChange = read("/" + id + "/history?size=100", 200).get("content").get(1);
    assertThat(latestChange.get("type").asString()).isEqualTo("PUBLICATION_CHANGED");
    assertThat(latestChange.get("after_publication").get("published").asBoolean()).isTrue();
    assertThat(latestChange.get("after_publication").get("display_order").asInt()).isEqualTo(3);
    assertThat(
            jdbc.queryForObject(
                "select after_values->>'display_order' from t_audit_events where target_id=? and action='REVIEW_PUBLICATION_CHANGED' order by id limit 1",
                String.class,
                id))
        .isEqualTo("3");
    // 未設定の公開設定は記事と同じく空文字で残る
    assertThat(
            jdbc.queryForObject(
                "select after_values->>'publish_from' from t_audit_events where target_id=? and action='REVIEW_PUBLICATION_CHANGED' order by id limit 1",
                String.class,
                id))
        .isEmpty();
  }

  @Test
  void withdrawnReviewIsNotDisplayedAndCorrectionStartsHidden() throws Exception {
    String id = intake("withdraw-publication-intake");
    send(
        "/" + id + "/permissions",
        0,
        """
        {"basis_type":"VERBAL","granted_at":"2026-01-01T00:00:00Z","evidence_note":"口頭","dedupe_key":"wp-grant"}
        """,
        201);
    send(
        "/" + id + "/decisions",
        1,
        """
        {"decision":"APPROVE","reason":"確認","dedupe_key":"wp-approve"}
        """,
        200);
    var published =
        publish(
            id,
            2,
            """
            {"published":true,"dedupe_key":"wp-publish"}
            """,
            200);
    assertThat(published.get("review").get("displayed").asBoolean()).isTrue();
    assertThat(publicReviews(storeId, "").get("content")).hasSize(1);
    var corrected =
        send(
            "/" + id + "/corrections",
            3,
            """
            {"reason":"訂正","body":"訂正本文","received_via":"PAPER","received_at":"2026-01-02T00:00:00Z","dedupe_key":"wp-correct"}
            """,
            201);
    assertThat(corrected.get("review").get("publication").get("published").asBoolean()).isFalse();
    var old = read("/" + id, 200);
    assertThat(old.get("status").asString()).isEqualTo("WITHDRAWN");
    assertThat(old.get("publication").get("published").asBoolean()).isTrue();
    assertThat(old.get("displayed").asBoolean()).isFalse();
    assertThat(publicReviews(storeId, "").get("content")).isEmpty();
  }

  @Test
  void publicationRejectsBadPeriodsStaleVersionsForeignStoresAndIntakeOnlyStaff() throws Exception {
    String id = intake("publication-guard-intake");
    String inverted =
        """
        {"published":true,"publish_from":"2026-12-01T20:00:00+09:00","publish_until":"2026-12-01T20:00:00+09:00","dedupe_key":"bad-period"}
        """;
    publish(id, 0, inverted, 400);
    publish(id, 0, inverted.replace("\"published\":true,", ""), 400);
    String valid =
        """
        {"published":true,"publish_from":"2026-12-01T20:00:00+09:00","publish_until":"2026-12-02T03:00:00+09:00","dedupe_key":"valid"}
        """;
    var first = publish(id, 0, valid, 200);
    assertThat(first.get("review").get("publication").get("publish_from").asString())
        .isEqualTo("2026-12-01T11:00:00Z");
    var replay = publish(id, 0, valid, 200);
    assertThat(replay.get("operation").get("id")).isEqualTo(first.get("operation").get("id"));
    assertThat(replay.get("operation").get("replayed").asBoolean()).isTrue();
    publish(id, 0, valid.replace("\"published\":true", "\"published\":false"), 409);
    publish(id, 0, valid.replace("\"valid\"", "\"stale\""), 412);
    currentStore = otherStore;
    publish(id, 1, valid.replace("\"valid\"", "\"foreign\""), 404);
    currentStore = storeId;
    var intakeOnly =
        bearer(
            List.of(
                new SimpleGrantedAuthority("PERM_REVIEW_VIEW"),
                new SimpleGrantedAuthority("PERM_REVIEW_MANAGE")));
    SecurityContextHolder.getContext().setAuthentication(intakeOnly);
    mvc.perform(
            put("/reviews/" + id + "/publication")
                .principal(intakeOnly)
                .header("If-Match", "\"1\"")
                .contentType("application/json")
                .content(valid.replace("\"valid\"", "\"intake-only\"")))
        .andExpect(status().isForbidden());
    SecurityContextHolder.getContext().setAuthentication(auth);
    assertThat(read("/" + id, 200).get("version").asLong()).isEqualTo(1);
  }

  /** 並びと半開区間は PublicationIntegrationTest が持つ。ここは口コミの前提・店舗・応答の形だけを見る。 */
  @Test
  void publicEndpointShowsOnlyEligibleReviewsOfTheNamedStore() throws Exception {
    approveGrantAndPublish("next", "\"published\":true,\"display_order\":1");
    approveGrantAndPublish("first", "\"published\":true,\"display_order\":0");
    String pending = intake("pending-published");
    publish(pending, 0, "{\"published\":true,\"dedupe_key\":\"pending-publish\"}", 200);
    String withdrawn = approveGrantAndPublish("withdrawn", "\"published\":true");
    send(
        "/" + withdrawn + "/withdrawals",
        3,
        "{\"reason\":\"取り下げ\",\"dedupe_key\":\"withdrawn-withdraw\"}",
        200);
    currentStore = otherStore;
    approveGrantAndPublish("foreign", "\"published\":true,\"display_order\":0");
    var all = publicReviews(storeId, "?size=100");
    assertThat(all.get("content"))
        .extracting(r -> r.get("body").asString())
        .containsExactly("first", "next");
    assertThat(all.get("page").get("total_elements").asLong()).isEqualTo(2);
    assertThat(publicReviews(storeId, "?page=1&size=1").get("content"))
        .extracting(r -> r.get("body").asString())
        .containsExactly("next");
    assertThat(all.get("content").get(0).get("received_on").asString()).isEqualTo("2026-01-02");
    assertThat(publicReviews(otherStore, "").get("content"))
        .extracting(r -> r.get("body").asString())
        .containsExactly("foreign");
  }

  /** 一覧の SQL・詳細の displayed・前提の不足（blockers）と shownAt の積が、境界の各行で同じ結論を出す。 */
  @Test
  void listingDisplayedFlagAndBlockersWithShownAtAgreeOnEveryBoundaryRow() throws Exception {
    var now = OffsetDateTime.parse("2026-06-01T00:00:00Z");
    clock.set(now.toInstant());
    var ids = new LinkedHashMap<String, String>();
    ids.put(
        "eq-from",
        approveGrantAndPublish("eq-from", "\"published\":true,\"publish_from\":\"" + now + "\""));
    ids.put(
        "eq-until",
        approveGrantAndPublish("eq-until", "\"published\":true,\"publish_until\":\"" + now + "\""));
    ids.put("hidden", approveGrantAndPublish("hidden", "\"published\":false"));
    ids.put(
        "null-order",
        approveGrantAndPublish(
            "null-order", "\"published\":true,\"publish_from\":\"" + now.minusDays(1) + "\""));
    ids.put(
        "upcoming",
        approveGrantAndPublish(
            "upcoming", "\"published\":true,\"publish_from\":\"" + now.plusMinutes(1) + "\""));
    String pending =
        send(
                "",
                "{\"body\":\"pending\",\"display_name\":\"表示名\",\"received_via\":\"PAPER\",\"received_at\":\"2026-01-01T20:00:00Z\",\"dedupe_key\":\"pending\"}",
                201)
            .get("review")
            .get("id")
            .asString();
    publish(pending, 0, "{\"published\":true,\"dedupe_key\":\"pending-publish\"}", 200);
    ids.put("pending", pending);
    String withdrawn = approveGrantAndPublish("withdrawn", "\"published\":true");
    send(
        "/" + withdrawn + "/withdrawals",
        3,
        "{\"reason\":\"取り下げ\",\"dedupe_key\":\"withdrawn-withdraw\"}",
        200);
    ids.put("withdrawn", withdrawn);
    String revoked = approveGrantAndPublish("revoked", "\"published\":true");
    send(
        "/" + revoked + "/permission-revocations",
        3,
        "{\"withdrawal_received_at\":\"2026-01-03T00:00:00Z\",\"reason\":\"撤回\",\"dedupe_key\":\"revoked-revoke\"}",
        200);
    ids.put("revoked", revoked);

    var listed = new HashSet<String>();
    publicReviews(storeId, "?size=100")
        .get("content")
        .forEach(r -> listed.add(r.get("body").asString()));
    var verdicts = new LinkedHashMap<String, Boolean>();
    for (var row : ids.entrySet()) {
      var detail = read("/" + row.getValue(), 200);
      var p = detail.get("publication");
      boolean shown =
          new Publication(
                  p.get("published").asBoolean(),
                  time(p.get("publish_from")),
                  time(p.get("publish_until")),
                  p.get("display_order").isNull() ? null : p.get("display_order").asInt())
              .shownAt(now);
      boolean eligible = detail.get("publication_blockers").isEmpty();
      assertThat(detail.get("displayed").asBoolean()).as(row.getKey()).isEqualTo(eligible && shown);
      assertThat(listed.contains(row.getKey())).as(row.getKey()).isEqualTo(eligible && shown);
      verdicts.put(row.getKey(), eligible && shown);
    }
    assertThat(verdicts)
        .isEqualTo(
            Map.of(
                "eq-from",
                true,
                "eq-until",
                false,
                "hidden",
                false,
                "null-order",
                true,
                "upcoming",
                false,
                "pending",
                false,
                "withdrawn",
                false,
                "revoked",
                false));
  }

  private static OffsetDateTime time(JsonNode value) {
    return value == null || value.isNull() ? null : OffsetDateTime.parse(value.asString());
  }

  private String intake(String key) throws Exception {
    return send(
            "",
            "{\"body\":\"公開設定の対象\",\"display_name\":\"表示名\",\"received_via\":\"PAPER\",\"received_at\":\"2026-01-01T00:00:00Z\",\"dedupe_key\":\""
                + key
                + "\"}",
            201)
        .get("review")
        .get("id")
        .asString();
  }

  private String approveGrantAndPublish(String body, String publication) throws Exception {
    String id =
        send(
                "",
                "{\"body\":\""
                    + body
                    + "\",\"display_name\":\"表示名\",\"received_via\":\"PAPER\",\"received_at\":\"2026-01-01T20:00:00Z\",\"dedupe_key\":\""
                    + body
                    + "\"}",
                201)
            .get("review")
            .get("id")
            .asString();
    send(
        "/" + id + "/decisions",
        0,
        "{\"decision\":\"APPROVE\",\"reason\":\"確認\",\"dedupe_key\":\"" + body + "-approve\"}",
        200);
    send(
        "/" + id + "/permissions",
        1,
        "{\"basis_type\":\"WRITTEN\",\"granted_at\":\"2026-01-02T00:00:00Z\",\"evidence_note\":\"書面\",\"dedupe_key\":\""
            + body
            + "-grant\"}",
        201);
    publish(id, 2, "{" + publication + ",\"dedupe_key\":\"" + body + "-publish\"}", 200);
    return id;
  }

  private JsonNode publicReviews(Long store, String query) throws Exception {
    return publicReviews(store, query, 200);
  }

  /** 公開端点は未認証で叩かれる。名乗る店舗だけを差し替え、終われば元の担当者と店舗へ戻す。 */
  private JsonNode publicReviews(Long store, String query, int expected) throws Exception {
    var previous = currentStore;
    currentStore = store;
    SecurityContextHolder.getContext()
        .setAuthentication(
            new AnonymousAuthenticationToken(
                "public", "anonymousUser", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
    try {
      return json.readTree(
          mvc.perform(get("/reviews/public" + query))
              .andExpect(status().is(expected))
              .andReturn()
              .getResponse()
              .getContentAsString());
    } finally {
      currentStore = previous;
      SecurityContextHolder.getContext().setAuthentication(auth);
    }
  }

  private JsonNode publish(String id, long version, String body, int expected) throws Exception {
    return json.readTree(
        mvc.perform(
                put("/reviews/" + id + "/publication")
                    .principal(auth)
                    .header("If-Match", "\"" + version + "\"")
                    .contentType("application/json")
                    .content(body))
            .andExpect(status().is(expected))
            .andReturn()
            .getResponse()
            .getContentAsString());
  }

  private String order() {
    return new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
        .execute(
            status -> {
              var item =
                  context
                      .getBean(ServiceItemRepository.class)
                      .saveAndFlush(
                          ServiceItem.create(
                              currentStore,
                              new ServiceTerms(ServiceKind.COURSE, "検証コース", 60, null, 1000, 500)));
              var revision =
                  context
                      .getBean(ServiceRevisionRepository.class)
                      .saveAndFlush(ServiceRevision.record(item, null, actorId));
              var row =
                  Order.builder()
                      .status(OrderStatus.CONFIRMED)
                      .businessDate(LocalDate.now())
                      .course(
                          new OrderCourse(
                              item.getId(),
                              revision.getId(),
                              1,
                              "検証コース",
                              60,
                              1000,
                              500,
                              "CURRENT_SETTING",
                              OffsetDateTime.now()))
                      .build();
              row.setStoreId(item.getStoreId());
              return context.getBean(OrderRepository.class).saveAndFlush(row).getId();
            });
  }

  /**
   * 本番と同じ引数解決器の並び（Pageable の検査・副キー補完と現在店舗）を standalone の MockMvc へ渡す。 担当者は検証用の 2 店舗を授権されている扱いにする —
   * 集合の照合そのものは店舗集合の試験が担う。
   */
  private HandlerMethodArgumentResolver[] argumentResolvers() {
    List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
    var scopes =
        new StoreScopeHolder() {
          @Override
          public StoreScope current() {
            return new StoreScope(Set.of(storeId, otherStore));
          }
        };
    new WebBindingConfig(
            new PageableHandlerMethodArgumentResolver(),
            new CurrentStoreArgumentResolver(scopes, id -> true))
        .addArgumentResolvers(resolvers);
    return resolvers.toArray(HandlerMethodArgumentResolver[]::new);
  }

  /** handler は利用者 ID を検証済みの Bearer トークンから読むため、担当者をそのトークンとして載せる。 */
  private Authentication bearer(Collection<? extends GrantedAuthority> authorities) {
    var jwt =
        Jwt.withTokenValue("token")
            .header("alg", "HS256")
            .subject(email)
            .claim(JwtClaims.USER_ID, actorId)
            .build();
    return new JwtAuthenticationToken(jwt, authorities);
  }

  /** 以後の要求を、指定した権限を外した担当者として送る。 */
  private void without(String authority) {
    auth =
        bearer(
            auth.getAuthorities().stream()
                .filter(granted -> !authority.equals(granted.getAuthority()))
                .toList());
    SecurityContextHolder.getContext().setAuthentication(auth);
  }

  private JsonNode read(String path, int expected) throws Exception {
    return json.readTree(
        mvc.perform(get("/reviews" + path).principal(auth))
            .andExpect(status().is(expected))
            .andReturn()
            .getResponse()
            .getContentAsString());
  }

  private JsonNode send(String path, String body, int expected) throws Exception {
    return send(post("/reviews" + path), body, expected);
  }

  /** 既存の口コミを指す書き込み。読んだ版を If-Match で送る。 */
  private JsonNode send(String path, long version, String body, int expected) throws Exception {
    return send(post("/reviews" + path).header("If-Match", "\"" + version + "\""), body, expected);
  }

  /** expected が 0 なら成功のどちらか、負なら成立か版の食い違い（412）を受け入れる（競合の敗者）。 */
  private JsonNode send(MockHttpServletRequestBuilder request, String body, int expected)
      throws Exception {
    var response =
        mvc.perform(request.principal(auth).contentType("application/json").content(body))
            .andExpect(
                result -> {
                  int code = result.getResponse().getStatus();
                  if (expected > 0) assertThat(code).isEqualTo(expected);
                  else if (expected == 0) assertThat(code).isIn(200, 201);
                  else assertThat(code).isIn(201, 412);
                })
            .andReturn()
            .getResponse();
    return json.readTree(response.getContentAsString());
  }

  @Configuration
  @EnableAutoConfiguration
  @EnableMethodSecurity(jsr250Enabled = true)
  @EntityScan("com.kizuna")
  @EnableJpaRepositories("com.kizuna")
  @ComponentScan(basePackageClasses = ReviewService.class)
  @Import({
    ActorIdentityService.class,
    AuditWriter.class,
    BusinessAudit.class,
    OperationReceipts.class,
    ReviewController.class,
    ReviewOriginLookup.class
  })
  static class Config {
    @Bean
    SettableClock clock() {
      return new SettableClock();
    }

    @Bean
    AppProperties properties() {
      return new AppProperties();
    }
  }

  /** 掲出の境界を分単位で固定するための時計。未設定なら現在時刻。時間帯は店舗の現地日付を確かめるため東京に置く。 */
  static class SettableClock extends Clock {
    private static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");
    private volatile Instant fixed;

    void set(Instant instant) {
      fixed = instant;
    }

    @Override
    public ZoneId getZone() {
      return ZONE;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Instant instant() {
      var at = fixed;
      return at == null ? Instant.now() : at;
    }
  }
}
