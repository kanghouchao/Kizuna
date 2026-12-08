package com.kizuna.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.Mockito.mock;

import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.LiquibaseSchemaJpaConfig;
import com.kizuna.shared.persistence.RowLockProbe;
import com.kizuna.user.domain.PermissionCode;
import com.kizuna.user.domain.UserRepository;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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

/**
 * 実 PostgreSQL（本番の changelog）で、ロールの作成が並行する作成に名前の一意制約で負けたとき、name 欄の重複を返すことを確かめる。
 *
 * <p>勝者の INSERT を未確定のまま保ち、敗者を一意索引の待ちに入れてから確定させる。
 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RoleNameIntegrationTest {
  private AnnotationConfigApplicationContext context;
  private JdbcTemplate jdbc;
  private TransactionTemplate transactions;
  private RowLockProbe locks;
  private RoleService roles;

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    locks = new RowLockProbe(jdbc, transactions);
    roles = context.getBean(RoleService.class);
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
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
                        jdbc.update("insert into t_roles(name,is_system) values (?,false)", name);
                        inserted.countDown();
                        await(release);
                      }));
      await(inserted);
      var loser =
          pool.submit(
              () ->
                  roles.create(
                      1L,
                      new RoleCommand.Create(name, Set.of(PermissionCode.ORDER_MANAGE.name()))));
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

    assertThat(lost)
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("name", "このロール名は既に使われています")));
    assertThat(jdbc.queryForObject("select count(*) from t_roles where name = ?", Long.class, name))
        .isOne();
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
  @EnableJpaRepositories(basePackageClasses = UserRepository.class)
  @Import({RoleService.class, CredentialOperations.class, RoleManageHolderGuard.class})
  static class Config extends LiquibaseSchemaJpaConfig {
    @Override
    protected Class<?> owner() {
      return RoleNameIntegrationTest.class;
    }

    /** 敗者は保存で止まり、監査まで進まない。 */
    @Bean
    BusinessAudit businessAudit() {
      return mock(BusinessAudit.class);
    }
  }
}
