package com.kizuna.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.Mockito.mock;

import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.LiquibaseSchemaJpaConfig;
import com.kizuna.shared.persistence.RowLockProbe;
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
 * 実 PostgreSQL（本番の changelog）で、サービス ID の表示名が一意で、重複が逐次でも同時でも display_name 欄の重複になることを確かめる。
 *
 * <p>一意なのはサービス ID の行の間だけで、人のアカウントの表示名とは衝突しない。
 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ServiceIdentityNameIntegrationTest {
  private static final String DUPLICATE = "この用途名は既に使われています";

  private AnnotationConfigApplicationContext context;
  private JdbcTemplate jdbc;
  private TransactionTemplate transactions;
  private RowLockProbe locks;
  private ServiceIdentityService identities;
  private long roleId;

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    locks = new RowLockProbe(jdbc, transactions);
    identities = context.getBean(ServiceIdentityService.class);
    roleId =
        jdbc.queryForObject(
            "insert into t_roles(name,is_system) values (?,false) returning id",
            Long.class,
            "実行-" + UUID.randomUUID());
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @Test
  void aResentCreateLeavesOneServiceIdentity() {
    String name = "再送-" + UUID.randomUUID();
    identities.create(1L, create(name));

    Throwable resent = catchThrowable(() -> identities.create(1L, create(name)));

    assertDuplicateDisplayName(resent);
    assertThat(count(name)).isOne();
  }

  @Test
  void surroundingWhitespaceDoesNotMakeADifferentName() {
    String name = "空白-" + UUID.randomUUID();
    identities.create(1L, create(name));

    Throwable padded =
        catchThrowable(() -> identities.create(1L, create("\u3000" + name + " \u00A0")));

    assertDuplicateDisplayName(padded);
    assertThat(count(name)).isOne();
  }

  @Test
  void aStaffAccountWithTheSameDisplayNameDoesNotBlockTheServiceIdentity() {
    String name = "同名-" + UUID.randomUUID();
    jdbc.update(
        "insert into t_users(display_name,user_type,email,password) values (?,'STAFF',?,'x')",
        name,
        UUID.randomUUID() + "@example.test");

    identities.create(1L, create(name));

    assertThat(count(name)).isOne();
  }

  @Test
  void theLoserOfAConcurrentSameNameCreateIsADuplicateOfTheDisplayNameField() throws Exception {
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
                            "insert into t_users(display_name,user_type) values (?,'SERVICE')",
                            name);
                        inserted.countDown();
                        await(release);
                      }));
      await(inserted);
      var loser = pool.submit(() -> identities.create(1L, create(name)));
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

    assertDuplicateDisplayName(lost);
    assertThat(count(name)).isOne();
  }

  private static void assertDuplicateDisplayName(Throwable thrown) {
    assertThat(thrown)
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("display_name", DUPLICATE)));
  }

  private ServiceIdentityCommand.Create create(String name) {
    return new ServiceIdentityCommand.Create(name, Set.of(roleId), Set.of());
  }

  private long count(String name) {
    return jdbc.queryForObject(
        "select count(*) from t_users where display_name = ? and user_type = 'SERVICE'",
        Long.class,
        name);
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
  @Import({ServiceIdentityService.class, CredentialOperations.class, RoleManageHolderGuard.class})
  static class Config extends LiquibaseSchemaJpaConfig {
    @Override
    protected Class<?> owner() {
      return ServiceIdentityNameIntegrationTest.class;
    }

    @Bean
    BusinessAudit businessAudit() {
      return mock(BusinessAudit.class);
    }
  }
}
