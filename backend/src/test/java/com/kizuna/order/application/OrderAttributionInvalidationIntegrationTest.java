package com.kizuna.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

import com.kizuna.audit.domain.AuditEventRepository;
import com.kizuna.audit.recording.AuditWriter;
import com.kizuna.order.domain.OrderRepository;
import com.kizuna.order.infrastructure.ReceiptTokenGenerator;
import com.kizuna.shared.exception.CommonExceptionHandler;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.IntegrationTestDatabase;
import com.kizuna.shared.persistence.RowLockProbe;
import com.kizuna.store.StoreShortNames;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.domain.UserRepository;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.hibernate.SpringBeanContainer;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** 実 PostgreSQL で、同じ帰属記録への無効化が重なったときに二つ目が受注行で待ち、順に実行したときと同じ答えになることを確かめる。 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrderAttributionInvalidationIntegrationTest {
  private static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");
  private AnnotationConfigApplicationContext context;
  private JdbcTemplate jdbc;
  private TransactionTemplate tx;
  private OrderAttributionService service;

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    jdbc = context.getBean(JdbcTemplate.class);
    tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    service = context.getBean(OrderAttributionService.class);
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @Test
  void overlappingSecondInvalidationWaitsOnTheOrderAndIsRejectedAsAlreadyInvalidated()
      throws Exception {
    long store = store();
    String order = order(store);
    long attribution = attribution(order);
    long first = staff();
    long second = staff();
    var probe = new RowLockProbe(jdbc, tx);
    var invalidated = new CountDownLatch(1);
    var commit = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(2);
    String blocked;
    Throwable rejection;
    try {
      // 一つ目の無効化を、確定の手前で握ったままにする。
      var winning =
          pool.submit(
              () ->
                  tx.executeWithoutResult(
                      status -> {
                        service.invalidate(store, order, attribution, "一つ目の理由", first);
                        invalidated.countDown();
                        await(commit);
                      }));
      assertThat(invalidated.await(10, TimeUnit.SECONDS)).isTrue();
      var losing =
          pool.submit(() -> service.invalidate(store, order, attribution, "二つ目の理由", second));
      try {
        blocked = probe.awaitBlockedStatement();
      } finally {
        commit.countDown();
      }
      winning.get(10, TimeUnit.SECONDS);
      rejection = catchThrowable(() -> losing.get(10, TimeUnit.SECONDS));
    } finally {
      commit.countDown();
      pool.shutdownNow();
    }

    assertThat(rejection).isInstanceOf(ExecutionException.class);
    assertThat(rejection.getCause())
        .as("順に実行したときと同じく「帰属していない」で撥ねる")
        .isInstanceOf(ServiceException.class);
    assertThat(
            new CommonExceptionHandler()
                .handle((ServiceException) rejection.getCause())
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    // pg_stat_activity は長い文を途中で切るので、受注を引く文の表名までは届かない。待つ select は
    // ロック付きの読みだけで、帰属記録の版の照合で待つなら短い update がそのまま見える。
    assertThat(blocked)
        .as("二つ目は帰属記録の更新ではなく、受注を押さえる読みで待つ")
        .startsWith("select")
        .doesNotContain("t_order_attributions");
    assertThat(
            jdbc.queryForMap(
                "select status, invalidated_reason, invalidated_by, version from t_order_attributions where id=?",
                attribution))
        .containsEntry("status", "INVALIDATED")
        .containsEntry("invalidated_reason", "一つ目の理由")
        .containsEntry("invalidated_by", first)
        .containsEntry("version", 1L);
    assertThat(
            jdbc.queryForList(
                "select actor_id from t_audit_events where action='ORDER_ATTRIBUTION_INVALIDATED' and target_id=?",
                Long.class,
                String.valueOf(attribution)))
        .containsExactly(first);
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("待ち合わせが時間切れです");
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new AssertionError(ex);
    }
  }

  private long store() {
    return jdbc.queryForObject(
        "insert into t_stores(name,short_name,domain) values ('検証店舗',?,?) returning id",
        Long.class,
        StoreShortNames.next(),
        UUID.randomUUID() + ".invalid");
  }

  private long staff() {
    return jdbc.queryForObject(
        "insert into t_users(email,password,display_name,user_type) values (?,?,'検証職員','STAFF') returning id",
        Long.class,
        UUID.randomUUID() + "@example.test",
        UUID.randomUUID().toString());
  }

  private String order(long storeId) {
    String order = UUID.randomUUID().toString();
    String course = UUID.randomUUID().toString();
    String revision = UUID.randomUUID().toString();
    jdbc.update(
        "insert into t_services(id,store_id,kind,name,duration_minutes,price,remuneration,revision_number) values (?,?,'COURSE','検証コース',60,100,0,1)",
        course,
        storeId);
    jdbc.update(
        "insert into t_service_revisions(id,store_id,service_id,revision_number,operation,actor_id,occurred_at,after_kind,after_name,after_duration_minutes,after_price,after_remuneration) values (?,?,?,1,'CREATED',?,current_timestamp,'COURSE','検証コース',60,100,0)",
        revision,
        storeId,
        course,
        staff());
    jdbc.update(
        "insert into t_orders(id,store_id,business_date,course_name,course_minutes,course_service_id,course_revision_id,course_revision_number,course_price,course_remuneration,course_adoption_basis,course_adopted_at) values (?,?,?,'検証コース',60,?,?,1,100,0,'CURRENT_SETTING',current_timestamp)",
        order,
        storeId,
        LocalDate.now(ZONE),
        course,
        revision);
    return order;
  }

  private long attribution(String orderId) {
    String code = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    long user =
        jdbc.queryForObject(
            "insert into t_users(display_name,user_type,email,password) values ('検証会員','MEMBER',?,?) returning id",
            Long.class,
            UUID.randomUUID() + "@example.test",
            UUID.randomUUID().toString());
    long member =
        jdbc.queryForObject(
            "insert into t_members(member_code,user_id) values (?,?) returning id",
            Long.class,
            code,
            user);
    return jdbc.queryForObject(
        "insert into t_order_attributions(order_id,member_id,member_code,source,attributed_at,status) values (?,?,?,'COMPLETION',current_timestamp,'ACTIVE') returning id",
        Long.class,
        orderId,
        member,
        code);
  }

  @Configuration
  @EnableTransactionManagement
  @EnableJpaRepositories(
      basePackageClasses = {
        OrderRepository.class,
        UserRepository.class,
        AuditEventRepository.class
      })
  @Import({OrderAttributionService.class, BusinessAudit.class, AuditWriter.class})
  static class Config {
    @Bean
    DataSource dataSource() {
      return IntegrationTestDatabase.dataSource(OrderAttributionInvalidationIntegrationTest.class);
    }

    @Bean
    SpringLiquibase liquibase(DataSource source) {
      var migration = new SpringLiquibase();
      migration.setDataSource(source);
      migration.setChangeLog("classpath:db/changelog/db.changelog-master.yaml");
      return migration;
    }

    @Bean
    @DependsOn("liquibase")
    LocalContainerEntityManagerFactoryBean entityManagerFactory(
        DataSource source, ConfigurableListableBeanFactory beans) {
      var factory = new LocalContainerEntityManagerFactoryBean();
      factory.setDataSource(source);
      factory.setPackagesToScan("com.kizuna");
      factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
      factory.setJpaPropertyMap(
          Map.of(
              "hibernate.resource.beans.container",
              new SpringBeanContainer(beans),
              "hibernate.hbm2ddl.auto",
              "validate",
              "hibernate.physical_naming_strategy",
              "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl"));
      return factory;
    }

    @Bean
    PlatformTransactionManager transactionManager(EntityManagerFactory factory) {
      return new JpaTransactionManager(factory);
    }

    @Bean
    JdbcTemplate jdbc(DataSource source) {
      return new JdbcTemplate(source);
    }

    @Bean
    Clock clock() {
      return Clock.system(ZONE);
    }

    @Bean
    ReceiptTokenGenerator receiptTokenGenerator() {
      return mock(ReceiptTokenGenerator.class);
    }
  }
}
