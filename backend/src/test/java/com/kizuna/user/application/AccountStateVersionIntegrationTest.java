package com.kizuna.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.IntegrationTestDatabase;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.store.StoreShortNames;
import com.kizuna.user.domain.UserCredentialsChanged;
import com.kizuna.user.domain.UserRepository;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.hibernate.SpringBeanContainer;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/** 実 PostgreSQL で、停止・再開が If-Match の版を照合し、読み直した版での再送は受理されることを確かめる。 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccountStateVersionIntegrationTest {
  private AnnotationConfigApplicationContext context;
  private JdbcTemplate jdbc;
  private AdminStaffService staff;
  private ServiceIdentityService identities;
  private StoreScopeHolder scopes;
  private List<UserCredentialsChanged> events;
  private long store;
  private long plainRole;
  private long actor;

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    staff = context.getBean(AdminStaffService.class);
    identities = context.getBean(ServiceIdentityService.class);
    scopes = context.getBean(StoreScopeHolder.class);
    events = context.getBean(Events.class).received;
    store =
        jdbc.queryForObject(
            "insert into t_stores(name,short_name,domain) values ('検証店',?,?) returning id",
            Long.class,
            StoreShortNames.next(),
            UUID.randomUUID() + ".example.test");
    long adminRole = role();
    jdbc.update(
        "insert into t_role_permissions(role_id,permission_id)"
            + " select ?, id from t_permissions where code = 'ROLE_MANAGE'",
        adminRole);
    plainRole = role();
    actor = staff(adminRole);
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @Test
  @DisplayName("従業員の停止・再開は古い版を 412 で拒み、読み直した版の再送は受理して失効を発行し直す")
  void staffSuspensionAndResumptionCompareTheVersion() {
    long target = staff(plainRole);
    scopes.install(() -> new StoreScope(Set.of(store)));
    try {
      staff.suspend(target, 0L, actor);
      assertThat(version(target)).isEqualTo(1L);
      assertThatThrownBy(() -> staff.suspend(target, 0L, actor))
          .isInstanceOf(PreconditionFailedException.class);

      staff.suspend(target, 1L, actor);
      assertThat(version(target)).isEqualTo(1L);
      assertThat(events.stream().filter(event -> event.userId() == target).count())
          .as("停止済みへの再送でも失効を発行し直す")
          .isEqualTo(2L);

      staff.resume(target, 1L, actor);
      assertThat(version(target)).isEqualTo(2L);
      assertThatThrownBy(() -> staff.resume(target, 1L, actor))
          .isInstanceOf(PreconditionFailedException.class);
      staff.resume(target, 2L, actor);
      assertThat(version(target)).isEqualTo(2L);
    } finally {
      scopes.clear();
    }
  }

  @Test
  @DisplayName("サービスIDの停止・再開は古い版を 412 で拒み、読み直した版の再送は 204 相当で何も書かない")
  void serviceIdentitySuspensionAndResumptionCompareTheVersion() {
    long target =
        jdbc.queryForObject(
            "insert into t_users(display_name,user_type) values (?,'SERVICE') returning id",
            Long.class,
            "検証バッチ-" + UUID.randomUUID());

    identities.suspend(actor, target, 0L);
    assertThat(version(target)).isEqualTo(1L);
    assertThatThrownBy(() -> identities.suspend(actor, target, 0L))
        .isInstanceOf(PreconditionFailedException.class);
    identities.suspend(actor, target, 1L);
    assertThat(version(target)).isEqualTo(1L);

    identities.resume(actor, target, 1L);
    assertThat(version(target)).isEqualTo(2L);
    assertThatThrownBy(() -> identities.resume(actor, target, 1L))
        .isInstanceOf(PreconditionFailedException.class);
    identities.resume(actor, target, 2L);
    assertThat(version(target)).isEqualTo(2L);
  }

  private long version(long user) {
    return jdbc.queryForObject("select version from t_users where id = ?", Long.class, user);
  }

  private long role() {
    return jdbc.queryForObject(
        "insert into t_roles(name,is_system) values (?,false) returning id",
        Long.class,
        UUID.randomUUID().toString());
  }

  private long staff(long role) {
    long id =
        jdbc.queryForObject(
            "insert into t_users(email,password,display_name,user_type) values (?,'x','検証職員','STAFF') returning id",
            Long.class,
            UUID.randomUUID() + "@state.test");
    jdbc.update("insert into t_user_roles(user_id,role_id) values (?,?)", id, role);
    jdbc.update("insert into t_user_stores(user_id,store_id) values (?,?)", id, store);
    return id;
  }

  static class Events {
    final List<UserCredentialsChanged> received = new CopyOnWriteArrayList<>();

    @EventListener
    void on(UserCredentialsChanged event) {
      received.add(event);
    }
  }

  @Configuration
  @EnableTransactionManagement
  @EnableJpaRepositories(basePackageClasses = UserRepository.class)
  @Import({
    AdminStaffService.class,
    ServiceIdentityService.class,
    RoleManageHolderGuard.class,
    CredentialOperations.class,
    StoreScopeHolder.class
  })
  static class Config {
    @Bean
    DataSource dataSource() {
      return IntegrationTestDatabase.dataSource(AccountStateVersionIntegrationTest.class);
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
    PlatformTransactionManager transactionManager(EntityManagerFactory factory) {
      return new JpaTransactionManager(factory);
    }

    @Bean
    BusinessAudit businessAudit() {
      return mock(BusinessAudit.class);
    }

    @Bean
    PasswordEncoder passwordEncoder() {
      return new BCryptPasswordEncoder();
    }

    @Bean
    Events events() {
      return new Events();
    }
  }
}
