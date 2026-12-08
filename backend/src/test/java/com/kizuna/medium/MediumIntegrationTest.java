package com.kizuna.medium;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.kizuna.audit.domain.AuditEventRepository;
import com.kizuna.audit.recording.AuditWriter;
import com.kizuna.medium.api.MediumController;
import com.kizuna.medium.application.MediumService;
import com.kizuna.medium.domain.Medium;
import com.kizuna.medium.domain.MediumRepository;
import com.kizuna.medium.domain.MediumStatus;
import com.kizuna.medium.lookup.MediumLookup;
import com.kizuna.medium.lookup.MediumReference;
import com.kizuna.shared.exception.CommonExceptionHandler;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.IntegrationTestDatabase;
import com.kizuna.shared.persistence.RowLockProbe;
import com.kizuna.shared.storescope.CurrentStoreArgumentResolver;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.shared.web.JwtClaims;
import com.kizuna.shared.web.WebBindingConfig;
import com.kizuna.store.StoreShortNames;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.domain.UserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/** 実 PG（Liquibase の baseline）で、媒体の一意性・版・状態遷移・店舗隔離と業務監査、版の HTTP 応答を確かめる。 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MediumIntegrationTest {
  private static final String ACTOR = "medium@example.test";
  private static final String DUPLICATE_BODY =
      "{\"error\":\"同じ名前の媒体が既に登録されています\",\"details\":{\"name\":\"同じ名前の媒体が既に登録されています\"}}";
  private long actorId;
  private ConfigurableApplicationContext context;
  private JdbcTemplate jdbc;
  private MediumService media;
  private MockMvc mvc;
  private final JsonMapper json =
      JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

  @BeforeAll
  void connect() {
    context =
        new SpringApplicationBuilder(Config.class)
            .web(WebApplicationType.NONE)
            .properties(
                IntegrationTestDatabase.springDataSourceProperties(MediumIntegrationTest.class))
            .properties(
                Map.ofEntries(
                    Map.entry("spring.config.name", "medium-test"),
                    Map.entry(
                        "spring.liquibase.change-log",
                        "classpath:db/changelog/db.changelog-master.yaml"),
                    Map.entry("spring.jpa.hibernate.ddl-auto", "validate"),
                    Map.entry("spring.jpa.open-in-view", "false"),
                    Map.entry("logging.level.root", "WARN")))
            .run();
    jdbc = context.getBean(JdbcTemplate.class);
    media = context.getBean(MediumService.class);
    List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
    new WebBindingConfig(
            new PageableHandlerMethodArgumentResolver(),
            new CurrentStoreArgumentResolver(new StoreScopeHolder(), storeId -> true))
        .addArgumentResolvers(resolvers);
    mvc =
        MockMvcBuilders.standaloneSetup(context.getBean(MediumController.class))
            .setCustomArgumentResolvers(resolvers.toArray(HandlerMethodArgumentResolver[]::new))
            .setControllerAdvice(new CommonExceptionHandler())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(json))
            .build();
    actorId =
        jdbc.queryForObject(
            "insert into t_users(email,display_name,user_type) values (?,'媒体担当','STAFF') returning id",
            Long.class,
            ACTOR);
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @Test
  void createdMediumIsTrimmedListedActiveAndAudited() {
    long store = store();

    String id = media.create(store, actorId, "  シティヘブン ");

    assertThat(media.list(store, null))
        .singleElement()
        .returns(id, Medium::getId)
        .returns("シティヘブン", Medium::getName)
        .returns(MediumStatus.ACTIVE, Medium::getStatus)
        .returns(0L, Medium::getVersion);
    assertThat(audits(id)).containsExactly("MEDIUM_CREATED");
  }

  @Test
  void sameNameIsRejectedWithinTheStoreButNotAcrossStoresOrCaseAndWidth() {
    long store = store();
    long other = store();
    media.create(store, actorId, "ヘブン");

    assertThatThrownBy(() -> media.create(store, actorId, " ヘブン"))
        .isInstanceOf(ConflictException.class);
    media.create(store, actorId, "ﾍﾌﾞﾝ");
    media.create(other, actorId, "ヘブン");

    assertThat(media.list(store, null)).extracting(Medium::getName).hasSize(2);
  }

  @Test
  void overHttpASameNameOnCreateAndRenameIsAConflictNamingTheNameField() throws Exception {
    long store = store();
    media.create(store, actorId, "使用中");
    String id = media.create(store, actorId, "改名前");

    for (var response :
        List.of(
            respond(post("/media"), store, null, "{\"name\":\" 使用中 \"}"),
            respond(put("/media/" + id), store, "\"0\"", "{\"name\":\"使用中\"}"))) {
      assertThat(response.getStatus()).isEqualTo(409);
      assertThat(json.readTree(response.getContentAsString(StandardCharsets.UTF_8)))
          .isEqualTo(json.readTree(DUPLICATE_BODY));
    }
  }

  /**
   * 勝者の INSERT を未確定のまま保ち、敗者の逐次の検査を素通りさせて一意索引の待ちに入れる。勝者の確定後に一意制約で負けた敗者が、逐次の検査と同じ 409 と {@code
   * details} を返すことを確かめる。
   */
  @Test
  void overHttpTheLoserOfAConcurrentSameNameCreateGetsTheSameConflictThroughTheConstraint()
      throws Exception {
    long store = store();
    var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    var inserted = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(2);
    try {
      var winner =
          pool.submit(
              () ->
                  transactions.executeWithoutResult(
                      status -> {
                        media.create(store, actorId, "同時");
                        inserted.countDown();
                        await(release);
                      }));
      await(inserted);
      var loser = pool.submit(() -> respond(post("/media"), store, null, "{\"name\":\"同時\"}"));
      try {
        awaitLockWaiters(1);
      } finally {
        release.countDown();
      }
      winner.get(10, TimeUnit.SECONDS);
      var response = loser.get(10, TimeUnit.SECONDS);
      assertThat(response.getStatus()).isEqualTo(409);
      assertThat(json.readTree(response.getContentAsString(StandardCharsets.UTF_8)))
          .isEqualTo(json.readTree(DUPLICATE_BODY));
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
    assertThat(media.list(store, null)).singleElement().returns("同時", Medium::getName);
  }

  @Test
  void renameChecksNameAndVersionAndIsAudited() {
    long store = store();
    String id = media.create(store, actorId, "旧名");
    media.create(store, actorId, "使用中");

    assertThatThrownBy(() -> media.rename(store, actorId, id, "使用中", 0L))
        .isInstanceOf(ConflictException.class);
    assertThatThrownBy(() -> media.rename(store, actorId, id, "新名", 9L))
        .isInstanceOf(PreconditionFailedException.class);
    var renamed = media.rename(store, actorId, id, " 新名 ", 0L);

    assertThat(renamed).returns("新名", Medium::getName).returns(1L, Medium::getVersion);
    assertThat(audits(id)).containsExactly("MEDIUM_CREATED", "MEDIUM_RENAMED");
    assertThat(
            jdbc.queryForObject(
                "select after_values ->> 'redacted_fields_changed' from t_audit_events where target_id = ? and action = 'MEDIUM_RENAMED'",
                String.class,
                id))
        .isEqualTo("name");
    assertThat(
            jdbc.queryForList(
                "select before_values::text || after_values::text from t_audit_events where target_id = ?",
                String.class,
                id))
        .noneMatch(values -> values.contains("旧名") || values.contains("新名"));
  }

  @Test
  void stopAndResumeLeaveARowAlreadyInTheStateUntouchedRejectStaleVersionsAndAreAudited() {
    long store = store();
    String id = media.create(store, actorId, "停止対象");

    assertThat(media.resume(store, actorId, id, 0L))
        .returns(MediumStatus.ACTIVE, Medium::getStatus)
        .returns(0L, Medium::getVersion);
    assertThatThrownBy(() -> media.stop(store, actorId, id, 3L))
        .isInstanceOf(PreconditionFailedException.class);
    assertThat(media.stop(store, actorId, id, 0L)).returns(MediumStatus.STOPPED, Medium::getStatus);
    assertThat(media.stop(store, actorId, id, 1L))
        .returns(MediumStatus.STOPPED, Medium::getStatus)
        .returns(1L, Medium::getVersion);
    assertThatThrownBy(() -> media.stop(store, actorId, id, 0L))
        .isInstanceOf(PreconditionFailedException.class);
    assertThat(media.resume(store, actorId, id, 1L))
        .returns(MediumStatus.ACTIVE, Medium::getStatus)
        .returns(2L, Medium::getVersion);

    assertThat(audits(id)).containsExactly("MEDIUM_CREATED", "MEDIUM_STOPPED", "MEDIUM_RESUMED");
  }

  @Test
  void deleteChecksVersionRemovesTheRowAndIsAudited() {
    long store = store();
    String id = media.create(store, actorId, "誤登録");

    assertThatThrownBy(() -> media.delete(store, actorId, id, 5L))
        .isInstanceOf(PreconditionFailedException.class);
    media.delete(store, actorId, id, 0L);

    assertThat(media.list(store, null)).isEmpty();
    assertThat(audits(id)).containsExactly("MEDIUM_CREATED", "MEDIUM_DELETED");
  }

  @Test
  void otherStoresMediumIsNotFoundForEveryOperationAndNeverListed() {
    long store = store();
    long other = store();
    String foreign = media.create(other, actorId, "他店");

    assertThatThrownBy(() -> media.rename(store, actorId, foreign, "奪取", 0L))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> media.stop(store, actorId, foreign, 0L))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> media.resume(store, actorId, foreign, 0L))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> media.delete(store, actorId, foreign, 0L))
        .isInstanceOf(NotFoundException.class);
    assertThat(media.list(store, null)).isEmpty();
    assertThat(media.options(store)).isEmpty();
  }

  @Test
  void optionsListOnlyActiveMediaByNameAndListFiltersByStatus() {
    long store = store();
    String b = media.create(store, actorId, "B媒体");
    String a = media.create(store, actorId, "A媒体");
    String stopped = media.create(store, actorId, "C媒体");
    media.stop(store, actorId, stopped, 0L);

    assertThat(media.options(store))
        .extracting(Medium::getId, Medium::getName)
        .containsExactly(tuple(a, "A媒体"), tuple(b, "B媒体"));
    assertThat(media.list(store, null)).extracting(Medium::getId).containsExactly(a, b, stopped);
    assertThat(media.list(store, MediumStatus.STOPPED))
        .extracting(Medium::getId)
        .containsExactly(stopped);
  }

  @Test
  void overHttpAStaleIfMatchIsPreconditionFailedAndAMissingOneIsPreconditionRequired()
      throws Exception {
    long store = store();
    String id = media.create(store, actorId, "版の検査");

    assertThat(status(put("/media/" + id), store, "\"9\"", "{\"name\":\"新名\"}")).isEqualTo(412);
    assertThat(status(post("/media/" + id + "/stop"), store, "\"9\"", null)).isEqualTo(412);
    assertThat(status(post("/media/" + id + "/resume"), store, "\"9\"", null)).isEqualTo(412);
    assertThat(status(delete("/media/" + id), store, "\"9\"", null)).isEqualTo(412);
    assertThat(status(put("/media/" + id), store, null, "{\"name\":\"新名\"}")).isEqualTo(428);
    assertThat(status(post("/media/" + id + "/stop"), store, null, null)).isEqualTo(428);
    assertThat(status(post("/media/" + id + "/resume"), store, null, null)).isEqualTo(428);
    assertThat(status(delete("/media/" + id), store, null, null)).isEqualTo(428);

    assertThat(status(post("/media/" + id + "/stop"), store, "\"0\"", null)).isEqualTo(200);
    assertThat(status(post("/media/" + id + "/stop"), store, "\"1\"", null)).isEqualTo(200);
    assertThat(status(delete("/media/" + id), store, "\"1\"", null)).isEqualTo(204);
    assertThat(audits(id)).containsExactly("MEDIUM_CREATED", "MEDIUM_STOPPED", "MEDIUM_DELETED");
  }

  /**
   * 二つの改名が同じ版で照合を通り、行ロックで UPDATE を待たされる。先に書いた方が版を進めるので、後の方は flush の {@code @Version} 条件で負け、その負けが
   * HTTP の 412 として返ることを確かめる。
   */
  @Test
  void overHttpALostOptimisticLockAtFlushIsPreconditionFailed() throws Exception {
    long store = store();
    String id = media.create(store, actorId, "競合前");
    var probe =
        new RowLockProbe(
            jdbc, new TransactionTemplate(context.getBean(PlatformTransactionManager.class)));
    var release = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(3);
    try {
      var holder = probe.hold(pool, "t_media", id, release);
      var first =
          pool.submit(() -> respond(put("/media/" + id), store, "\"0\"", "{\"name\":\"甲\"}"));
      var second =
          pool.submit(() -> respond(put("/media/" + id), store, "\"0\"", "{\"name\":\"乙\"}"));
      try {
        awaitLockWaiters(2);
      } finally {
        release.countDown();
      }
      holder.get(10, TimeUnit.SECONDS);
      var responses = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
      assertThat(responses)
          .extracting(MockHttpServletResponse::getStatus)
          .containsExactlyInAnyOrder(200, 412);
      // 照合で負けた 412 は媒体の文言を返す。flush で負けたことを、共通の handler の文言で見分ける。
      var loser = responses.stream().filter(r -> r.getStatus() == 412).findFirst().orElseThrow();
      assertThat(loser.getContentAsString(StandardCharsets.UTF_8)).contains("他の操作と競合しました");
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
    assertThat(media.list(store, null))
        .singleElement()
        .returns(1L, Medium::getVersion)
        .extracting(Medium::getName)
        .isIn("甲", "乙");
    assertThat(audits(id)).containsExactly("MEDIUM_CREATED", "MEDIUM_RENAMED");
  }

  @Test
  void lookupGivesTheCurrentNameAndStateOnlyWithinTheStore() {
    long store = store();
    long other = store();
    String id = media.create(store, actorId, "参照前");
    media.rename(store, actorId, id, "参照後", 0L);
    media.stop(store, actorId, id, 1L);
    var lookup = context.getBean(MediumLookup.class);

    assertThat(lookup.find(store, id)).contains(new MediumReference(id, "参照後", false));
    assertThat(lookup.find(other, id)).isEmpty();
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("待機が時間切れ");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** handler は利用者 ID を検証済みの Bearer トークンから読むため、担当者をそのトークンとして要求に載せる。 */
  private int status(MockHttpServletRequestBuilder request, long store, String ifMatch, String body)
      throws Exception {
    return respond(request, store, ifMatch, body).getStatus();
  }

  private MockHttpServletResponse respond(
      MockHttpServletRequestBuilder request, long store, String ifMatch, String body)
      throws Exception {
    var jwt =
        Jwt.withTokenValue("token")
            .header("alg", "HS256")
            .subject(ACTOR)
            .claim(JwtClaims.USER_ID, actorId)
            .build();
    request.principal(new JwtAuthenticationToken(jwt, List.of())).header("X-Store-ID", store);
    if (ifMatch != null) request.header("If-Match", ifMatch);
    if (body != null) request.contentType("application/json").content(body);
    return mvc.perform(request).andReturn().getResponse();
  }

  private void awaitLockWaiters(int expected) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      if (jdbc.queryForObject(
              "select count(*) from pg_stat_activity where datname=current_database() and wait_event_type='Lock'",
              Long.class)
          >= expected) return;
      Thread.sleep(10);
    }
    throw new AssertionError("ロックで待機する要求が " + expected + " 件に達しませんでした");
  }

  private List<String> audits(String id) {
    return jdbc.queryForList(
        "select action from t_audit_events where target_type = 'MEDIUM' and target_id = ? order by id",
        String.class,
        id);
  }

  private long store() {
    return jdbc.queryForObject(
        "insert into t_stores(name,short_name,domain) values ('媒体検証',?,?) returning id",
        Long.class,
        StoreShortNames.next(),
        UUID.randomUUID() + ".example.test");
  }

  @Configuration
  @EnableAutoConfiguration
  @EntityScan("com.kizuna")
  @EnableJpaRepositories(
      basePackageClasses = {
        MediumRepository.class,
        AuditEventRepository.class,
        UserRepository.class
      })
  @Import({
    MediumService.class,
    MediumController.class,
    MediumLookup.class,
    BusinessAudit.class,
    AuditWriter.class
  })
  static class Config {
    @Bean
    Clock clock() {
      return Clock.systemUTC();
    }
  }
}
