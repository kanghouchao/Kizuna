package com.kizuna.remuneration.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kizuna.cast.domain.Cast;
import com.kizuna.cast.domain.CastEnrollment;
import com.kizuna.cast.domain.CastEnrollmentStatus;
import com.kizuna.cast.domain.CastProfile;
import com.kizuna.cast.domain.CastRepository;
import com.kizuna.cast.remuneration.RemunerationPersonLookup;
import com.kizuna.order.domain.Order;
import com.kizuna.order.domain.OrderCourse;
import com.kizuna.order.domain.OrderStatus;
import com.kizuna.order.infrastructure.RemunerationQuery;
import com.kizuna.order.remuneration.OrderRemunerationFacts;
import com.kizuna.receipt.domain.OperationReceiptRepository;
import com.kizuna.receipt.once.OperationReceipts;
import com.kizuna.remuneration.api.dto.RemunerationRequests.BonusCorrectionRequest;
import com.kizuna.remuneration.api.dto.RemunerationRequests.BonusCreateRequest;
import com.kizuna.remuneration.api.dto.RemunerationRequests.CancellationRequest;
import com.kizuna.remuneration.api.dto.RemunerationRequests.GuaranteeCorrectionRequest;
import com.kizuna.remuneration.api.dto.RemunerationRequests.GuaranteeCreateRequest;
import com.kizuna.remuneration.domain.DailyGuarantee.Status;
import com.kizuna.remuneration.domain.GuaranteeState;
import com.kizuna.remuneration.domain.RemunerationChange;
import com.kizuna.remuneration.domain.RemunerationChangeRepository;
import com.kizuna.remuneration.domain.RemunerationCommand;
import com.kizuna.remuneration.infrastructure.RemunerationRecords;
import com.kizuna.settings.application.BusinessDateService;
import com.kizuna.settings.application.SystemConfigService;
import com.kizuna.shared.config.AppProperties;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.IntegrationTestDatabase;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.shift.domain.Attendance;
import com.kizuna.shift.remuneration.AttendanceFacts;
import com.kizuna.store.StoreShortNames;
import com.kizuna.store.domain.Store;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.domain.User;
import com.kizuna.user.domain.UserRepository;
import com.kizuna.user.domain.UserType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RemunerationIntegrationTest {
  private static final PageRequest NEWEST_FIRST =
      PageRequest.of(
          0,
          20,
          Sort.by(
              Sort.Direction.DESC, RemunerationChange::getCreatedAt, RemunerationChange::getId));
  private AnnotationConfigApplicationContext context;
  private EntityManager em;
  private JdbcTemplate jdbc;
  private TransactionTemplate transactions;
  private RemunerationManagementService management;
  private RemunerationStatementService statements;
  private Long storeId, personId;
  private String orderId, attendanceId;
  private long actorId;
  private static final LocalDate DAY = LocalDate.of(2026, 9, 30);

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    em = context.getBean(EntityManager.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    management = context.getBean(RemunerationManagementService.class);
    statements = context.getBean(RemunerationStatementService.class);
    jdbc.execute(
        "CREATE UNIQUE INDEX uq_test_timeline ON t_guarantee_timelines(store_id,person_id)");
    jdbc.execute(
        "CREATE UNIQUE INDEX uq_test_term ON t_guarantee_terms(store_id,person_id,effective_from) WHERE cancelled_at IS NULL");
    jdbc.execute(
        "CREATE UNIQUE INDEX uq_t_operation_receipts_key ON t_operation_receipts(store_id,actor_id,operation_key)");
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @BeforeEach
  void fixture() {
    when(context.getBean(Clock.class).instant()).thenReturn(Instant.parse("2026-10-09T12:00:00Z"));
    transactions.executeWithoutResult(
        tx -> {
          var store =
              new Store("保証検証店", StoreShortNames.next(), UUID.randomUUID() + ".example.test");
          em.persist(store);
          storeId = store.getId();
          String address = UUID.randomUUID() + "@example.test";
          var actor =
              User.builder()
                  .email(address)
                  .password(UUID.randomUUID().toString())
                  .displayName("本人")
                  .userType(UserType.CAST)
                  .enabled(true)
                  .roleIds(Set.of())
                  .storeIds(Set.of(storeId))
                  .build();
          em.persist(actor);
          actorId = actor.getId();
          var person = Cast.builder().userId(actor.getId()).build();
          em.persist(person);
          personId = person.getId();
          String first = enrollment(CastEnrollmentStatus.WITHDRAWN),
              second = enrollment(CastEnrollmentStatus.SUSPENDED);
          orderId = order(first, DAY, OrderStatus.COMPLETED, 7000, false);
          var a =
              Attendance.record(
                  storeId,
                  first,
                  null,
                  DAY,
                  DAY.atTime(22, 0),
                  DAY.plusDays(1).atTime(1, 0),
                  null,
                  actor.getId());
          em.persist(a);
          attendanceId = a.getId();
          em.persist(
              Attendance.record(
                  storeId,
                  second,
                  null,
                  DAY,
                  DAY.atTime(23, 0),
                  DAY.plusDays(1).atTime(2, 0),
                  null,
                  actor.getId()));
        });
  }

  @Test
  void guaranteeRetryAcrossBusinessDateReturnsReceiptWithoutNewCorrectionPermission() {
    var clock = context.getBean(Clock.class);
    when(clock.instant()).thenReturn(Instant.parse("2026-09-30T12:00:00Z"));
    var request = guarantee(10000, 0, UUID.randomUUID());
    var original = management.createGuarantee(storeId, request, actorId, false);
    when(clock.instant()).thenReturn(Instant.parse("2026-10-01T12:00:00Z"));
    assertThat(management.createGuarantee(storeId, request, actorId, false)).isEqualTo(original);
    assertThatThrownBy(
            () ->
                management.createGuarantee(
                    storeId, guarantee(10000, 1, UUID.randomUUID()), actorId, false))
        .isInstanceOf(AccessDeniedException.class);
    assertThat(
            management
                .guarantees(storeId, personId, PageRequest.of(0, 20))
                .entries()
                .getTotalElements())
        .isEqualTo(1);
  }

  private RemunerationCommand.CreateGuarantee guarantee(long amount, long version, UUID id) {
    return new GuaranteeCreateRequest(DAY, GuaranteeState.ACTIVE, amount, "保証条件", id)
        .command(personId, version);
  }

  @Test
  void dailyUnionAndBonusAreVisibleAcrossHistoricalEnrollments() {
    management.createGuarantee(storeId, guarantee(10000, 0, UUID.randomUUID()), actorId, true);
    management.createBonus(
        storeId,
        new BonusCreateRequest(personId, DAY, 1500, "付与", UUID.randomUUID()).command(),
        actorId);
    var store =
        statements.store(
            storeId, personId, "2026-09", PageRequest.of(0, 20), PageRequest.of(0, 20));
    var self =
        statements.self(actorId, storeId, "2026-09", PageRequest.of(0, 20), PageRequest.of(0, 20));
    assertThat(store.guaranteeTotal()).isEqualTo(3000);
    assertThat(store.total()).isEqualTo(11500);
    assertThat(self.total()).isEqualTo(store.total());
    assertThat(store.days().getLast().closedDuration()).isEqualTo("PT4H");
    assertThat(store.orders().getTotalElements()).isEqualTo(1);
    assertThat(
            statements
                .self(actorId, storeId, "2026-10", PageRequest.of(0, 20), PageRequest.of(0, 20))
                .total())
        .isZero();
  }

  @Test
  void cancelledAttendanceAndStoppedTermRecalculateWithoutBlockingTheMonth() {
    management.createGuarantee(storeId, guarantee(10000, 0, UUID.randomUUID()), actorId, true);
    jdbc.update("update t_attendances set actual_end_at=null where id=?", attendanceId);
    assertThat(
            statements
                .store(storeId, personId, "2026-09", PageRequest.of(0, 20), PageRequest.of(0, 20))
                .guaranteeTotal())
        .isNull();
    var term =
        management
            .guarantees(storeId, personId, PageRequest.of(0, 20))
            .entries()
            .getContent()
            .getFirst();
    management.correctGuarantee(
        storeId,
        new GuaranteeCorrectionRequest(
                DAY, GuaranteeState.STOPPED, null, "停止", "停止日訂正", UUID.randomUUID())
            .command(term.id(), term.version()),
        actorId);
    var stopped =
        statements.store(
            storeId, personId, "2026-09", PageRequest.of(0, 20), PageRequest.of(0, 20));
    assertThat(stopped.guaranteeTotal()).isZero();
    assertThat(stopped.days().getLast().attendanceIncomplete()).isTrue();
    assertThat(stopped.days().getLast().guaranteeStatus()).isEqualTo(Status.STOPPED);
  }

  @Test
  void guaranteeTimelineAndBonusCorrectionsRetainHistoryAndRejectStaleVersions() {
    var created =
        management.createGuarantee(storeId, guarantee(10000, 0, UUID.randomUUID()), actorId, true);
    assertThatThrownBy(
            () ->
                management.createGuarantee(
                    storeId,
                    new GuaranteeCreateRequest(
                            DAY.plusDays(1), GuaranteeState.STOPPED, null, "停止", UUID.randomUUID())
                        .command(personId, 0L),
                    actorId,
                    true))
        .isInstanceOf(PreconditionFailedException.class);
    var corrected =
        management.correctGuarantee(
            storeId,
            new GuaranteeCorrectionRequest(
                    DAY, GuaranteeState.ACTIVE, 12000L, "日額", "転記訂正", UUID.randomUUID())
                .command(created.guarantee().id(), created.guarantee().version()),
            actorId);
    assertThat(corrected.version()).isEqualTo(2);
    assertThat(corrected.guarantee().version()).isEqualTo(created.guarantee().version() + 1);
    assertThat(
            management
                .guaranteeChanges(storeId, created.guarantee().id(), NEWEST_FIRST)
                .getContent())
        .hasSize(2);
    var bonus =
        management
            .createBonus(
                storeId,
                new BonusCreateRequest(personId, DAY, 1000, "付与", UUID.randomUUID()).command(),
                actorId)
            .bonus();
    var changed =
        management
            .correctBonus(
                storeId,
                new BonusCorrectionRequest(DAY, 2000, "付与", "金額訂正", UUID.randomUUID())
                    .command(bonus.id(), bonus.version()),
                actorId)
            .bonus();
    management.cancelBonus(
        storeId,
        new CancellationRequest("誤記取消", UUID.randomUUID())
            .bonusCommand(changed.id(), changed.version()),
        actorId);
    assertThat(management.bonusChanges(storeId, bonus.id(), NEWEST_FIRST).getContent()).hasSize(3);
    assertThat(
            statements
                .store(storeId, personId, "2026-09", PageRequest.of(0, 20), PageRequest.of(0, 20))
                .bonusTotal())
        .isZero();
    management.cancelGuarantee(
        storeId,
        new CancellationRequest("誤記取消", UUID.randomUUID())
            .guaranteeCommand(created.guarantee().id(), corrected.guarantee().version()),
        actorId);
    assertThat(
            statements
                .store(storeId, personId, "2026-09", PageRequest.of(0, 20), PageRequest.of(0, 20))
                .guaranteeTotal())
        .isNull();
  }

  @Test
  void cancellationResponsesCarryTheTimesThatAReadReturns() {
    var guarantee =
        management.createGuarantee(storeId, guarantee(10000, 0, UUID.randomUUID()), actorId, true);
    var cancelledGuarantee =
        management
            .cancelGuarantee(
                storeId,
                new CancellationRequest("誤記取消", UUID.randomUUID())
                    .guaranteeCommand(guarantee.guarantee().id(), guarantee.guarantee().version()),
                actorId)
            .guarantee();
    assertThat(cancelledGuarantee.cancelledAt()).isNotNull();
    assertThat(
            management.guarantees(storeId, personId, PageRequest.of(0, 20)).entries().getContent())
        .contains(cancelledGuarantee);

    var bonus =
        management
            .createBonus(
                storeId,
                new BonusCreateRequest(personId, DAY, 1000, "付与", UUID.randomUUID()).command(),
                actorId)
            .bonus();
    var cancelledBonus =
        management
            .cancelBonus(
                storeId,
                new CancellationRequest("誤記取消", UUID.randomUUID())
                    .bonusCommand(bonus.id(), bonus.version()),
                actorId)
            .bonus();
    assertThat(cancelledBonus.cancelledAt()).isNotNull();
    assertThat(management.bonuses(storeId, personId, "2026-09", PageRequest.of(0, 20)).getContent())
        .contains(cancelledBonus);
  }

  @Test
  void replayAfterACorrectionReturnsTheCurrentBonusAndTheCreationsOwnChangeId() {
    var request = new BonusCreateRequest(personId, DAY, 1000, "付与", UUID.randomUUID());
    var created = management.createBonus(storeId, request.command(), actorId);
    var corrected =
        management.correctBonus(
            storeId,
            new BonusCorrectionRequest(DAY, 2000, "付与", "金額訂正", UUID.randomUUID())
                .command(created.bonus().id(), created.bonus().version()),
            actorId);

    var replay = management.createBonus(storeId, request.command(), actorId);

    assertThat(replay.bonus()).isEqualTo(corrected.bonus());
    assertThat(replay.changeId()).isEqualTo(created.changeId());
  }

  @Test
  void allPersonAndResourcePathsRejectForeignStore() {
    var bonus =
        management
            .createBonus(
                storeId,
                new BonusCreateRequest(personId, DAY, 1000, "付与", UUID.randomUUID()).command(),
                actorId)
            .bonus();
    var term =
        management
            .createGuarantee(storeId, guarantee(10000, 0, UUID.randomUUID()), actorId, true)
            .guarantee();
    assertThatThrownBy(
            () ->
                management.createBonus(
                    storeId + 100000,
                    new BonusCreateRequest(personId, DAY, 1000, "付与", UUID.randomUUID()).command(),
                    actorId))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(
            () -> management.guarantees(storeId + 100000, personId, PageRequest.of(0, 20)))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> management.bonusChanges(storeId + 100000, bonus.id(), NEWEST_FIRST))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> management.guaranteeChanges(storeId + 100000, term.id(), NEWEST_FIRST))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(
            () ->
                management.cancelBonus(
                    storeId + 100000,
                    new CancellationRequest("取消", UUID.randomUUID())
                        .bonusCommand(bonus.id(), bonus.version()),
                    actorId))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(
            () ->
                statements.self(
                    actorId,
                    storeId + 100000,
                    "2026-09",
                    PageRequest.of(0, 20),
                    PageRequest.of(0, 20)))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void concurrentSameRequestProducesOneAwardAndOneChange() throws Exception {
    var request = new BonusCreateRequest(personId, DAY, 1000, "付与", UUID.randomUUID());
    try (var pool = Executors.newFixedThreadPool(2)) {
      var first =
          pool.submit(
              () -> {
                return management.createBonus(storeId, request.command(), actorId);
              });
      var second =
          pool.submit(
              () -> {
                return management.createBonus(storeId, request.command(), actorId);
              });
      assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(second.get(10, TimeUnit.SECONDS));
    }
    assertThat(
            management
                .bonuses(storeId, personId, "2026-09", PageRequest.of(0, 20))
                .getTotalElements())
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from t_remuneration_changes where store_id=?",
                Long.class,
                storeId))
        .isEqualTo(1);
    assertThatThrownBy(
            () ->
                management.createBonus(
                    storeId,
                    new BonusCreateRequest(personId, DAY, 2000, "付与", request.requestId())
                        .command(),
                    actorId))
        .isInstanceOf(ConflictException.class);
  }

  @Test
  @DisplayName("保証条件の訂正は時間線を進め、訂正の前に読んだ時間線の版での登録を 412 にすること")
  void aCorrectionMakesACreationOnTheRevisionReadBeforeItStale() {
    var created =
        management.createGuarantee(storeId, guarantee(10000, 0, UUID.randomUUID()), actorId, true);
    var read = management.guarantees(storeId, personId, PageRequest.of(0, 20));
    var term = read.entries().getContent().getFirst();
    management.correctGuarantee(
        storeId,
        new GuaranteeCorrectionRequest(
                DAY, GuaranteeState.ACTIVE, 12000L, "日額", "転記訂正", UUID.randomUUID())
            .command(term.id(), term.version()),
        actorId);
    assertThatThrownBy(
            () ->
                management.createGuarantee(
                    storeId,
                    new GuaranteeCreateRequest(
                            DAY.plusDays(1), GuaranteeState.STOPPED, null, "停止", UUID.randomUUID())
                        .command(personId, read.version()),
                    actorId,
                    true))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(
            () ->
                management.cancelGuarantee(
                    storeId,
                    new CancellationRequest("誤記取消", UUID.randomUUID())
                        .guaranteeCommand(created.guarantee().id(), term.version()),
                    actorId))
        .isInstanceOf(PreconditionFailedException.class);
    assertThat(management.guarantees(storeId, personId, PageRequest.of(0, 20)).version())
        .isEqualTo(read.version() + 1);
  }

  @Test
  @DisplayName("同じキーの再送は、行が先へ進んでいても受領を返し、版を照合しないこと")
  void aReplayAnswersFromTheReceiptBeforeTheVersionIsCompared() {
    var term =
        management
            .createGuarantee(storeId, guarantee(10000, 0, UUID.randomUUID()), actorId, true)
            .guarantee();
    var guaranteeCorrection =
        new GuaranteeCorrectionRequest(
                DAY, GuaranteeState.ACTIVE, 12000L, "日額", "転記訂正", UUID.randomUUID())
            .command(term.id(), term.version());
    var first = management.correctGuarantee(storeId, guaranteeCorrection, actorId);
    management.correctGuarantee(
        storeId,
        new GuaranteeCorrectionRequest(
                DAY, GuaranteeState.ACTIVE, 13000L, "日額", "再訂正", UUID.randomUUID())
            .command(term.id(), first.guarantee().version()),
        actorId);
    assertThat(management.correctGuarantee(storeId, guaranteeCorrection, actorId).changeId())
        .isEqualTo(first.changeId());

    var bonus =
        management
            .createBonus(
                storeId,
                new BonusCreateRequest(personId, DAY, 1000, "付与", UUID.randomUUID()).command(),
                actorId)
            .bonus();
    var bonusCorrection =
        new BonusCorrectionRequest(DAY, 2000, "付与", "金額訂正", UUID.randomUUID())
            .command(bonus.id(), bonus.version());
    var corrected = management.correctBonus(storeId, bonusCorrection, actorId);
    management.cancelBonus(
        storeId,
        new CancellationRequest("誤記取消", UUID.randomUUID())
            .bonusCommand(bonus.id(), corrected.bonus().version()),
        actorId);
    assertThat(management.correctBonus(storeId, bonusCorrection, actorId).changeId())
        .isEqualTo(corrected.changeId());
  }

  @Test
  void competingFirstTermsCannotBothConsumeVersionZero() throws Exception {
    try (var pool = Executors.newFixedThreadPool(2)) {
      var start = new CountDownLatch(1);
      var results =
          List.of(pool.submit(() -> attemptFirst(start)), pool.submit(() -> attemptFirst(start)));
      start.countDown();
      int succeeded = 0;
      for (var result : results) if (result.get(10, TimeUnit.SECONDS)) succeeded++;
      assertThat(succeeded).isEqualTo(1);
    }
    assertThat(management.guarantees(storeId, personId, PageRequest.of(0, 20)).version())
        .isEqualTo(1);
  }

  private boolean attemptFirst(CountDownLatch start) throws Exception {
    start.await();
    try {
      management.createGuarantee(storeId, guarantee(10000, 0, UUID.randomUUID()), actorId, true);
      return true;
    } catch (PreconditionFailedException e) {
      return false;
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void oneSnapshotContainsOrderAttendanceAndGuaranteeDespiteAnotherConnectionCommit(boolean self)
      throws Exception {
    var term =
        management
            .createGuarantee(storeId, guarantee(10000, 0, UUID.randomUUID()), actorId, true)
            .guarantee();
    var facts = context.getBean(SnapshotFacts.class);
    facts.reached = new CountDownLatch(1);
    facts.resume = new CountDownLatch(1);
    try (var pool = Executors.newSingleThreadExecutor()) {
      var result =
          pool.submit(
              () -> {
                return self
                    ? statements.self(
                        actorId, storeId, "2026-09", PageRequest.of(0, 20), PageRequest.of(0, 20))
                    : statements.store(
                        storeId, personId, "2026-09", PageRequest.of(0, 20), PageRequest.of(0, 20));
              });
      assertThat(facts.reached.await(10, TimeUnit.SECONDS)).isTrue();
      jdbc.update("update t_orders set accrued_remuneration=9000 where id=?", orderId);
      jdbc.update("update t_guarantee_terms set daily_amount=20000 where id=?", term.id());
      jdbc.update("update t_attendances set actual_end_at=null where id=?", attendanceId);
      facts.resume.countDown();
      var old = result.get(10, TimeUnit.SECONDS);
      assertThat(old.orderTotal()).isEqualTo(7000);
      assertThat(old.guaranteeTotal()).isEqualTo(3000);
      assertThat(old.orders().getContent().getFirst().accruedRemuneration()).isEqualTo(7000);
    } finally {
      facts.resume.countDown();
      facts.reached = null;
    }
    assertThat(
            statements
                .store(storeId, personId, "2026-09", PageRequest.of(0, 20), PageRequest.of(0, 20))
                .guaranteeTotal())
        .isNull();
  }

  static class SnapshotFacts extends OrderRemunerationFacts {
    volatile CountDownLatch reached, resume;

    SnapshotFacts(RemunerationQuery query) {
      super(query);
    }

    @Override
    public List<Basis> basis(Long store, Long person, LocalDate start, LocalDate end) {
      var result = super.basis(store, person, start, end);
      var gate = reached;
      if (gate != null) {
        gate.countDown();
        try {
          if (!resume.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("書込が完了しません");
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException(e);
        }
      }
      return result;
    }
  }

  private String enrollment(CastEnrollmentStatus status) {
    var enrollment =
        CastEnrollment.builder()
            .castId(personId)
            .status(status)
            .startedOn(LocalDate.of(2026, 1, 1))
            .build();
    enrollment.setStoreId(storeId);
    em.persist(enrollment);
    var profile = CastProfile.builder().enrollmentId(enrollment.getId()).name("保存された源氏名").build();
    profile.setStoreId(storeId);
    em.persist(profile);
    return enrollment.getId();
  }

  private String order(
      String enrollment, LocalDate day, OrderStatus status, int amount, boolean invalidated) {
    var order =
        Order.builder()
            .course(
                new OrderCourse(
                    "course",
                    "revision",
                    1L,
                    "保存コース",
                    60,
                    15000,
                    amount,
                    "CURRENT_SETTING",
                    OffsetDateTime.parse("2026-09-30T10:00:00+09:00")))
            .castId(enrollment)
            .businessDate(day)
            .status(status)
            .accruedRemuneration(amount)
            .completionInvalidated(invalidated)
            .completedAt(OffsetDateTime.parse("2026-10-01T01:00:00+09:00"))
            .build();
    order.setStoreId(storeId);
    em.persist(order);
    return order.getId();
  }

  @Configuration
  @EnableTransactionManagement
  @EnableJpaRepositories(
      basePackageClasses = {RemunerationChangeRepository.class, OperationReceiptRepository.class})
  @Import({
    RemunerationManagementService.class,
    RemunerationStatementService.class,
    StatementContents.class,
    RemunerationRecords.class,
    RemunerationPersonLookup.class,
    AttendanceFacts.class,
    BusinessDateService.class,
    StoreScopeHolder.class,
    OperationReceipts.class,
    AppProperties.class
  })
  static class Config {
    @Bean
    DataSource dataSource() {
      return IntegrationTestDatabase.dataSource(RemunerationIntegrationTest.class);
    }

    @Bean
    LocalContainerEntityManagerFactoryBean entityManagerFactory(
        DataSource source, ConfigurableListableBeanFactory beans) {
      var factory = new LocalContainerEntityManagerFactoryBean();
      factory.setDataSource(source);
      factory.setPackagesToScan(
          "com.kizuna.order.domain",
          "com.kizuna.remuneration.domain",
          "com.kizuna.shift.domain",
          "com.kizuna.cast.domain",
          "com.kizuna.store.domain",
          "com.kizuna.user.domain",
          "com.kizuna.receipt.domain");
      factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
      factory.setJpaPropertyMap(
          Map.of(
              "hibernate.hbm2ddl.auto",
              "create-drop",
              "hibernate.resource.beans.container",
              new SpringBeanContainer(beans),
              "hibernate.physical_naming_strategy",
              "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl"));
      return factory;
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
    RemunerationQuery query(EntityManager em) {
      return new RemunerationQuery(em);
    }

    @Bean
    SnapshotFacts facts(RemunerationQuery query) {
      return new SnapshotFacts(query);
    }

    @Bean
    BusinessAudit audit() {
      return mock(BusinessAudit.class);
    }

    @Bean
    SystemConfigService config() {
      return mock(SystemConfigService.class);
    }

    @Bean
    Clock clock() {
      var clock = mock(Clock.class);
      when(clock.getZone()).thenReturn(ZoneOffset.UTC);
      return clock;
    }

    @Bean
    ObjectMapper mapper() {
      return JsonMapper.builder().build();
    }

    @Bean
    CastRepository people(EntityManager em) {
      return new JpaRepositoryFactory(em).getRepository(CastRepository.class);
    }

    @Bean
    UserRepository users(EntityManager em) {
      return new JpaRepositoryFactory(em).getRepository(UserRepository.class);
    }
  }
}
