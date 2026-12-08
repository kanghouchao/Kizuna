package com.kizuna.point.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.Mockito.mock;

import com.kizuna.member.application.MemberLookupService;
import com.kizuna.member.domain.MemberRepository;
import com.kizuna.point.domain.BenefitRule;
import com.kizuna.point.domain.BenefitRuleDefinition;
import com.kizuna.point.domain.BenefitRuleRepeatPolicy;
import com.kizuna.point.domain.BenefitRuleRepository;
import com.kizuna.point.domain.BenefitRuleStoreScopeType;
import com.kizuna.point.domain.BenefitRuleType;
import com.kizuna.point.domain.PointEntryRepository;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.LiquibaseSchemaJpaConfig;
import com.kizuna.shared.persistence.RowLockProbe;
import com.kizuna.store.StoreShortNames;
import com.kizuna.user.application.BusinessAudit;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** 実 PostgreSQL（本番の changelog）で、有効な特典規則の名前が一意で、重複が逐次でも同時でも name 欄の重複になることを確かめる。 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BenefitRuleNameIntegrationTest {
  private static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");
  private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);
  private static final String DUPLICATE = "この規則名は有効な特典規則で既に使われています";

  private AnnotationConfigApplicationContext context;
  private JdbcTemplate jdbc;
  private TransactionTemplate transactions;
  private RowLockProbe locks;
  private BenefitRuleService rules;

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    locks = new RowLockProbe(jdbc, transactions);
    rules = context.getBean(BenefitRuleService.class);
  }

  /** 付与は有効な規則をすべて回すので、他のテストが残した規則を消してから数える。 */
  @BeforeEach
  void clear() {
    jdbc.update("delete from t_point_entries");
    jdbc.update("delete from t_benefit_rules");
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @Test
  void aResentCreateLeavesOneRuleAndTheVisitGrantsOnce() {
    String name = "再送-" + UUID.randomUUID();
    rules.create(BenefitRuleType.VISIT, visit(name), 1L);

    Throwable resent = catchThrowable(() -> rules.create(BenefitRuleType.VISIT, visit(name), 1L));

    assertDuplicateName(resent);
    assertThat(count(name)).isOne();
    long member = member();
    Order order = order();
    long granted =
        transactions.execute(
            status ->
                context
                    .getBean(BenefitGrantService.class)
                    .grantVisitBenefits(member, order.id(), order.storeId(), TODAY, null));
    assertThat(granted).isEqualTo(100);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from t_point_entries where member_id = ?", Long.class, member))
        .isOne();
  }

  @Test
  void aDeactivatedRuleFreesItsName() {
    String name = "停止-" + UUID.randomUUID();
    BenefitRule retired = rules.create(BenefitRuleType.VISIT, visit(name), 1L);
    rules.deactivate(retired.getId(), retired.getVersion(), 1L);

    rules.create(BenefitRuleType.VISIT, visit(name), 1L);

    assertThat(count(name)).isEqualTo(2);
  }

  @Test
  void renamingOntoAnotherActiveRuleIsADuplicateOfTheNameField() {
    String taken = "改名先-" + UUID.randomUUID();
    rules.create(BenefitRuleType.VISIT, visit(taken), 1L);
    BenefitRule other = rules.create(BenefitRuleType.VISIT, visit("改名元-" + UUID.randomUUID()), 1L);

    Throwable renamed =
        catchThrowable(() -> rules.update(other.getId(), other.getVersion(), visit(taken), 1L));

    assertDuplicateName(renamed);
    assertThat(count(taken)).isOne();
  }

  @Test
  void theLoserOfAConcurrentSameNameCreateIsADuplicateOfTheNameField() throws Exception {
    String name = "同時-" + UUID.randomUUID();
    var inserted = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(2);
    Throwable lost;
    try {
      var winner =
          pool.submit(
              () ->
                  transactions.executeWithoutResult(
                      status -> {
                        jdbc.update(
                            "insert into t_benefit_rules(name,type,store_scope_type,repeat_policy,points) values (?,'VISIT','ALL_STORES','EVERY_TIME',100)",
                            name);
                        inserted.countDown();
                        await(release);
                      }));
      await(inserted);
      var loser = pool.submit(() -> rules.create(BenefitRuleType.VISIT, visit(name), 1L));
      try {
        locks.awaitBlockedStatement();
      } finally {
        release.countDown();
      }
      winner.get(10, TimeUnit.SECONDS);
      lost = catchThrowable(() -> loser.get(10, TimeUnit.SECONDS)).getCause();
    } finally {
      release.countDown();
      pool.shutdownNow();
    }

    assertDuplicateName(lost);
    assertThat(count(name)).isOne();
  }

  private static void assertDuplicateName(Throwable thrown) {
    assertThat(thrown)
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("name", DUPLICATE)));
  }

  private static BenefitRuleDefinition visit(String name) {
    return BenefitRuleDefinition.builder()
        .name(name)
        .storeScopeType(BenefitRuleStoreScopeType.ALL_STORES)
        .repeatPolicy(BenefitRuleRepeatPolicy.EVERY_TIME)
        .points(100)
        .build();
  }

  private long count(String name) {
    return jdbc.queryForObject(
        "select count(*) from t_benefit_rules where name = ?", Long.class, name);
  }

  private long member() {
    String key = UUID.randomUUID().toString();
    long user =
        jdbc.queryForObject(
            "insert into t_users(display_name,user_type,email,password) values ('検証会員','MEMBER',?,'x') returning id",
            Long.class,
            key + "@example.test");
    return jdbc.queryForObject(
        "insert into t_members(member_code,user_id) values (?,?) returning id",
        Long.class,
        key.substring(0, 20),
        user);
  }

  private record Order(String id, long storeId) {}

  private Order order() {
    long actor =
        jdbc.queryForObject(
            "insert into t_users(display_name,user_type,email,password) values ('検証担当','STAFF',?,'x') returning id",
            Long.class,
            UUID.randomUUID() + "@example.test");
    long store =
        jdbc.queryForObject(
            "insert into t_stores(name,short_name,domain) values ('検証店舗',?,?) returning id",
            Long.class,
            StoreShortNames.next(),
            UUID.randomUUID() + ".invalid");
    String order = UUID.randomUUID().toString();
    String course = UUID.randomUUID().toString();
    String revision = UUID.randomUUID().toString();
    jdbc.update(
        "insert into t_services(id,store_id,kind,name,duration_minutes,price,remuneration,revision_number) values (?,?,'COURSE','検証コース',60,100,0,1)",
        course,
        store);
    jdbc.update(
        "insert into t_service_revisions(id,store_id,service_id,revision_number,operation,actor_id,occurred_at,after_kind,after_name,after_duration_minutes,after_price,after_remuneration) values (?,?,?,1,'CREATED',?,current_timestamp,'COURSE','検証コース',60,100,0)",
        revision,
        store,
        course,
        actor);
    jdbc.update(
        "insert into t_orders(id,store_id,business_date,course_name,course_minutes,course_service_id,course_revision_id,course_revision_number,course_price,course_remuneration,course_adoption_basis,course_adopted_at) values (?,?,?,'検証コース',60,?,?,1,100,0,'CURRENT_SETTING',current_timestamp)",
        order,
        store,
        TODAY,
        course,
        revision);
    return new Order(order, store);
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("待機が時間切れ");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  @Configuration
  @EnableTransactionManagement
  @EnableJpaRepositories(
      basePackageClasses = {
        BenefitRuleRepository.class,
        PointEntryRepository.class,
        MemberRepository.class
      })
  @Import({BenefitRuleService.class, BenefitGrantService.class, MemberLookupService.class})
  static class Config extends LiquibaseSchemaJpaConfig {
    @Override
    protected Class<?> owner() {
      return BenefitRuleNameIntegrationTest.class;
    }

    @Bean
    BusinessAudit businessAudit() {
      return mock(BusinessAudit.class);
    }

    @Bean
    Clock clock() {
      return Clock.fixed(TODAY.atTime(12, 0).atZone(ZONE).toInstant(), ZONE);
    }
  }
}
