package com.kizuna.cast.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kizuna.audit.domain.AuditEventRepository;
import com.kizuna.audit.recording.AuditWriter;
import com.kizuna.cast.domain.ApplicantReferenceCheck;
import com.kizuna.cast.domain.AttendanceReferenceCheck;
import com.kizuna.cast.domain.CastEnrollmentRepository;
import com.kizuna.cast.domain.CastFieldDefinition;
import com.kizuna.cast.domain.CastFieldDefinitionRepository;
import com.kizuna.cast.domain.CastProfilePatch;
import com.kizuna.cast.domain.CastPublicationStatus;
import com.kizuna.cast.domain.OrderReferenceCheck;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.IntegrationTestDatabase;
import com.kizuna.store.StoreShortNames;
import com.kizuna.store.domain.Store;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.domain.User;
import com.kizuna.user.domain.UserRepository;
import com.kizuna.user.domain.UserType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.support.PersistenceExceptionTranslationInterceptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.hibernate.SpringBeanContainer;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** 実PGの在籍・profile・履歴・監査を同じ取引で操作し、実版本と原子性を確認する。 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CastAuditIntegrationTest {
  private AnnotationConfigApplicationContext context;
  private JdbcTemplate jdbc;
  private CastService casts;
  private CastEnrollmentService lifecycle;
  private TransactionTemplate transactions;
  private Long storeId;
  private Long ordinaryId;
  private Long secondId;
  private static final String ORDINARY = "ordinary@example.test";
  private static final String SECOND = "second@example.test";

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    casts = context.getBean(CastService.class);
    lifecycle = context.getBean(CastEnrollmentService.class);
    transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    storeId =
        transactions.execute(
            status ->
                context
                    .getBean(StoreRepository.class)
                    .saveAndFlush(
                        new Store(
                            "検証店", StoreShortNames.next(), UUID.randomUUID() + ".example.test"))
                    .getId());
    ordinaryId = actor(ORDINARY);
    secondId = actor(SECOND);
    for (String table :
        List.of(
            "t_cast_profiles",
            "t_cast_enrollment_status_histories",
            "t_cast_enrollment_snapshots")) {
      jdbc.execute(
          "alter table "
              + table
              + " add constraint fk_test_"
              + table
              + " foreign key(enrollment_id) references t_cast_enrollments(id) on delete cascade");
    }
    jdbc.execute(
        "alter table t_cast_enrollments add constraint fk_test_enrollment_store foreign key(store_id) references t_stores(id)");
    jdbc.execute(
        "alter table t_audit_events add constraint fk_test_audit_actor foreign key(actor_id) references t_users(id)");
    transactions.executeWithoutResult(
        status -> {
          var definitions = context.getBean(CastFieldDefinitionRepository.class);
          var privateField =
              CastFieldDefinition.builder()
                  .key("private-key")
                  .label("秘密の内部項目")
                  .displayOrder(0)
                  .isPublic(false)
                  .build();
          privateField.setStoreId(storeId);
          definitions.save(privateField);
          var publicField =
              CastFieldDefinition.builder()
                  .key("public-key")
                  .label("秘密の公開項目")
                  .displayOrder(1)
                  .isPublic(true)
                  .build();
          publicField.setStoreId(storeId);
          definitions.save(publicField);
        });
  }

  private Long actor(String email) {
    return transactions.execute(
        status ->
            context
                .getBean(UserRepository.class)
                .saveAndFlush(
                    User.builder()
                        .email(email)
                        .password(UUID.randomUUID().toString())
                        .displayName("監査担当")
                        .userType(UserType.STAFF)
                        .enabled(true)
                        .roleIds(Set.of(1L))
                        .build())
                .getId());
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @Test
  void separateVersionsAndPrivateOnlyChangesMatchCommittedEntities() {
    String id = create();
    String profile = profileId(id);
    assertVersions(id, 0, 0);
    var request = command(null, Map.of("private-key", "秘密の内部値"));
    casts.update(storeId, id, version(id), request, ordinaryId);
    assertVersions(id, 1, 0);
    casts.update(storeId, id, version(id), request, ordinaryId);
    casts.update(storeId, id, version(id), command(null, null), ordinaryId);
    assertVersions(id, 1, 0);
    assertThat(auditCount(id, profile)).isEqualTo(2);
    casts.update(
        storeId,
        id,
        version(id),
        command("秘密の変更名", Map.of("private-key", "秘密の内部値", "public-key", "秘密の公開値")),
        ordinaryId);
    assertVersions(id, 2, 1);
    casts.changePublication(storeId, id, version(id), CastPublicationStatus.PUBLISHED, ordinaryId);
    casts.changePublication(storeId, id, version(id), CastPublicationStatus.PUBLISHED, ordinaryId);
    assertVersions(id, 3, 2);
    var events =
        jdbc.queryForList(
            "select action,before_values ->> 'enrollment_version' as old_e,after_values ->> 'enrollment_version' as new_e,before_values ->> 'profile_version' as old_p,after_values ->> 'profile_version' as new_p,after_values ->> 'redacted_fields_changed' as fields from t_audit_events where target_id=? order by id",
            id);
    assertThat(events).hasSize(3);
    assertThat(events.get(0)).containsEntry("new_e", "0").containsEntry("new_p", "0");
    assertThat(events.get(1))
        .containsEntry("old_e", "0")
        .containsEntry("new_e", "1")
        .containsEntry("old_p", "0")
        .containsEntry("new_p", "0")
        .containsEntry("fields", "internal_custom_fields");
    assertThat(events.get(2))
        .containsEntry("old_e", "1")
        .containsEntry("new_e", "2")
        .containsEntry("old_p", "0")
        .containsEntry("new_p", "1")
        .containsEntry("fields", "name,public_custom_fields");
    assertThat(
            jdbc.queryForMap(
                "select before_values ->> 'version' as old,after_values ->> 'version' as new,source_id from t_audit_events where target_id=?",
                profile))
        .containsEntry("old", "1")
        .containsEntry("new", "2")
        .containsEntry("source_id", id);
    assertThat(lifecycle.snapshots(storeId, id, PageRequest.of(0, 20)).getContent()).hasSize(1);
    assertThat(
            jdbc.queryForList(
                    "select before_values,after_values from t_audit_events where target_id in (?,?)",
                    id,
                    profile)
                .toString())
        .doesNotContain("秘密", "private-key", "public-key", ORDINARY);
  }

  private static CastUpdateCommand command(String name, Map<String, String> customFields) {
    return new CastUpdateCommand(
        new CastProfilePatch(name, null, null, null, null, null, null, null, null), customFields);
  }

  private String create() {
    return casts
        .create(
            storeId,
            new CastCreateCommand(
                "秘密の名前-" + UUID.randomUUID(),
                null,
                LocalDate.of(2026, 1, 1),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null),
            ordinaryId)
        .enrollment()
        .getId();
  }

  @Test
  void creationAuditFailureRollsBackEnrollmentProfileAndHistory() {
    var before = tableCounts();
    rejectAudit("CAST_ENROLLMENT_CREATED");
    try {
      assertThatThrownBy(this::create).isInstanceOf(DataIntegrityViolationException.class);
      assertThat(tableCounts()).isEqualTo(before);
    } finally {
      allowAudit();
    }
  }

  @Test
  void editAuditFailureRestoresBothEntitiesAndInternalSnapshot() {
    String id = create();
    var before = storedState(id);
    var counts = tableCounts();
    var request = command("秘密の更新名", Map.of("private-key", "内部更新値", "public-key", "公開更新値"));
    rejectAudit("CAST_ENROLLMENT_UPDATED");
    try {
      assertThatThrownBy(() -> casts.update(storeId, id, version(id), request, ordinaryId))
          .isInstanceOf(DataIntegrityViolationException.class);
      assertThat(storedState(id)).isEqualTo(before);
      assertThat(tableCounts()).isEqualTo(counts);
      assertThat(lifecycle.snapshots(storeId, id, PageRequest.of(0, 20)).getContent()).isEmpty();
    } finally {
      allowAudit();
    }
  }

  @Test
  void publicationAuditFailureRestoresStatusAndProfileVersion() {
    String id = create();
    var before = storedState(id);
    var counts = tableCounts();
    rejectAudit("CAST_PROFILE_PUBLICATION_CHANGED");
    try {
      assertThatThrownBy(
              () ->
                  casts.changePublication(
                      storeId, id, version(id), CastPublicationStatus.PUBLISHED, ordinaryId))
          .isInstanceOf(DataIntegrityViolationException.class);
      assertThat(storedState(id)).isEqualTo(before);
      assertThat(tableCounts()).isEqualTo(counts);
    } finally {
      allowAudit();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"SUSPENDED", "RESUMED", "WITHDRAWN"})
  void lifecycleAuditFailureRestoresEnrollmentAndHistory(String action) {
    String id = create();
    if (action.equals("RESUMED")) lifecycle.suspend(storeId, id, version(id), ordinaryId);
    var before = storedState(id);
    var counts = tableCounts();
    rejectAudit("CAST_ENROLLMENT_" + action);
    try {
      assertThatThrownBy(() -> transition(id, action, ordinaryId))
          .isInstanceOf(DataIntegrityViolationException.class);
      assertThat(storedState(id)).isEqualTo(before);
      assertThat(tableCounts()).isEqualTo(counts);
    } finally {
      allowAudit();
    }
  }

  @Test
  void outerRollbackRestoresBothEntitiesSnapshotsAndLifecycleHistory() {
    String id = create();
    var before = storedState(id);
    var counts = tableCounts();
    transactions.executeWithoutResult(
        status -> {
          var request =
              command("外側rollbackの秘密", Map.of("private-key", "戻す内部値", "public-key", "戻す公開値"));
          var updated = casts.update(storeId, id, version(id), request, ordinaryId);
          var published =
              casts.changePublication(
                  storeId,
                  id,
                  updated.enrollment().getVersion(),
                  CastPublicationStatus.PUBLISHED,
                  ordinaryId);
          lifecycle.suspend(storeId, id, published.version(), ordinaryId);
          status.setRollbackOnly();
        });
    assertThat(storedState(id)).isEqualTo(before);
    assertThat(tableCounts()).isEqualTo(counts);
  }

  private void transition(String id, String action, long actor) {
    switch (action) {
      case "SUSPENDED" -> lifecycle.suspend(storeId, id, version(id), actor);
      case "RESUMED" -> lifecycle.resume(storeId, id, version(id), actor);
      case "WITHDRAWN" -> lifecycle.withdraw(storeId, id, version(id), actor);
      default -> throw new IllegalArgumentException(action);
    }
  }

  @Test
  void secondActorChangesKeepActualActorsVersionsAndHistorySources() {
    String id = create();
    String profile = profileId(id);
    var request = command("別担当で変更する秘密名", null);
    casts.update(storeId, id, version(id), request, secondId);
    casts.changePublication(storeId, id, version(id), CastPublicationStatus.PUBLISHED, secondId);
    lifecycle.suspend(storeId, id, version(id), secondId);
    lifecycle.resume(storeId, id, version(id), secondId);
    lifecycle.withdraw(storeId, id, version(id), secondId);
    assertVersions(id, 5, 2);
    var actors =
        jdbc.queryForList(
            "select actor_id,actor_type,originating_store_id from t_audit_events where target_id in (?,?) order by id",
            id,
            profile);
    assertThat(actors).hasSize(6);
    assertThat(actors.getFirst()).containsEntry("actor_id", ordinaryId);
    for (var actor : actors.subList(1, actors.size())) {
      assertThat(actor)
          .containsEntry("actor_id", secondId)
          .containsEntry("actor_type", "STAFF")
          .containsEntry("originating_store_id", storeId);
    }
    var history =
        jdbc.queryForList(
            "select a.action,a.before_values ->> 'version' as old,a.after_values ->> 'version' as new,a.after_values ->> 'ended_at' as ended,a.source_type,h.enrollment_id,h.actor_id,h.new_status from t_audit_events a join t_cast_enrollment_status_histories h on h.id=a.source_id where a.target_id=? order by a.id",
            id);
    assertThat(history).hasSize(3);
    for (int i = 0; i < history.size(); i++) {
      assertThat(history.get(i))
          .containsEntry("old", Integer.toString(i + 2))
          .containsEntry("new", Integer.toString(i + 3))
          .containsEntry("enrollment_id", id)
          .containsEntry("source_type", "CAST_ENROLLMENT_STATUS_HISTORY")
          .containsEntry("actor_id", secondId);
    }
    assertThat(history)
        .extracting(row -> row.get("new_status"))
        .containsExactly("SUSPENDED", "ENROLLED", "WITHDRAWN");
    assertThat(history.getLast().get("ended")).isNotNull().isNotEqualTo("");
    assertThat(lifecycle.history(storeId, id, PageRequest.of(0, 20)).getContent()).hasSize(4);
    long withdrawn = version(id);
    assertThatThrownBy(() -> lifecycle.suspend(storeId, id, withdrawn, secondId))
        .isInstanceOf(ServiceException.class);
    assertThatThrownBy(() -> lifecycle.resume(storeId, id, withdrawn, secondId))
        .isInstanceOf(ServiceException.class);
    assertThatThrownBy(() -> lifecycle.withdraw(storeId, id, withdrawn, secondId))
        .isInstanceOf(ConflictException.class);
    assertThat(auditCount(id, profile)).isEqualTo(6);
  }

  @Test
  void concurrentSuspensionCommitsOneHistoryAndOneAudit() throws Exception {
    String id = create();
    String profile = profileId(id);
    var ready = new CountDownLatch(2);
    var start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> concurrentSuspend(id, ready, start));
      var second = executor.submit(() -> concurrentSuspend(id, ready, start));
      try {
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      } finally {
        start.countDown();
      }
      assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(true, false);
    }
    assertVersions(id, 1, 0);
    assertThat(lifecycle.history(storeId, id, PageRequest.of(0, 20)).getContent()).hasSize(2);
    assertThat(auditCount(id, profile)).isEqualTo(2);
    assertThat(storedState(id)).containsEntry("status", "SUSPENDED");
  }

  private boolean concurrentSuspend(String id, CountDownLatch ready, CountDownLatch start)
      throws InterruptedException {
    ready.countDown();
    if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("同時操作が開始されませんでした");
    try {
      lifecycle.suspend(storeId, id, 0L, ordinaryId);
      return true;
    } catch (PreconditionFailedException stale) {
      return false;
    }
  }

  @Test
  @DisplayName("プロフィールだけの変更でも在籍の版が進み、変更前の版による書き込みは 412 で止まること")
  void profileOnlyWritesAdvanceTheEnrollmentVersionAndStaleWritesAreRejected() {
    String id = create();
    long seen = version(id);
    var published =
        casts.changePublication(storeId, id, seen, CastPublicationStatus.PUBLISHED, ordinaryId);
    assertThat(published.version()).isEqualTo(seen + 1).isEqualTo(version(id));
    assertThatThrownBy(() -> casts.update(storeId, id, seen, command("古い画面の名前", null), ordinaryId))
        .isInstanceOf(PreconditionFailedException.class);
    long current = version(id);
    var renamed = casts.update(storeId, id, current, command("新しい名前", null), ordinaryId);
    assertThat(renamed.enrollment().getVersion()).isEqualTo(current + 1).isEqualTo(version(id));
    assertThatThrownBy(() -> lifecycle.suspend(storeId, id, current, ordinaryId))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(
            () ->
                casts.changePublication(
                    storeId, id, current, CastPublicationStatus.UNPUBLISHED, ordinaryId))
        .isInstanceOf(PreconditionFailedException.class);
    assertThat(storedState(id))
        .containsEntry("name", "新しい名前")
        .containsEntry("status", "ENROLLED")
        .containsEntry("publication_status", "PUBLISHED");
  }

  @Test
  @DisplayName("同じ版を見た公開の切り替えとプロフィールの編集が重なると、後の方は 412 で止まること")
  void concurrentProfileOnlyWritesFromTheSameVersionLetOnlyOneThrough() throws Exception {
    String id = create();
    long seen = version(id);
    var ready = new CountDownLatch(2);
    var start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var publication =
          executor.submit(
              () ->
                  concurrently(
                      ready,
                      start,
                      () ->
                          casts.changePublication(
                              storeId, id, seen, CastPublicationStatus.PUBLISHED, ordinaryId)));
      var edit =
          executor.submit(
              () ->
                  concurrently(
                      ready,
                      start,
                      () -> casts.update(storeId, id, seen, command("同時の編集", null), ordinaryId)));
      try {
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      } finally {
        start.countDown();
      }
      assertThat(List.of(publication.get(15, TimeUnit.SECONDS), edit.get(15, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(true, false);
    }
    assertThat(version(id)).isEqualTo(seen + 1);
  }

  private static boolean concurrently(CountDownLatch ready, CountDownLatch start, Runnable write)
      throws InterruptedException {
    ready.countDown();
    if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("同時操作が開始されませんでした");
    try {
      write.run();
      return true;
    } catch (PreconditionFailedException stale) {
      return false;
    }
  }

  private Map<String, Object> storedState(String id) {
    return jdbc.queryForMap(
        "select e.status,e.version as enrollment_version,e.custom_fields::text as internal_values,e.ended_at,p.name,p.version as profile_version,p.publication_status,p.custom_fields::text as public_values from t_cast_enrollments e join t_cast_profiles p on p.enrollment_id=e.id where e.id=?",
        id);
  }

  private List<Long> tableCounts() {
    return List.of(
            "t_cast_enrollments",
            "t_cast_profiles",
            "t_cast_enrollment_status_histories",
            "t_cast_enrollment_snapshots",
            "t_audit_events")
        .stream()
        .map(table -> jdbc.queryForObject("select count(*) from " + table, Long.class))
        .toList();
  }

  private void rejectAudit(String action) {
    jdbc.execute(
        "alter table t_audit_events add constraint ck_cast_audit_test check(action <> '"
            + action
            + "') not valid");
  }

  private void allowAudit() {
    jdbc.execute("alter table t_audit_events drop constraint ck_cast_audit_test");
  }

  private long version(String id) {
    return jdbc.queryForObject("select version from t_cast_enrollments where id=?", Long.class, id);
  }

  private String profileId(String id) {
    return jdbc.queryForObject(
        "select id from t_cast_profiles where enrollment_id=?", String.class, id);
  }

  private long auditCount(String id, String profile) {
    return jdbc.queryForObject(
        "select count(*) from t_audit_events where target_id in (?,?)", Long.class, id, profile);
  }

  private void assertVersions(String id, long enrollment, long profile) {
    assertThat(
            jdbc.queryForMap(
                "select e.version as enrollment,p.version as profile from t_cast_enrollments e join t_cast_profiles p on p.enrollment_id=e.id where e.id=?",
                id))
        .containsEntry("enrollment", enrollment)
        .containsEntry("profile", profile);
  }

  @Configuration
  @EnableTransactionManagement
  @EnableJpaRepositories(
      basePackageClasses = {
        AuditEventRepository.class,
        CastEnrollmentRepository.class,
        StoreRepository.class
      })
  @Import({
    AuditWriter.class,
    BusinessAudit.class,
    CastService.class,
    CastEnrollmentService.class,
    CastInvitationService.class
  })
  static class Config {
    @Bean
    DataSource dataSource() {
      return IntegrationTestDatabase.dataSource(CastAuditIntegrationTest.class);
    }

    @Bean
    LocalContainerEntityManagerFactoryBean entityManagerFactory(
        DataSource source, ConfigurableListableBeanFactory beans) {
      var f = new LocalContainerEntityManagerFactoryBean();
      f.setDataSource(source);
      f.setPackagesToScan(
          "com.kizuna.cast.domain",
          "com.kizuna.store.domain",
          "com.kizuna.audit.domain",
          "com.kizuna.user.domain");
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
    Clock clock() {
      return Clock.systemUTC();
    }

    @Bean
    AttendanceReferenceCheck attendance() {
      return ids -> Set.of();
    }

    @Bean
    OrderReferenceCheck orders() {
      return ids -> Set.of();
    }

    @Bean
    ApplicantReferenceCheck applicants() {
      return ids -> Set.of();
    }

    @Bean
    UserRepository users(EntityManager em) {
      var factory = new JpaRepositoryFactory(em);
      factory.addRepositoryProxyPostProcessor(
          (proxy, information) ->
              proxy.addAdvice(
                  new PersistenceExceptionTranslationInterceptor(new HibernateJpaDialect())));
      return factory.getRepository(UserRepository.class);
    }
  }
}
