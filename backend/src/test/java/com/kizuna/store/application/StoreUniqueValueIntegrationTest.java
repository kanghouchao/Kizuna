package com.kizuna.store.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.Mockito.mock;

import com.kizuna.point.application.PointLedgerService;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.LiquibaseSchemaJpaConfig;
import com.kizuna.shared.persistence.RowLockProbe;
import com.kizuna.store.StoreShortNames;
import com.kizuna.store.domain.AttendanceRecordCheck;
import com.kizuna.store.domain.CompletedOrderCheck;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.storeprofile.domain.StoreProfileRepository;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.application.CreatedStoreGrant;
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
 * 実 PostgreSQL（本番の changelog）で、店舗の登録が並行する登録に一意制約で負けたとき、逐次の検査と同じ欄の重複を返すことを確かめる。
 *
 * <p>勝者の INSERT を未確定のまま保ち、敗者の逐次の検査を素通りさせて一意索引の待ちに入れてから確定させる。
 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StoreUniqueValueIntegrationTest {
  private AnnotationConfigApplicationContext context;
  private JdbcTemplate jdbc;
  private TransactionTemplate transactions;
  private RowLockProbe locks;
  private StoreRegistryService stores;

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    locks = new RowLockProbe(jdbc, transactions);
    stores = context.getBean(StoreRegistryService.class);
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @Test
  void theLoserOfAConcurrentSameDomainCreateIsADuplicateOfTheDomainField() throws Exception {
    String domain = UUID.randomUUID() + ".example.test";

    Throwable lost = loserAgainst(StoreShortNames.next(), domain, StoreShortNames.next(), domain);

    assertThat(lost)
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("domain", "このドメインは既に登録されています")));
  }

  @Test
  void theLoserOfAConcurrentSameShortNameCreateIsADuplicateOfTheShortNameField() throws Exception {
    String shortName = StoreShortNames.next();

    Throwable lost =
        loserAgainst(
            shortName,
            UUID.randomUUID() + ".example.test",
            shortName,
            UUID.randomUUID() + ".example.test");

    assertThat(lost)
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("short_name", "この略称は既に使われています")));
  }

  /** 勝者が未確定の行を持つ間に敗者の登録を一意索引の待ちに入れ、勝者の確定後に敗者が投げた例外を返す。 */
  private Throwable loserAgainst(
      String winnerShortName, String winnerDomain, String loserShortName, String loserDomain)
      throws Exception {
    var inserted = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(2);
    try {
      var winner =
          pool.submit(
              () ->
                  transactions.executeWithoutResult(
                      status -> {
                        jdbc.update(
                            "insert into t_stores(name,short_name,domain) values ('勝者',?,?)",
                            winnerShortName,
                            winnerDomain);
                        inserted.countDown();
                        await(release);
                      }));
      await(inserted);
      var loser =
          pool.submit(
              () -> stores.create(1L, new StoreCreateCommand("敗者", loserShortName, loserDomain)));
      try {
        locks.awaitBlockedStatement();
      } finally {
        release.countDown();
      }
      winner.get(10, TimeUnit.SECONDS);
      return catchThrowable(() -> loser.get(10, TimeUnit.SECONDS)).getCause();
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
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
  @EnableJpaRepositories(basePackageClasses = {StoreRepository.class, StoreProfileRepository.class})
  @Import(StoreRegistryService.class)
  static class Config extends LiquibaseSchemaJpaConfig {
    @Override
    protected Class<?> owner() {
      return StoreUniqueValueIntegrationTest.class;
    }

    @Bean
    CompletedOrderCheck completedOrders() {
      return storeId -> false;
    }

    @Bean
    AttendanceRecordCheck attendanceRecords() {
      return storeId -> false;
    }

    @Bean
    PointLedgerService pointLedger() {
      return mock(PointLedgerService.class);
    }

    /** 敗者は保存で止まり、作成者への授与と監査まで進まない。 */
    @Bean
    BusinessAudit businessAudit() {
      return mock(BusinessAudit.class);
    }

    @Bean
    CreatedStoreGrant createdStoreGrant() {
      return mock(CreatedStoreGrant.class);
    }
  }
}
