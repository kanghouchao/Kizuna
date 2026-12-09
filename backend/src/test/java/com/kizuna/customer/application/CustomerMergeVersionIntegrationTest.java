package com.kizuna.customer.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kizuna.audit.recording.AuditActor;
import com.kizuna.customer.api.dto.CustomerUpdateRequest;
import com.kizuna.customer.application.CustomerCommands.MergeExecution;
import com.kizuna.customer.application.CustomerCommands.MergeSelection;
import com.kizuna.customer.domain.CustomerCandidateRepository;
import com.kizuna.customer.domain.CustomerContactRepository;
import com.kizuna.customer.domain.CustomerListRepository;
import com.kizuna.customer.domain.CustomerMemberLinkRepository;
import com.kizuna.customer.domain.CustomerMergeRepository;
import com.kizuna.customer.domain.CustomerRepository;
import com.kizuna.member.application.MemberLookupService;
import com.kizuna.point.application.PointLedgerService;
import com.kizuna.shared.config.AppProperties;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.IntegrationTestDatabase;
import com.kizuna.store.StoreShortNames;
import com.kizuna.user.application.ActorIdentityService;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.domain.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.context.annotation.Primary;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.hibernate.SpringBeanContainer;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import tools.jackson.databind.ObjectMapper;

/** 統合は墓標の行の版を進める。統合の前に読んだ画面の更新・削除は 412 で止まり、取り直した版では統合済みの 409 になる。 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CustomerMergeVersionIntegrationTest {
  private AnnotationConfigApplicationContext context;
  private JdbcTemplate jdbc;
  private CustomerService customers;
  private CustomerMergeService merges;
  private long storeId;
  private long actorId;

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    customers = context.getBean(CustomerService.class);
    merges = context.getBean(CustomerMergeService.class);
    actorId =
        jdbc.queryForObject(
            "insert into t_users(email,display_name,user_type) values (?,'統合担当','STAFF') returning id",
            Long.class,
            UUID.randomUUID() + "@example.test");
    when(context.getBean(ActorIdentityService.class).requireActor(anyLong()))
        .thenReturn(new AuditActor(actorId, "STAFF", "統合担当"));
    storeId =
        jdbc.queryForObject(
            "insert into t_stores(name,short_name,domain) values ('検証店舗',?,?) returning id",
            Long.class,
            StoreShortNames.next(),
            UUID.randomUUID() + ".example.test");
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @Test
  void mergeAdvancesTheTombstoneVersionSoAnEarlierScreenGetsPreconditionFailedThenMerged() {
    String surviving = customer();
    String merged = customer();
    long seen = customers.get(storeId, merged).customer().getVersion();
    var selection = new MergeSelection(merged, null, null);
    merges.merge(
        storeId,
        surviving,
        new MergeExecution(
            selection, merges.preview(storeId, surviving, selection).previewToken(), "同一人物"),
        actorId);

    long current = version(merged);
    assertThat(current).isEqualTo(seen + 1);
    var patch = new CustomerUpdateRequest();
    patch.setName("統合後の編集");
    assertThatThrownBy(() -> customers.update(storeId, merged, seen, patch.patch(), actorId))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(() -> customers.delete(storeId, merged, seen, actorId))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(() -> customers.update(storeId, merged, current, patch.patch(), actorId))
        .isInstanceOf(ConflictException.class)
        .hasMessage("統合済みの顧客です。統合先の顧客を編集してください");
    assertThatThrownBy(() -> customers.delete(storeId, merged, current, actorId))
        .isInstanceOf(ConflictException.class)
        .hasMessage("統合済みの顧客です。統合先の顧客を編集してください");
  }

  private String customer() {
    String id = UUID.randomUUID().toString();
    jdbc.update("insert into t_customers(id,store_id,name) values (?,?,'検証顧客')", id, storeId);
    return id;
  }

  private long version(String id) {
    return jdbc.queryForObject("select version from t_customers where id = ?", Long.class, id);
  }

  @Configuration
  @EnableTransactionManagement
  @EnableJpaRepositories(basePackageClasses = CustomerRepository.class)
  @Import({
    CustomerMergeService.class,
    MergePreparation.class,
    MergeConfirmation.class,
    CustomerContactService.class
  })
  static class Config {
    @Bean
    DataSource dataSource() {
      return IntegrationTestDatabase.dataSource(CustomerMergeVersionIntegrationTest.class);
    }

    @Bean
    SpringLiquibase liquibase(DataSource source) {
      var migration = new SpringLiquibase();
      migration.setDataSource(source);
      migration.setChangeLog("classpath:db/changelog/db.changelog-master.yaml");
      migration.setContexts("production");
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
    @Primary
    EntityManager entityManager(EntityManagerFactory factory) {
      return SharedEntityManagerCreator.createSharedEntityManager(factory);
    }

    @Bean
    PlatformTransactionManager transactionManager(EntityManagerFactory factory) {
      return new JpaTransactionManager(factory);
    }

    @Bean
    ObjectMapper objectMapper() {
      return new ObjectMapper();
    }

    @Bean
    AppProperties appProperties() {
      var properties = new AppProperties();
      properties.getJwt().setSecret(UUID.randomUUID() + "-" + UUID.randomUUID());
      return properties;
    }

    @Bean
    BusinessAudit businessAudit() {
      return mock(BusinessAudit.class);
    }

    @Bean
    ActorIdentityService actorIdentityService() {
      return mock(ActorIdentityService.class);
    }

    @Bean
    UserRepository userRepository() {
      return mock(UserRepository.class);
    }

    @Bean
    PointLedgerService pointLedgerService() {
      return mock(PointLedgerService.class);
    }

    @Bean
    MemberLookupService memberLookupService() {
      return mock(MemberLookupService.class);
    }

    @Bean
    CustomerService customerService(
        CustomerRepository repository,
        CustomerContactService contacts,
        CustomerContactRepository contactRepository,
        CustomerMemberLinkRepository links,
        CustomerMergeRepository mergeRepository,
        BusinessAudit audit) {
      return new CustomerService(
          repository,
          mock(CustomerListRepository.class),
          mock(CustomerCandidateRepository.class),
          contacts,
          contactRepository,
          links,
          mergeRepository,
          audit);
    }
  }
}
