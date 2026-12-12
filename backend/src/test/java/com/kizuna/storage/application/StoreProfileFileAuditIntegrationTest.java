package com.kizuna.storage.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.kizuna.audit.domain.AuditEventRepository;
import com.kizuna.audit.recording.AuditWriter;
import com.kizuna.shared.config.AppProperties;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.IntegrationTestDatabase;
import com.kizuna.shared.web.JwtClaims;
import com.kizuna.storage.api.FileUploadController;
import com.kizuna.storeprofile.api.dto.StoreProfileMapperImpl;
import com.kizuna.storeprofile.api.dto.StoreProfileUpdateRequest;
import com.kizuna.storeprofile.application.StoreProfileService;
import com.kizuna.storeprofile.domain.StoreProfile;
import com.kizuna.storeprofile.domain.StoreProfilePatch;
import com.kizuna.storeprofile.domain.StoreProfileRepository;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.domain.User;
import com.kizuna.user.domain.UserRepository;
import com.kizuna.user.domain.UserType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.Mockito;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.support.PersistenceExceptionTranslationInterceptor;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.hibernate.SpringBeanContainer;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.services.s3.S3Client;

/** 実PGで店舗プロフィール更新の原子性と、ファイル登録の「保存成功後に独立取引で監査」の順序を確認する。 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StoreProfileFileAuditIntegrationTest {
  private static final String ORDINARY = "ordinary@example.test";
  private static final Long STORE_ID = 11L;
  private AnnotationConfigApplicationContext context;
  private JdbcTemplate jdbc;
  private StoreProfileService profiles;
  private TransactionTemplate transactions;
  private Long ordinaryId;
  private Authentication staff;
  private final List<String> stored = new ArrayList<>();
  private boolean storeFails;
  private FileUploadController uploads;

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    profiles = context.getBean(StoreProfileService.class);
    transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    ordinaryId =
        transactions.execute(
            status ->
                context
                    .getBean(UserRepository.class)
                    .saveAndFlush(
                        User.builder()
                            .email(ORDINARY)
                            .password(UUID.randomUUID().toString())
                            .displayName("監査担当")
                            .userType(UserType.STAFF)
                            .enabled(true)
                            .roleIds(Set.of(1L))
                            .build())
                    .getId());
    jdbc.execute(
        "alter table t_audit_events add constraint fk_test_audit_actor foreign key(actor_id) references t_users(id)");
    FileStorageService storage = Mockito.mock(FileStorageService.class);
    when(storage.store(anyLong(), anyString(), anyString(), any()))
        .thenAnswer(
            invocation -> {
              if (storeFails) throw new IllegalStateException("s3");
              MultipartFile file = invocation.getArgument(3);
              String path =
                  invocation.getArgument(1)
                      + "/"
                      + invocation.getArgument(0)
                      + "/"
                      + invocation.getArgument(2)
                      + "/"
                      + file.getOriginalFilename();
              stored.add(path);
              return path;
            });
    var properties = new AppProperties();
    properties.setUpload(new AppProperties.Upload());
    uploads = new FileUploadController(storage, properties, context.getBean(StoredFileAudit.class));
    transactions.executeWithoutResult(
        status ->
            context
                .getBean(StoreProfileRepository.class)
                .saveAndFlush(StoreProfile.createDefault(STORE_ID)));
  }

  @BeforeEach
  void authenticate() {
    var jwt =
        Jwt.withTokenValue("token")
            .header("alg", "HS256")
            .subject(ORDINARY)
            .claim(JwtClaims.USER_ID, ordinaryId)
            .build();
    staff =
        new JwtAuthenticationToken(
            jwt, List.of(new SimpleGrantedAuthority("PERM_STORE_PROFILE_MANAGE")));
    SecurityContextHolder.getContext().setAuthentication(staff);
    storeFails = false;
    stored.clear();
  }

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @Test
  void profileUpdateCommitsWithRealVersionAndRollsBackOnAuditFailure() {
    long before = audits("STORE_PROFILE");
    profiles.update(STORE_ID, 0L, ordinaryId, profile("https://example.test/a.png", "秘密の紹介文"));
    profiles.update(STORE_ID, 1L, ordinaryId, profile("https://example.test/a.png", "秘密の紹介文"));
    assertThat(profiles.get(STORE_ID).getVersion()).isEqualTo(1L);
    assertThatThrownBy(
            () ->
                profiles.update(
                    STORE_ID, 0L, ordinaryId, profile("https://example.test/c.png", "古")))
        .isInstanceOf(PreconditionFailedException.class);

    var row =
        jdbc.queryForMap(
            "select action,actor_id,originating_store_id,before_values ->> 'version' as b,after_values ->> 'version' as a,after_values ->> 'changed_fields' as c from t_audit_events where target_type='STORE_PROFILE' and target_id=?",
            String.valueOf(STORE_ID));
    assertThat(audits("STORE_PROFILE") - before).isEqualTo(1);
    assertThat(row)
        .containsEntry("action", "STORE_PROFILE_UPDATED")
        .containsEntry("actor_id", ordinaryId)
        .containsEntry("originating_store_id", STORE_ID)
        .containsEntry("c", "logo_url,description");
    assertThat(row.get("a")).isNotEqualTo(row.get("b"));
    assertThat(
            jdbc.queryForObject(
                "select string_agg(before_values::text || after_values::text, '') from t_audit_events where target_type='STORE_PROFILE'",
                String.class))
        .doesNotContain("秘密", "a.png", ORDINARY);

    failAuditFor("STORE_PROFILE_UPDATED");
    try {
      assertThatThrownBy(
              () ->
                  profiles.update(
                      STORE_ID, 1L, ordinaryId, profile("https://example.test/b.png", "別")))
          .isInstanceOf(DataIntegrityViolationException.class);
    } finally {
      dropAuditFailure();
    }
    assertThat(
            jdbc.queryForObject(
                "select logo_url from t_store_profiles where store_id=?", String.class, STORE_ID))
        .isEqualTo("https://example.test/a.png");
    assertThat(audits("STORE_PROFILE") - before).isEqualTo(1);
  }

  @Test
  void uploadAuditsAfterStoreInIndependentTransaction() {
    uploads.upload(STORE_ID, file("one.jpg"), "store-logo", "public", staff);
    // 外側の業務取引が巻き戻っても、保存済みファイルの監査は独立取引で確定している。
    transactions.executeWithoutResult(
        status -> {
          uploads.upload(STORE_ID, file("two.jpg"), "store-logo", "public", staff);
          status.setRollbackOnly();
        });

    var rows =
        jdbc.queryForList(
            "select target_id,originating_store_id,actor_id,after_values ->> 'bucket' as bucket,after_values ->> 'size' as size,after_values ->> 'content_type' as type from t_audit_events where action='FILE_UPLOADED' order by id");
    assertThat(rows).hasSize(2);
    assertThat(rows.get(0))
        .containsEntry("target_id", "public/11/store-logo/one.jpg")
        .containsEntry("originating_store_id", STORE_ID)
        .containsEntry("actor_id", ordinaryId)
        .containsEntry("bucket", "public")
        .containsEntry("size", "3")
        .containsEntry("type", "image/jpeg");
    assertThat(rows.get(1)).containsEntry("target_id", "public/11/store-logo/two.jpg");
    assertThat(
            jdbc.queryForObject(
                "select string_agg(before_values::text || after_values::text, '') from t_audit_events where action='FILE_UPLOADED'",
                String.class))
        .doesNotContain("abc", "one.jpg", ORDINARY);
  }

  @Test
  void failedStoreWritesNoAudit() {
    storeFails = true;

    assertThatThrownBy(
            () -> uploads.upload(STORE_ID, file("none.jpg"), "store-logo", "public", staff))
        .isInstanceOf(IllegalStateException.class);

    assertThat(auditedPaths()).doesNotContain("public/11/store-logo/none.jpg");
  }

  @Test
  void auditFailureKeepsStoredFileAndResponse() {
    failAuditFor("FILE_UPLOADED");
    try {
      var response = uploads.upload(STORE_ID, file("window.jpg"), "store-logo", "public", staff);
      assertThat(response.getStatusCode().value()).isEqualTo(201);
    } finally {
      dropAuditFailure();
    }

    assertThat(stored).containsExactly("public/11/store-logo/window.jpg");
    assertThat(auditedPaths()).doesNotContain("public/11/store-logo/window.jpg");
  }

  @Test
  void acceptedKeyAtLengthLimitIsAudited() {
    var upload = new AppProperties.Upload();
    upload.setBucket("uploads");
    upload.setMaxFileSize(1024L);
    upload.setAllowedTypes(List.of("image/jpeg"));
    var properties = new AppProperties();
    properties.setUpload(upload);
    var real = new FileStorageService(Mockito.mock(S3Client.class), properties);
    var controller =
        new FileUploadController(real, properties, context.getBean(StoredFileAudit.class));
    // "public/11/store-logo/" (21) + UUID (36) + 拡張子（"." 込み）で key をちょうど 100 文字にする
    String name = "x." + "e".repeat(100 - 21 - 36 - 1);

    controller.upload(STORE_ID, file(name), "store-logo", "public", staff);

    assertThat(auditedPaths()).anyMatch(path -> path.length() == 100);
  }

  private List<String> auditedPaths() {
    return jdbc.queryForList(
        "select target_id from t_audit_events where action='FILE_UPLOADED'", String.class);
  }

  private static MockMultipartFile file(String name) {
    return new MockMultipartFile("file", name, "image/jpeg", "abc".getBytes());
  }

  private static StoreProfilePatch profile(String logo, String description) {
    var request = new StoreProfileUpdateRequest();
    request.setLogoUrl(logo);
    request.setDescription(description);
    return new StoreProfileMapperImpl().toPatch(request);
  }

  private void failAuditFor(String action) {
    jdbc.execute(
        "alter table t_audit_events add constraint ck_store_profile_file_audit_test check(action <> '"
            + action
            + "') not valid");
  }

  private void dropAuditFailure() {
    jdbc.execute("alter table t_audit_events drop constraint ck_store_profile_file_audit_test");
  }

  private long audits(String targetType) {
    return jdbc.queryForObject(
        "select count(*) from t_audit_events where target_type=?", Long.class, targetType);
  }

  @Configuration
  @EnableTransactionManagement
  @EnableJpaRepositories(
      basePackageClasses = {AuditEventRepository.class, StoreProfileRepository.class},
      includeFilters =
          @ComponentScan.Filter(
              type = FilterType.ASSIGNABLE_TYPE,
              classes = {AuditEventRepository.class, StoreProfileRepository.class}))
  @Import({
    AuditWriter.class,
    BusinessAudit.class,
    StoreProfileService.class,
    StoredFileAudit.class
  })
  static class Config {
    @Bean
    DataSource dataSource() {
      return IntegrationTestDatabase.dataSource(StoreProfileFileAuditIntegrationTest.class);
    }

    @Bean
    LocalContainerEntityManagerFactoryBean entityManagerFactory(
        DataSource source, ConfigurableListableBeanFactory beans) {
      var f = new LocalContainerEntityManagerFactoryBean();
      f.setDataSource(source);
      f.setPackagesToScan(
          "com.kizuna.storeprofile.domain", "com.kizuna.audit.domain", "com.kizuna.user.domain");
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
