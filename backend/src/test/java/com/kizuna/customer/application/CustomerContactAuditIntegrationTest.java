package com.kizuna.customer.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kizuna.audit.domain.AuditEventRepository;
import com.kizuna.audit.recording.AuditWriter;
import com.kizuna.customer.api.dto.ContactRequest;
import com.kizuna.customer.api.dto.CustomerCreateRequest;
import com.kizuna.customer.application.CustomerCommands.ContactValue;
import com.kizuna.customer.application.CustomerCommands.PermissionChange;
import com.kizuna.customer.domain.ContactPermissionStatus;
import com.kizuna.customer.domain.ContactPurpose;
import com.kizuna.customer.domain.ContactType;
import com.kizuna.customer.domain.Customer;
import com.kizuna.customer.domain.CustomerContact;
import com.kizuna.customer.domain.CustomerContactHistory;
import com.kizuna.customer.domain.CustomerContactHistoryRepository;
import com.kizuna.customer.domain.CustomerContactRepository;
import com.kizuna.customer.domain.CustomerListRepository;
import com.kizuna.customer.domain.CustomerMemberLinkRepository;
import com.kizuna.customer.domain.CustomerMergeRepository;
import com.kizuna.customer.domain.CustomerRepository;
import com.kizuna.customer.infrastructure.JpaCustomerCandidateRepository;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.IntegrationTestDatabase;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.domain.User;
import com.kizuna.user.domain.UserRepository;
import com.kizuna.user.domain.UserType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.hibernate.SpringBeanContainer;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** 専用DBの実際の連絡先・業務履歴・共通監査を使って、関連行と親取引の原子性を検証する。 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CustomerContactAuditIntegrationTest {
  private static final Long STORE_ID = 1L;
  static final long ACTOR_ID = 9L;
  private AnnotationConfigApplicationContext context;
  private JdbcTemplate jdbc;
  private TransactionTemplate transactions;
  private CustomerContactService service;
  private CustomerService customers;

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    service = context.getBean(CustomerContactService.class);
    customers = context.getBean(CustomerService.class);
    jdbc.execute(
        "create unique index uq_contact_test_preference on t_customer_contacts(customer_id, type)"
            + " where preferred = true and deleted = false");
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @Test
  void initialContactAndHistoryAndAuditCommitWithTheirParentCustomer() {
    var request = request();
    var customer = customers.create(STORE_ID, request.command(), ACTOR_ID).customer();
    String contactId =
        jdbc.queryForObject(
            "select id from t_customer_contacts where customer_id = ?",
            String.class,
            customer.getId());
    assertThat(
            jdbc.queryForObject(
                "select count(*) from t_customer_contact_history where contact_id = ?",
                Long.class,
                contactId))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from t_audit_events where target_id = ?", Long.class, contactId))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "select after_values ->> 'version' from t_audit_events where target_id = ?",
                String.class,
                contactId))
        .isEqualTo("0");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from t_audit_events a join t_customer_contact_history h on"
                    + " a.source_id = h.id where a.target_id = ?",
                Long.class,
                contactId))
        .isEqualTo(1);
  }

  @Test
  void auditInsertionFailureRollsBackInitialContactsAndTheirParentCustomer() {
    var request = request();
    long contactsBefore = count("t_customer_contacts");
    long historiesBefore = count("t_customer_contact_history");
    long auditsBefore = count("t_audit_events");
    reject("action <> 'CUSTOMER_CONTACT_CREATED'");
    try {
      assertThatThrownBy(() -> customers.create(STORE_ID, request.command(), ACTOR_ID).customer())
          .isInstanceOf(RuntimeException.class);
      assertThat(
              jdbc.queryForObject(
                  "select count(*) from t_customers where name = ?", Long.class, request.getName()))
          .isZero();
      assertThat(count("t_customer_contacts")).isEqualTo(contactsBefore);
      assertThat(count("t_customer_contact_history")).isEqualTo(historiesBefore);
      assertThat(count("t_audit_events")).isEqualTo(auditsBefore);
    } finally {
      allow();
    }
  }

  @Test
  void finalOuterFailureRollsBackAlreadyFlushedInitialContactsAndTheirParent() {
    var request = request();
    long contactsBefore = count("t_customer_contacts");
    long historiesBefore = count("t_customer_contact_history");
    long auditsBefore = count("t_audit_events");
    assertThatThrownBy(
            () ->
                transactions.executeWithoutResult(
                    transaction -> {
                      customers.create(STORE_ID, request.command(), ACTOR_ID).customer();
                      assertThat(count("t_audit_events")).isEqualTo(auditsBefore + 2);
                      throw new IllegalStateException("親取引の後続失敗");
                    }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from t_customers where name = ?", Long.class, request.getName()))
        .isZero();
    assertThat(count("t_customer_contacts")).isEqualTo(contactsBefore);
    assertThat(count("t_customer_contact_history")).isEqualTo(historiesBefore);
    assertThat(count("t_audit_events")).isEqualTo(auditsBefore);
  }

  @Test
  void preferenceSwitchKeepsTheUniqueIndexAndRecordsBothCommittedVersions() {
    var customer = customers.create(STORE_ID, request().command(), ACTOR_ID).customer();
    String first = firstContact(customer.getId());
    String second =
        service
            .create(
                STORE_ID,
                customer.getId(),
                new ContactValue(ContactType.LINE, "other-private"),
                ACTOR_ID)
            .contact()
            .getId();
    service.prefer(STORE_ID, customer.getId(), first, 0L, ACTOR_ID);
    service.prefer(STORE_ID, customer.getId(), second, 0L, ACTOR_ID);
    assertThat(
            jdbc.queryForList(
                "select id from t_customer_contacts where customer_id = ? and preferred",
                String.class,
                customer.getId()))
        .containsExactly(second);
    var events =
        jdbc.queryForList(
            "select target_id, before_values ->> 'version' as old_version, after_values ->>"
                + " 'version' as new_version, after_values ->> 'operation_id' as operation_id from"
                + " t_audit_events where action = 'CUSTOMER_CONTACT_PREFERENCE_CHANGED' and"
                + " target_id in (?,?) order by id desc limit 2",
            second,
            first);
    assertThat(events).hasSize(2);
    assertThat(events.getFirst())
        .containsEntry("target_id", second)
        .containsEntry("old_version", "0")
        .containsEntry("new_version", "1");
    assertThat(events.getLast())
        .containsEntry("target_id", first)
        .containsEntry("old_version", "1")
        .containsEntry("new_version", "2");
    assertThat(events.getFirst().get("operation_id"))
        .isEqualTo(events.getLast().get("operation_id"));
    long auditCount = count("t_audit_events");
    service.prefer(STORE_ID, customer.getId(), second, 1L, ACTOR_ID);
    assertThat(count("t_audit_events")).isEqualTo(auditCount);
    // 前の優先は名指されずに版が進むので、外す前に読んだ版の要求は 412 で止まる
    assertThatThrownBy(() -> service.unprefer(STORE_ID, customer.getId(), first, 1L, ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    service.unprefer(STORE_ID, customer.getId(), first, 2L, ACTOR_ID);
    assertThat(count("t_audit_events")).isEqualTo(auditCount);
  }

  @Test
  void secondPreferenceAuditFailureRollsBackBothSidesAndTheFirstAudit() {
    var customer = customers.create(STORE_ID, request().command(), ACTOR_ID).customer();
    String first = firstContact(customer.getId());
    String second =
        service
            .create(
                STORE_ID,
                customer.getId(),
                new ContactValue(ContactType.LINE, "other-private"),
                ACTOR_ID)
            .contact()
            .getId();
    service.prefer(STORE_ID, customer.getId(), first, 0L, ACTOR_ID);
    long auditsBefore = count("t_audit_events");
    long historiesBefore = count("t_customer_contact_history");
    reject("action <> 'CUSTOMER_CONTACT_PREFERENCE_CHANGED' or target_id <> '" + second + "'");
    try {
      assertThatThrownBy(() -> service.prefer(STORE_ID, customer.getId(), second, 0L, ACTOR_ID))
          .isInstanceOf(RuntimeException.class);
      assertThat(
              jdbc.queryForList(
                  "select id from t_customer_contacts where customer_id = ? and preferred",
                  String.class,
                  customer.getId()))
          .containsExactly(first);
      assertThat(count("t_audit_events")).isEqualTo(auditsBefore);
      assertThat(count("t_customer_contact_history")).isEqualTo(historiesBefore);
      assertThat(
              jdbc.queryForObject(
                  "select version from t_customer_contacts where id = ?", Long.class, first))
          .isEqualTo(1);
      assertThat(
              jdbc.queryForObject(
                  "select version from t_customer_contacts where id = ?", Long.class, second))
          .isZero();
    } finally {
      allow();
    }
  }

  @Test
  void deletionAuditFailureAlsoRollsBackInheritedRestrictionsAndTheirAudits() {
    var request = request();
    var customer = customers.create(STORE_ID, request.command(), ACTOR_ID).customer();
    String source = firstContact(customer.getId());
    String duplicate =
        service
            .create(
                STORE_ID, customer.getId(), request.getContacts().getFirst().command(), ACTOR_ID)
            .contact()
            .getId();
    service.changePermission(
        STORE_ID,
        customer.getId(),
        source,
        0L,
        ContactPurpose.BUSINESS,
        new PermissionChange(ContactPermissionStatus.DENIED, "private-source", "private-reason"),
        ACTOR_ID);
    long auditsBefore = count("t_audit_events");
    long historiesBefore = count("t_customer_contact_history");
    reject("action <> 'CUSTOMER_CONTACT_DELETED'");
    try {
      assertThatThrownBy(() -> service.delete(STORE_ID, customer.getId(), source, 1L, ACTOR_ID))
          .isInstanceOf(RuntimeException.class);
      assertThat(
              jdbc.queryForObject(
                  "select deleted from t_customer_contacts where id = ?", Boolean.class, source))
          .isFalse();
      assertThat(
              jdbc.queryForObject(
                  "select business_status from t_customer_contacts where id = ?",
                  String.class,
                  duplicate))
          .isEqualTo("UNKNOWN");
      assertThat(
              jdbc.queryForObject(
                  "select version from t_customer_contacts where id = ?", Long.class, duplicate))
          .isZero();
      assertThat(count("t_audit_events")).isEqualTo(auditsBefore);
      assertThat(count("t_customer_contact_history")).isEqualTo(historiesBefore);
    } finally {
      allow();
    }
  }

  @Test
  void valueChangeWithInheritanceRecordsVersionsBeforeAndAfterQueryAutoFlush() {
    var request = request();
    var customer = customers.create(STORE_ID, request.command(), ACTOR_ID).customer();
    String source = firstContact(customer.getId());
    String duplicate =
        service
            .create(
                STORE_ID, customer.getId(), request.getContacts().getFirst().command(), ACTOR_ID)
            .contact()
            .getId();
    service.changePermission(
        STORE_ID,
        customer.getId(),
        source,
        0L,
        ContactPurpose.BUSINESS,
        new PermissionChange(ContactPermissionStatus.DENIED, "private-source", "private-reason"),
        ACTOR_ID);
    service.update(
        STORE_ID,
        customer.getId(),
        source,
        1L,
        new ContactValue(ContactType.EMAIL, "private@example.test"),
        ACTOR_ID);
    var sourceAudit =
        jdbc.queryForMap(
            "select before_values ->> 'version' as old_version, after_values ->> 'version' as"
                + " new_version, after_values ->> 'business_status' as status from t_audit_events"
                + " where target_id = ? and action = 'CUSTOMER_CONTACT_UPDATED'",
            source);
    assertThat(sourceAudit)
        .containsEntry("old_version", "1")
        .containsEntry("new_version", "2")
        .containsEntry("status", "UNKNOWN");
    var inherited =
        jdbc.queryForMap(
            "select before_values ->> 'version' as old_version, after_values ->> 'version' as"
                + " new_version, after_values ->> 'business_status' as status from t_audit_events"
                + " where target_id = ? and action = 'CUSTOMER_CONTACT_RESTRICTION_INHERITED'",
            duplicate);
    assertThat(inherited)
        .containsEntry("old_version", "0")
        .containsEntry("new_version", "1")
        .containsEntry("status", "DENIED");
  }

  private String firstContact(String customerId) {
    return jdbc.queryForObject(
        "select id from t_customer_contacts where customer_id = ? order by id limit 1",
        String.class,
        customerId);
  }

  private long count(String table) {
    return jdbc.queryForObject("select count(*) from " + table, Long.class);
  }

  private void reject(String predicate) {
    jdbc.execute(
        "alter table t_audit_events add constraint ck_contact_audit_test_reject check ("
            + predicate
            + ") not valid");
  }

  private void allow() {
    jdbc.execute("alter table t_audit_events drop constraint ck_contact_audit_test_reject");
  }

  @Test
  void duplicateGroupsMembersContactsAndHistoryArePagedWithTotals() {
    String key = "dup-" + UUID.randomUUID();
    List<String> ids =
        IntStream.range(0, 3)
            .mapToObj(
                i -> {
                  var request = new CustomerCreateRequest();
                  request.setName("重複検証-" + i);
                  request.setContacts(
                      List.of(
                          new ContactRequest(ContactType.LINE, key + "-1"),
                          new ContactRequest(ContactType.LINE, key + "-2")));
                  return customers.create(STORE_ID, request.command(), ACTOR_ID).customer().getId();
                })
            .toList();

    var first = customers.listDuplicateCandidates(STORE_ID, key, null, PageRequest.of(0, 1));
    assertThat(first.getTotalElements()).isEqualTo(2);
    assertThat(first.getContent())
        .singleElement()
        .satisfies(g -> assertThat(g.total()).isEqualTo(3));
    var second = customers.listDuplicateCandidates(STORE_ID, key, null, PageRequest.of(1, 1));
    assertThat(second.getContent().getFirst().matchedValue()).isEqualTo(key + "-2");

    var members =
        customers.duplicateCustomers(STORE_ID, ContactType.LINE, key + "-1", PageRequest.of(1, 2));
    assertThat(members.getTotalElements()).isEqualTo(3);
    assertThat(members.getContent()).hasSize(1);

    var contacts =
        service.list(
            STORE_ID, ids.getFirst(), PageRequest.of(0, 1, Sort.by(CustomerContact::getId)));
    assertThat(contacts.getTotalElements()).isEqualTo(2);
    assertThat(contacts.getContent()).hasSize(1);
    var history =
        service.history(
            STORE_ID,
            ids.getFirst(),
            PageRequest.of(
                0,
                1,
                Sort.by(
                    Sort.Direction.DESC,
                    CustomerContactHistory::getOccurredAt,
                    CustomerContactHistory::getId)));
    assertThat(history.getTotalElements()).isGreaterThan(1);
    assertThat(history.getContent()).hasSize(1);
  }

  private CustomerCreateRequest request() {
    var request = new CustomerCreateRequest();
    request.setName("取引検証-" + UUID.randomUUID());
    request.setContacts(
        List.of(new ContactRequest(ContactType.LINE, "private-" + UUID.randomUUID())));
    return request;
  }

  @Configuration
  @EnableTransactionManagement
  @EnableJpaRepositories(basePackageClasses = AuditEventRepository.class)
  @Import({AuditWriter.class, BusinessAudit.class, CustomerContactService.class})
  static class Config {
    @Bean
    DataSource dataSource() {
      return IntegrationTestDatabase.dataSource(CustomerContactAuditIntegrationTest.class);
    }

    @Bean
    LocalContainerEntityManagerFactoryBean entityManagerFactory(
        DataSource source, ConfigurableListableBeanFactory beans) {
      var factory = new LocalContainerEntityManagerFactoryBean();
      factory.setDataSource(source);
      factory.setPackagesToScan("com.kizuna.customer.domain", "com.kizuna.audit.domain");
      factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
      factory.setJpaPropertyMap(
          Map.of(
              "hibernate.hbm2ddl.auto", "create-drop",
              "hibernate.resource.beans.container", new SpringBeanContainer(beans),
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
    Clock clock() {
      return Clock.systemUTC();
    }

    @Bean
    CustomerContactRepository contacts(EntityManager em) {
      return new JpaRepositoryFactory(em).getRepository(CustomerContactRepository.class);
    }

    @Bean
    CustomerContactHistoryRepository histories(EntityManager em) {
      return new JpaRepositoryFactory(em).getRepository(CustomerContactHistoryRepository.class);
    }

    @Bean
    CustomerRepository customerRepository(EntityManager em) {
      var repository = mock(CustomerRepository.class);
      when(repository.findByIdAndStoreIdForUpdate(anyString(), any()))
          .thenAnswer(
              call ->
                  Optional.ofNullable(
                      em.find(
                          Customer.class, call.getArgument(0), LockModeType.PESSIMISTIC_WRITE)));
      when(repository.findByIdAndStoreId(anyString(), any()))
          .thenAnswer(call -> Optional.ofNullable(em.find(Customer.class, call.getArgument(0))));
      when(repository.findResolvingMerge(any(), anyString()))
          .thenAnswer(call -> Optional.ofNullable(em.find(Customer.class, call.getArgument(1))));
      when(repository.save(any(Customer.class)))
          .thenAnswer(
              call -> {
                Customer customer = call.getArgument(0);
                return em.contains(customer) ? customer : em.merge(customer);
              });
      doAnswer(
              call -> {
                em.flush();
                return null;
              })
          .when(repository)
          .flush();
      doAnswer(
              call -> {
                Customer customer = call.getArgument(0);
                em.remove(em.contains(customer) ? customer : em.merge(customer));
                return null;
              })
          .when(repository)
          .delete(any(Customer.class));
      when(repository.saveAndFlush(any(Customer.class)))
          .thenAnswer(
              call -> {
                Customer customer = call.getArgument(0);
                em.persist(customer);
                em.flush();
                return customer;
              });
      return repository;
    }

    @Bean
    UserRepository users() {
      var users = mock(UserRepository.class);
      var actor =
          User.builder()
              .email("operator@example.test")
              .password(UUID.randomUUID().toString())
              .displayName("連絡先担当")
              .enabled(true)
              .userType(UserType.STAFF)
              .roleIds(Set.of(1L))
              .build();
      actor.setId(ACTOR_ID);
      when(users.findById(ACTOR_ID)).thenReturn(Optional.of(actor));
      return users;
    }

    @Bean
    CustomerService customerService(
        CustomerRepository repository,
        CustomerContactService contacts,
        CustomerContactRepository contactRepository,
        BusinessAudit audit,
        EntityManager em) {
      return new CustomerService(
          repository,
          mock(CustomerListRepository.class),
          new JpaCustomerCandidateRepository(em),
          contacts,
          contactRepository,
          mock(CustomerMemberLinkRepository.class),
          mock(CustomerMergeRepository.class),
          audit);
    }
  }
}
