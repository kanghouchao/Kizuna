package com.kizuna.advertising;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.kizuna.advertising.api.AdvertisingCostController;
import com.kizuna.advertising.api.dto.AdvertisingRequests.CopyRequest;
import com.kizuna.advertising.api.dto.AdvertisingRequests.CreateRequest;
import com.kizuna.advertising.api.dto.AdvertisingRequests.DeleteRequest;
import com.kizuna.advertising.api.dto.AdvertisingRequests.ReplaceRequest;
import com.kizuna.advertising.application.AdvertisingExportService;
import com.kizuna.advertising.application.AdvertisingMediaComparison;
import com.kizuna.advertising.application.AdvertisingMediaService;
import com.kizuna.advertising.application.AdvertisingOrderCostService;
import com.kizuna.advertising.application.AdvertisingService;
import com.kizuna.advertising.domain.AdvertisingCategory;
import com.kizuna.advertising.domain.AdvertisingChange;
import com.kizuna.advertising.domain.AdvertisingChangeRepository;
import com.kizuna.advertising.domain.AdvertisingOrderCostReport;
import com.kizuna.advertising.infrastructure.AdvertisingRecords;
import com.kizuna.medium.domain.Medium;
import com.kizuna.medium.domain.MediumRepository;
import com.kizuna.medium.lookup.MediumLookup;
import com.kizuna.order.domain.AcquisitionSource;
import com.kizuna.order.domain.Order;
import com.kizuna.order.domain.OrderAcquisition;
import com.kizuna.order.domain.OrderCourses;
import com.kizuna.order.domain.OrderStatus;
import com.kizuna.order.reporting.AdvertisingOrderReader;
import com.kizuna.receipt.domain.OperationReceiptRepository;
import com.kizuna.receipt.once.OperationReceipts;
import com.kizuna.shared.config.AppProperties;
import com.kizuna.shared.exception.CommonExceptionHandler;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.exception.ServiceUnavailableException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.IntegrationTestDatabase;
import com.kizuna.shared.storescope.CurrentStoreArgumentResolver;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.shared.web.JwtClaims;
import com.kizuna.shared.web.WebBindingConfig;
import com.kizuna.user.application.BusinessAudit;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.hibernate.SpringBeanContainer;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdvertisingIntegrationTest {
  private static final Sort NEWEST_FIRST =
      Sort.by(Sort.Direction.DESC, AdvertisingChange::getCreatedAt, AdvertisingChange::getId);
  AnnotationConfigApplicationContext context;
  AdvertisingService service;
  JdbcTemplate jdbc;
  String medium;
  String otherStoreMedium;

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    service = context.getBean(AdvertisingService.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    jdbc.execute("CREATE UNIQUE INDEX uq_ad_test_month ON t_advertising_months(store_id,month)");
    jdbc.execute(
        "CREATE UNIQUE INDEX uq_t_operation_receipts_key ON t_operation_receipts(store_id,actor_id,operation_key)");
  }

  @AfterAll
  void close() {
    SecurityContextHolder.clearContext();
    if (context != null) context.close();
  }

  @BeforeEach
  void setup() {
    jdbc.execute(
        "TRUNCATE t_advertising_changes,t_operation_receipts,t_advertising_costs,t_advertising_months,t_media");
    jdbc.execute("TRUNCATE t_orders CASCADE");
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "reader", "unused", List.of(new SimpleGrantedAuthority("PERM_ORDER_MANAGE"))));
    reset(context.getBean(AdvertisingRecords.class));
    reset((BusinessAudit) AopTestUtils.getTargetObject(context.getBean(BusinessAudit.class)));
    context.getBean(AppProperties.class).getAdvertisingCost().setMaxOrders(20000);
    medium = medium(1L, "媒体");
    otherStoreMedium = medium(2L, "媒体");
  }

  String medium(long store, String name) {
    return new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
        .execute(
            tx -> {
              var row = Medium.builder().name(name).build();
              row.setStoreId(store);
              context.getBean(EntityManager.class).persist(row);
              return row.getId();
            });
  }

  CreateRequest create(String month, Integer count, int amount, UUID key) {
    return new CreateRequest(
        month, AdvertisingCategory.SALES, " " + medium + " ", null, "プラン", count, amount, key);
  }

  @Test
  void lifecycleReplaysTheCurrentStateAndRetainsDeletedHistory() {
    var request = create("2026-09", null, 100, UUID.randomUUID());
    var first = service.create(1L, request.command(), 42L);
    assertThat(first.inquiryCount()).isNull();
    var update =
        new ReplaceRequest(
            AdvertisingCategory.RECRUITMENT, medium, null, null, 0, 200, "修正", UUID.randomUUID());
    var second = service.replace(1L, update.command(first.id(), first.version()), 42L);
    assertThat(second.version()).isGreaterThan(first.version());
    assertThat(second.inquiryCount()).isZero();
    assertThat(service.create(1L, request.command(), 42L)).isEqualTo(second);
    assertThat(service.replace(1L, update.command(first.id(), first.version()), 42L))
        .isEqualTo(second);
    var deletion = new DeleteRequest("誤入力", UUID.randomUUID());
    service.delete(1L, deletion.command(first.id(), second.version()), 42L);
    service.delete(1L, deletion.command(first.id(), second.version()), 42L);
    assertThat(service.replace(1L, update.command(first.id(), first.version()), 42L).version())
        .isGreaterThan(second.version());
    assertThatThrownBy(() -> service.get(1L, first.id())).isInstanceOf(NotFoundException.class);
    assertThat(service.month(1L, "2026-09").recordedTotalAmount()).isZero();
    assertThat(service.month(1L, "2026-09").version()).isEqualTo(3);
    var history = service.changes(1L, "2026-09", PageRequest.of(0, 2, NEWEST_FIRST));
    assertThat(history.getContent()).hasSize(2);
    assertThat(history.getTotalElements()).isEqualTo(3);
    assertThat(service.changes(1L, "2026-09", PageRequest.of(1, 2, NEWEST_FIRST)).getContent())
        .hasSize(1);
    var change = service.changeDetail(1L, "2026-09", history.getContent().getFirst().getId());
    assertThat(change.before().amount()).isEqualTo(200);
    assertThat(change.after()).isNull();
    assertThat(change.change().getActorId()).isEqualTo(42);
    assertThatThrownBy(() -> service.changeDetail(1L, "2026-10", change.change().getId()))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void writeResponsesCarryTheTimesThatAReadReturns() {
    var created = service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L);
    assertThat(service.get(1L, created.id())).isEqualTo(created);
    var replaced =
        service.replace(
            1L,
            new ReplaceRequest(
                    AdvertisingCategory.SALES, medium, null, null, 0, 200, "修正", UUID.randomUUID())
                .command(created.id(), created.version()),
            42L);
    assertThat(service.get(1L, created.id())).isEqualTo(replaced);
  }

  @Test
  void rejectsKeyReuseAndStaleVersions() {
    UUID key = UUID.randomUUID();
    var c = service.create(1L, create("2026-09", 0, 0, key).command(), 42L);
    assertThatThrownBy(() -> service.create(1L, create("2026-09", 0, 1, key).command(), 42L))
        .isInstanceOf(ConflictException.class);
    service.replace(
        1L,
        new ReplaceRequest(
                AdvertisingCategory.SALES, medium, null, null, null, 0, "修正", UUID.randomUUID())
            .command(c.id(), c.version()),
        42L);
    assertThatThrownBy(
            () ->
                service.delete(
                    1L,
                    new DeleteRequest("削除", UUID.randomUUID()).command(c.id(), c.version()),
                    42L))
        .isInstanceOf(PreconditionFailedException.class);
  }

  @Test
  void copiesOnlyEmptyMonthAndClearsInquiryCounts() {
    service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L);
    service.create(1L, create("2026-09", 5, 200, UUID.randomUUID()).command(), 42L);
    var request = new CopyRequest(2L, "引継ぎ", UUID.randomUUID());
    var copied = service.copy(1L, request.command("2026-10", 0L), 42L);
    assertThat(copied.copiedCount()).isEqualTo(2);
    assertThat(service.copy(1L, request.command("2026-10", 0L), 42L)).isEqualTo(copied);
    assertThat(service.list(1L, "2026-10", PageRequest.of(0, 100)).getContent())
        .allSatisfy(c -> assertThat(c.inquiryCount()).isNull());
    assertThat(service.month(1L, "2026-10").recordedTotalAmount()).isEqualTo(300);
    assertThatThrownBy(
            () ->
                service.copy(
                    1L, new CopyRequest(2L, "再度", UUID.randomUUID()).command("2026-10", 1L), 42L))
        .isInstanceOf(ConflictException.class);
    assertThatThrownBy(
            () ->
                service.copy(
                    1L, new CopyRequest(0L, "空月", UUID.randomUUID()).command("2026-12", 0L), 42L))
        .isInstanceOf(ServiceException.class);
  }

  @Test
  void filtersAllStoreResourcesAndHistories() {
    var c = service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L);
    var change =
        service.changes(1L, "2026-09", PageRequest.of(0, 20, NEWEST_FIRST)).getContent().getFirst();
    assertThat(service.list(2L, "2026-09", PageRequest.of(0, 20)).getContent()).isEmpty();
    assertThat(service.month(2L, "2026-09").recordedTotalAmount()).isZero();
    assertThat(service.snapshot(2L, "2026-09").costs()).isEmpty();
    assertThat(service.changes(2L, "2026-09", PageRequest.of(0, 20, NEWEST_FIRST)).getContent())
        .isEmpty();
    assertThatThrownBy(() -> service.get(2L, c.id())).isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> service.changeDetail(2L, "2026-09", change.getId()))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void auditFailureRollsBackCostMonthHistoryAndReceipt() {
    doThrow(new IllegalStateException("監査失敗"))
        .when((BusinessAudit) AopTestUtils.getTargetObject(context.getBean(BusinessAudit.class)))
        .record(any(), any(), any(), any(), any(), any(), any(), any(), any());
    assertThatThrownBy(
            () -> service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L))
        .isInstanceOf(IllegalStateException.class);
    for (var table :
        List.of(
            "t_advertising_costs",
            "t_advertising_months",
            "t_advertising_changes",
            "t_operation_receipts"))
      assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class)).isZero();
  }

  @Test
  void concurrentSameKeyCreatesExactlyOneRecordAndAuditHistory() throws Exception {
    var request = create("2026-09", 0, 100, UUID.randomUUID());
    var result =
        race(
            () -> service.create(1L, request.command(), 42L),
            () -> service.create(1L, request.command(), 42L));
    assertThat(result.get(0)).isEqualTo(result.get(1));
    assertThat(service.month(1L, "2026-09").entryCount()).isEqualTo(1);
    assertThat(service.changes(1L, "2026-09", PageRequest.of(0, 20, NEWEST_FIRST)).getContent())
        .hasSize(1);
  }

  @Test
  void competingCopiesAndEditsRejectOneOperation() throws Exception {
    var c = service.create(1L, create("2026-09", 1, 100, UUID.randomUUID()).command(), 42L);
    var copies =
        race(
            () ->
                service.copy(
                    1L, new CopyRequest(1L, "複製", UUID.randomUUID()).command("2026-10", 0L), 42L),
            () ->
                service.copy(
                    1L, new CopyRequest(1L, "複製", UUID.randomUUID()).command("2026-10", 0L), 42L));
    assertThat(copies.stream().filter(v -> v instanceof PreconditionFailedException)).hasSize(1);
    assertThat(service.month(1L, "2026-10").entryCount()).isEqualTo(1);
    var edits =
        race(
            () ->
                service.replace(
                    1L,
                    new ReplaceRequest(
                            AdvertisingCategory.SALES,
                            medium,
                            null,
                            null,
                            0,
                            200,
                            "変更",
                            UUID.randomUUID())
                        .command(c.id(), c.version()),
                    42L),
            () ->
                service.replace(
                    1L,
                    new ReplaceRequest(
                            AdvertisingCategory.SALES,
                            medium,
                            null,
                            null,
                            0,
                            300,
                            "変更",
                            UUID.randomUUID())
                        .command(c.id(), c.version()),
                    42L));
    assertThat(edits.stream().filter(v -> v instanceof PreconditionFailedException)).hasSize(1);
    assertThat(service.month(1L, "2026-09").recordedTotalAmount()).isIn(200L, 300L);
  }

  @Test
  void changedSourceAndCopyLimitNeverPartiallyWrite() {
    service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L);
    service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L);
    assertThatThrownBy(
            () ->
                service.copy(
                    1L, new CopyRequest(1L, "複製", UUID.randomUUID()).command("2026-10", 0L), 42L))
        .isInstanceOf(ConflictException.class);
    context.getBean(AppProperties.class).getAdvertisingCost().setMaxOrders(1);
    assertThatThrownBy(
            () ->
                service.copy(
                    1L, new CopyRequest(2L, "複製", UUID.randomUUID()).command("2026-10", 0L), 42L))
        .isInstanceOf(ServiceUnavailableException.class);
    assertThat(service.month(1L, "2026-10").entryCount()).isZero();
    assertThat(service.month(1L, "2026-10").version()).isZero();
  }

  @Test
  void exportKeepsRowsAndTotalsInTheSameSnapshotDuringWrites() {
    service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L);
    doAnswer(
            invocation -> {
              var rows = invocation.callRealMethod();
              try (var pool = Executors.newSingleThreadExecutor()) {
                pool.submit(
                        () -> {
                          service.create(
                              1L, create("2026-09", 0, 200, UUID.randomUUID()).command(), 42L);
                        })
                    .get(5, TimeUnit.SECONDS);
              }
              return rows;
            })
        .when(context.getBean(AdvertisingRecords.class))
        .all(eq(1L), eq("2026-09"), anyInt());
    var snapshot = service.snapshot(1L, "2026-09");
    assertThat(snapshot.costs()).hasSize(1);
    assertThat(snapshot.summary().recordedTotalAmount()).isEqualTo(100);
    assertThat(snapshot.summary().version()).isEqualTo(1);
    assertThat(service.month(1L, "2026-09").recordedTotalAmount()).isEqualTo(300);
  }

  @Test
  void mediaSummaryKeepsInquiryAmountAndRevisionTogetherAndRecalculatesAfterDeletion() {
    var first = service.create(1L, create("2026-09", 5, 100, UUID.randomUUID()).command(), 42L);
    var media =
        new AdvertisingMediaService(
            context.getBean(AdvertisingMediaComparison.class),
            context.getBean(AppProperties.class));
    service.create(
        2L,
        new CreateRequest(
                "2026-09",
                AdvertisingCategory.SALES,
                otherStoreMedium,
                null,
                null,
                100,
                10000,
                UUID.randomUUID())
            .command(),
        42L);
    doAnswer(
            invocation -> {
              var rows = invocation.callRealMethod();
              try (var pool = Executors.newSingleThreadExecutor()) {
                pool.submit(
                        () -> {
                          service.create(
                              1L, create("2026-09", null, 200, UUID.randomUUID()).command(), 42L);
                        })
                    .get(5, TimeUnit.SECONDS);
              }
              return rows;
            })
        .when(context.getBean(AdvertisingRecords.class))
        .all(eq(1L), eq("2026-09"), anyInt());
    var before = media.view(1L, "2026-09");
    assertThat(before.monthVersion()).isEqualTo(1);
    assertThat(before.report().recordedTotalAmount()).isEqualTo(100);
    assertThat(before.report().rows().getFirst().recordedInquiryCountSum()).isEqualTo(5);
    assertThat(before.report().entryCount()).isEqualTo(1);
    reset(context.getBean(AdvertisingRecords.class));
    var after = media.view(1L, "2026-09");
    assertThat(after.monthVersion()).isEqualTo(2);
    assertThat(after.report().recordedTotalAmount()).isEqualTo(300);
    assertThat(after.report().rows().getFirst().unrecordedInquiryEntryCount()).isEqualTo(1);
    service.delete(
        1L, new DeleteRequest("修正", UUID.randomUUID()).command(first.id(), first.version()), 42L);
    var deleted = media.view(1L, "2026-09");
    assertThat(deleted.report().recordedTotalAmount()).isEqualTo(200);
    assertThat(deleted.report().rows().getFirst().recordedInquiryCountSum()).isNull();
    context.getBean(AppProperties.class).getAdvertisingCost().setMaxOrders(1);
    service.create(1L, create("2026-09", 0, 0, UUID.randomUUID()).command(), 42L);
    assertThatThrownBy(() -> media.view(1L, "2026-09"))
        .isInstanceOf(ServiceUnavailableException.class);
  }

  @Test
  void copyAuditFailureRollsBackEveryCopiedRowAndAllowsRetry() {
    service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L);
    service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L);
    var audits = (BusinessAudit) AopTestUtils.getTargetObject(context.getBean(BusinessAudit.class));
    var count = new AtomicInteger();
    doAnswer(
            invocation -> {
              if (count.incrementAndGet() == 2) throw new IllegalStateException("監査失敗");
              return null;
            })
        .when(audits)
        .record(any(), any(), any(), any(), any(), any(), any(), any(), any());
    var request = new CopyRequest(2L, "引継ぎ", UUID.randomUUID());
    assertThatThrownBy(() -> service.copy(1L, request.command("2026-10", 0L), 42L))
        .isInstanceOf(IllegalStateException.class);
    assertThat(service.month(1L, "2026-10").entryCount()).isZero();
    assertThat(service.month(1L, "2026-10").version()).isZero();
    assertThat(service.changes(1L, "2026-10", PageRequest.of(0, 20, NEWEST_FIRST)).getContent())
        .isEmpty();
    reset(audits);
    assertThat(service.copy(1L, request.command("2026-10", 0L), 42L).copiedCount()).isEqualTo(2);
  }

  private MockMvc mvc() {
    List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
    new WebBindingConfig(
            new PageableHandlerMethodArgumentResolver(),
            new CurrentStoreArgumentResolver(new StoreScopeHolder(), store -> true))
        .addArgumentResolvers(resolvers);
    // 本番（application.yml）と同じく未知の項目を拒否する
    var json =
        JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
    return MockMvcBuilders.standaloneSetup(
            new AdvertisingCostController(service, mock(AdvertisingExportService.class)))
        .setCustomArgumentResolvers(resolvers.toArray(HandlerMethodArgumentResolver[]::new))
        .setControllerAdvice(new CommonExceptionHandler())
        .setMessageConverters(new JacksonJsonHttpMessageConverter(json))
        .build();
  }

  /** handler は利用者 ID を検証済みの Bearer トークンから読むため、担当者をそのトークンとして要求に載せる。 */
  private MockHttpServletResponse http(
      MockHttpServletRequestBuilder request, String ifMatch, String body) throws Exception {
    var jwt =
        Jwt.withTokenValue("token")
            .header("alg", "HS256")
            .subject("manager")
            .claim(JwtClaims.USER_ID, 42L)
            .build();
    request.principal(new JwtAuthenticationToken(jwt, List.of())).header("X-Store-ID", 1L);
    if (ifMatch != null) request.header("If-Match", ifMatch);
    request.contentType("application/json").content(body);
    return mvc().perform(request).andReturn().getResponse();
  }

  private static String tag(long version) {
    return "\"" + version + "\"";
  }

  private String replacement(int amount, UUID key) {
    return "{\"category\":\"SALES\",\"medium_id\":\""
        + medium
        + "\",\"agency_name\":null,\"plan_name\":null,\"inquiry_count\":0,\"amount\":"
        + amount
        + ",\"reason\":\"修正\",\"request_id\":\""
        + key
        + "\"}";
  }

  private static String removal(UUID key) {
    return "{\"reason\":\"誤入力\",\"request_id\":\"" + key + "\"}";
  }

  private static String copying(long sourceVersion, UUID key) {
    return "{\"source_version\":"
        + sourceVersion
        + ",\"reason\":\"引継ぎ\",\"request_id\":\""
        + key
        + "\"}";
  }

  @Test
  @DisplayName("HTTP で変更は If-Match の版で照合し、成立後の同じ要求キーの再送は版が進んでいても同じ結果を返すこと")
  void overHttpReplaceComparesIfMatchAndReplaysAfterTheVersionAdvanced() throws Exception {
    var c = service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L);
    String path = "/advertising-costs/" + c.id();
    var key = UUID.randomUUID();
    assertThat(http(put(path), null, replacement(200, key)).getStatus()).isEqualTo(428);
    assertThat(http(put(path), tag(c.version() + 1), replacement(200, key)).getStatus())
        .isEqualTo(412);
    var first = http(put(path), tag(c.version()), replacement(200, key));
    assertThat(first.getStatus()).isEqualTo(200);
    assertThat(service.get(1L, c.id()).version()).isGreaterThan(c.version());
    var replayed = http(put(path), tag(c.version()), replacement(200, key));
    assertThat(replayed.getStatus()).isEqualTo(200);
    assertThat(replayed.getContentAsString()).isEqualTo(first.getContentAsString());
    assertThat(http(put(path), null, replacement(200, key)).getStatus()).isEqualTo(428);
    var stale = http(put(path), tag(c.version()), replacement(300, UUID.randomUUID()));
    assertThat(stale.getStatus()).isEqualTo(412);
    assertThat(stale.getContentAsString()).contains("広告費が他の操作で更新されています");
    assertThat(service.get(1L, c.id()).amount()).isEqualTo(200);
  }

  @Test
  @DisplayName("HTTP で削除は If-Match の版で照合し、成立後の同じ要求キーの再送は 204 を返すこと")
  void overHttpDeleteComparesIfMatchAndReplaysAfterDeletion() throws Exception {
    var c = service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L);
    String path = "/advertising-costs/" + c.id();
    var key = UUID.randomUUID();
    assertThat(http(delete(path), null, removal(key)).getStatus()).isEqualTo(428);
    assertThat(http(delete(path), tag(c.version() + 1), removal(key)).getStatus()).isEqualTo(412);
    assertThat(http(delete(path), tag(c.version()), removal(key)).getStatus()).isEqualTo(204);
    assertThat(http(delete(path), tag(c.version()), removal(key)).getStatus()).isEqualTo(204);
    assertThat(http(delete(path), null, removal(key)).getStatus()).isEqualTo(428);
    assertThatThrownBy(() -> service.get(1L, c.id())).isInstanceOf(NotFoundException.class);
  }

  @Test
  @DisplayName("HTTP で前月コピーは対象月の版を If-Match（空の月は \"0\"）、前月の版を本文で照合し、412 と 409 を分けること")
  void overHttpCopySplitsTheTargetPreconditionFromTheSourceConflict() throws Exception {
    service.create(1L, create("2026-09", 0, 100, UUID.randomUUID()).command(), 42L);
    service.create(1L, create("2026-09", 5, 200, UUID.randomUUID()).command(), 42L);
    String path = "/advertising-cost-months/2026-10/copies";
    assertThat(http(post(path), null, copying(2, UUID.randomUUID())).getStatus()).isEqualTo(428);
    var staleTarget = http(post(path), tag(1), copying(2, UUID.randomUUID()));
    assertThat(staleTarget.getStatus()).isEqualTo(412);
    assertThat(staleTarget.getContentAsString()).contains("対象月の広告費が他の操作で更新されています");
    var staleSource = http(post(path), tag(0), copying(1, UUID.randomUUID()));
    assertThat(staleSource.getStatus()).isEqualTo(409);
    assertThat(staleSource.getContentAsString()).contains("前月の広告費が更新されています");
    assertThat(
            JsonMapper.builder()
                .build()
                .readTree(staleSource.getContentAsString())
                .path("details")
                .has("source_version"))
        .isTrue();
    // 両方が古ければ、要求の URL が指す対象月の版を先に答える
    assertThat(http(post(path), tag(1), copying(1, UUID.randomUUID())).getStatus()).isEqualTo(412);
    assertThat(service.month(1L, "2026-10").entryCount()).isZero();

    var key = UUID.randomUUID();
    var copied = http(post(path), tag(0), copying(2, key));
    assertThat(copied.getStatus()).isEqualTo(201);
    assertThat(service.month(1L, "2026-10").version()).isEqualTo(1);
    var replayed = http(post(path), tag(0), copying(2, key));
    assertThat(replayed.getStatus()).isEqualTo(201);
    assertThat(replayed.getContentAsString()).isEqualTo(copied.getContentAsString());
    var occupied = http(post(path), tag(1), copying(2, UUID.randomUUID()));
    assertThat(occupied.getStatus()).isEqualTo(409);
    assertThat(occupied.getContentAsString()).contains("対象月に広告費があります");
    assertThat(service.month(1L, "2026-10").entryCount()).isEqualTo(2);
  }

  List<Object> race(Callable<?> first, Callable<?> second) throws Exception {
    var gate = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var futures = new ArrayList<Future<Object>>();
      for (var work : List.of(first, second))
        futures.add(
            pool.submit(
                () -> {
                  gate.await();
                  try {
                    return work.call();
                  } catch (RuntimeException ex) {
                    return ex;
                  }
                }));
      var result = new ArrayList<Object>();
      for (var future : futures) result.add(future.get(15, TimeUnit.SECONDS));
      return result;
    }
  }

  String order(
      long store,
      String month,
      OrderAcquisition acquisition,
      OrderStatus status,
      boolean invalid,
      int amount) {
    return new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
        .execute(
            tx -> {
              var order =
                  Order.builder()
                      .businessDate(LocalDate.parse(month + "-01"))
                      .acquisitionSource(acquisition.source())
                      .mediumId(acquisition.mediumId())
                      .status(OrderStatus.CONFIRMED)
                      .build();
              order.setStoreId(store);
              order.adoptCourse(OrderCourses.course("検証コース", 60, amount), List.of());
              if (status == OrderStatus.COMPLETED) {
                order.completeWith(0, 0, OffsetDateTime.now());
                if (invalid) order.invalidateCompletion();
              } else if (status == OrderStatus.CANCELLED)
                order.cancelWith("検証", 42L, OffsetDateTime.now());
              else if (status == OrderStatus.IN_SERVICE)
                order.start("検証", 42L, OffsetDateTime.now());
              context.getBean(EntityManager.class).persist(order);
              return order.getId();
            });
  }

  @Test
  void orderComparisonUsesOriginalMonthValidOrdersAndExcludesRecruitment() {
    var cost = service.create(1L, create("2026-09", 999, 100, UUID.randomUUID()).command(), 42L);
    service.create(
        1L,
        new CreateRequest(
                "2026-09",
                AdvertisingCategory.RECRUITMENT,
                medium,
                null,
                null,
                null,
                10000,
                UUID.randomUUID())
            .command(),
        42L);
    var viaMedium = new OrderAcquisition(AcquisitionSource.MEDIA, medium);
    order(1, "2026-09", viaMedium, OrderStatus.COMPLETED, false, 100);
    var free = order(1, "2026-09", viaMedium, OrderStatus.COMPLETED, false, 0);
    order(1, "2026-09", viaMedium, OrderStatus.COMPLETED, true, 100);
    order(1, "2026-09", viaMedium, OrderStatus.CANCELLED, false, 100);
    order(1, "2026-09", viaMedium, OrderStatus.CONFIRMED, false, 100);
    order(1, "2026-09", viaMedium, OrderStatus.IN_SERVICE, false, 100);
    order(1, "2026-10", viaMedium, OrderStatus.COMPLETED, false, 100);
    order(1, "2026-09", OrderAcquisition.UNSET, OrderStatus.COMPLETED, false, 0);
    order(
        1,
        "2026-09",
        new OrderAcquisition(AcquisitionSource.REPEAT, null),
        OrderStatus.COMPLETED,
        false,
        100);
    order(2, "2026-09", OrderAcquisition.UNSET, OrderStatus.COMPLETED, false, 100);
    var compare = context.getBean(AdvertisingOrderCostService.class);
    var report = compare.view(1L, "2026-09").report();
    assertThat(report.costEntryCount()).isEqualTo(1);
    assertThat(report.recordedSalesAmount()).isEqualTo(100);
    assertThat(report.validCompletedOrderCount()).isEqualTo(4);
    assertThat(report.zeroAmountOrderCount()).isEqualTo(2);
    assertThat(report.unnamedMediaOrderCount()).isEqualTo(1);
    assertThat(report.otherRouteOrderCount()).isEqualTo(1);
    assertThat(report.rows())
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.medium().id()).isEqualTo(medium);
              assertThat(row.validCompletedOrderCount()).isEqualTo(2);
              assertThat(row.zeroAmountOrderCount()).isEqualTo(1);
              assertThat(row.costPerOrder()).isEqualTo("50.00");
              assertThat(row.calculationStatus())
                  .isEqualTo(AdvertisingOrderCostReport.Status.CALCULATED);
            });
    jdbc.update("update t_orders set completion_invalidated=true where id=?", free);
    assertThat(compare.view(1L, "2026-09").report().rows().getFirst().costPerOrder())
        .isEqualTo("100.00");
    service.delete(
        1L, new DeleteRequest("訂正", UUID.randomUUID()).command(cost.id(), cost.version()), 42L);
    assertThat(compare.view(1L, "2026-09").report().recordedSalesAmount()).isNull();
  }

  @Test
  void orderAndCostChangesShareOneSnapshotAndReadLimitFailsClosed() throws Exception {
    service.create(1L, create("2026-09", null, 100, UUID.randomUUID()).command(), 42L);
    order(1, "2026-09", OrderAcquisition.UNSET, OrderStatus.COMPLETED, false, 100);
    var changed = new AtomicInteger();
    doAnswer(
            invocation -> {
              var rows = invocation.callRealMethod();
              if (changed.getAndIncrement() == 0) {
                try (var pool = Executors.newSingleThreadExecutor()) {
                  pool.submit(
                          () -> {
                            service.create(
                                1L, create("2026-09", null, 200, UUID.randomUUID()).command(), 42L);
                            order(
                                1,
                                "2026-09",
                                OrderAcquisition.UNSET,
                                OrderStatus.COMPLETED,
                                false,
                                0);
                          })
                      .get(5, TimeUnit.SECONDS);
                }
              }
              return rows;
            })
        .when(context.getBean(AdvertisingRecords.class))
        .all(eq(1L), eq("2026-09"), anyInt());
    var compare = context.getBean(AdvertisingOrderCostService.class);
    var first = compare.view(1L, "2026-09");
    assertThat(first.monthVersion()).isEqualTo(1);
    assertThat(first.report().recordedSalesAmount()).isEqualTo(100);
    assertThat(first.report().validCompletedOrderCount()).isEqualTo(1);
    reset(context.getBean(AdvertisingRecords.class));
    var second = compare.view(1L, "2026-09");
    assertThat(second.monthVersion()).isEqualTo(2);
    assertThat(second.report().recordedSalesAmount()).isEqualTo(300);
    assertThat(second.report().validCompletedOrderCount()).isEqualTo(2);
    context.getBean(AppProperties.class).getAdvertisingCost().setMaxOrders(1);
    assertThatThrownBy(() -> compare.view(1L, "2026-09"))
        .isInstanceOf(ServiceUnavailableException.class);
    jdbc.execute("delete from t_advertising_costs");
    assertThatThrownBy(() -> compare.view(1L, "2026-09"))
        .isInstanceOf(ServiceUnavailableException.class);
    context.getBean(AppProperties.class).getAdvertisingCost().setMaxOrders(20000);
    assertThat(compare.view(1L, "2026-09").report().validCompletedOrderCount()).isEqualTo(2);
    assertThatThrownBy(() -> compare.view(null, "2026-09")).isInstanceOf(RuntimeException.class);
  }

  @Configuration
  @EnableTransactionManagement
  @EnableJpaRepositories(
      basePackageClasses = {
        AdvertisingChangeRepository.class,
        MediumRepository.class,
        OperationReceiptRepository.class
      })
  @EnableMethodSecurity
  @Import({
    AdvertisingService.class,
    AdvertisingMediaComparison.class,
    AdvertisingOrderCostService.class,
    AdvertisingOrderReader.class,
    MediumLookup.class,
    OperationReceipts.class
  })
  static class Config {
    @Bean
    AdvertisingRecords records(EntityManager em) {
      return spy(new AdvertisingRecords(em));
    }

    @Bean
    DataSource dataSource() {
      return IntegrationTestDatabase.dataSource(AdvertisingIntegrationTest.class);
    }

    @Bean
    LocalContainerEntityManagerFactoryBean entityManagerFactory(
        DataSource source, ConfigurableListableBeanFactory beans) {
      var f = new LocalContainerEntityManagerFactoryBean();
      f.setDataSource(source);
      f.setPackagesToScan(
          "com.kizuna.advertising.domain",
          "com.kizuna.order.domain",
          "com.kizuna.medium.domain",
          "com.kizuna.receipt.domain");
      f.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
      f.setJpaPropertyMap(
          Map.of(
              "hibernate.hbm2ddl.auto",
              "create-drop",
              "hibernate.resource.beans.container",
              new SpringBeanContainer(beans),
              "hibernate.physical_naming_strategy",
              "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl"));
      return f;
    }

    @Bean
    @Primary
    EntityManager entityManager(EntityManagerFactory f) {
      return SharedEntityManagerCreator.createSharedEntityManager(f);
    }

    @Bean
    PlatformTransactionManager transactionManager(EntityManagerFactory f) {
      return new JpaTransactionManager(f);
    }

    @Bean
    AppProperties appProperties() {
      return new AppProperties();
    }

    @Bean
    BusinessAudit audit() {
      return mock(BusinessAudit.class);
    }

    @Bean
    Clock clock() {
      return Clock.systemUTC();
    }

    @Bean
    ObjectMapper mapper() {
      return JsonMapper.builder().build();
    }
  }
}
