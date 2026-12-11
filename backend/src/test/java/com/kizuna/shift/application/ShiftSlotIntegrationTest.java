package com.kizuna.shift.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.Mockito.mock;

import com.kizuna.cast.domain.CastEnrollmentRepository;
import com.kizuna.settings.application.BusinessDateService;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.persistence.EnabledIfIntegration;
import com.kizuna.shared.persistence.LiquibaseSchemaJpaConfig;
import com.kizuna.shared.persistence.RowLockProbe;
import com.kizuna.shift.application.ShiftCommand.CreateShift;
import com.kizuna.shift.domain.ShiftPatch;
import com.kizuna.shift.domain.ShiftRepository;
import com.kizuna.shift.domain.ShiftStatus;
import com.kizuna.store.StoreShortNames;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.user.application.BusinessAudit;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
 * 実 PostgreSQL（本番の changelog）で、同じキャストの同じ枠（勤務日・開始・終了）のシフトが 1 行に限られ、作成・編集・承認のどの経路で 当たっても行を増やさず変えずに業務の
 * 409 で返ることを確かめる。
 */
@EnabledIfIntegration
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ShiftSlotIntegrationTest {
  private static final String DUPLICATE = "同じキャストの同じ日時のシフトが既に登録されています";
  private static final String DUPLICATE_ON_APPROVAL = "同じキャストの同じ日時のシフトが既に登録されているため承認できません";
  private static final LocalDate DATE = LocalDate.of(2030, 1, 2);
  private static final LocalTime TEN = LocalTime.of(10, 0);
  private static final LocalTime ELEVEN = LocalTime.of(11, 0);
  private static final LocalTime EIGHTEEN = LocalTime.of(18, 0);

  private AnnotationConfigApplicationContext context;
  private JdbcTemplate jdbc;
  private TransactionTemplate transactions;
  private RowLockProbe locks;
  private ShiftService shifts;
  private ShiftRequestService decisions;
  private long actor;

  @BeforeAll
  void connect() {
    context = new AnnotationConfigApplicationContext(Config.class);
    jdbc = new JdbcTemplate(context.getBean(DataSource.class));
    transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    locks = new RowLockProbe(jdbc, transactions);
    shifts = context.getBean(ShiftService.class);
    decisions = context.getBean(ShiftRequestService.class);
    actor =
        jdbc.queryForObject(
            "insert into t_users(email,display_name,user_type) values (?,'シフト担当','STAFF') returning id",
            Long.class,
            UUID.randomUUID() + "@example.test");
  }

  @AfterAll
  void close() {
    if (context != null) context.close();
  }

  @Test
  void aSecondCreateOfTheSameSlotIsADuplicateOfStartTimeWhateverTheStatus() {
    var cast = enroll();
    shifts.create(cast.store, create(cast, TEN, EIGHTEEN, ShiftStatus.TENTATIVE), actor);

    Throwable lost =
        catchThrowable(
            () ->
                shifts.create(
                    cast.store, create(cast, TEN, EIGHTEEN, ShiftStatus.CONFIRMED), actor));

    assertDuplicateOfStartTime(lost);
    assertThat(slots(cast)).isEqualTo(1);
  }

  /**
   * 作成は在籍行を {@code for update} で押さえてから書くので、並行の作成は在籍行で直列になり、敗者の挿入は勝者の確定後に一意制約へ当たる。
   * 事前照会が無いので、敗者は逐次の二度目と同じ応答を返す。
   */
  @Test
  void theLoserOfAConcurrentSameSlotCreateGetsTheSameDuplicate() throws Exception {
    var cast = enroll();

    Throwable lost =
        loserWhileHeld(
            () -> shifts.create(cast.store, create(cast, TEN, EIGHTEEN, null), actor),
            () -> shifts.create(cast.store, create(cast, TEN, EIGHTEEN, null), actor),
            "t_cast_enrollments");

    assertDuplicateOfStartTime(lost);
    assertThat(slots(cast)).isEqualTo(1);
  }

  @Test
  void movingAShiftIntoAnotherShiftsSlotIsADuplicateAndLeavesTheRowUnchanged() {
    var cast = enroll();
    shifts.create(cast.store, create(cast, TEN, EIGHTEEN, null), actor);
    String moved =
        shifts.create(cast.store, create(cast, ELEVEN, EIGHTEEN, null), actor).shift().getId();

    Throwable lost =
        catchThrowable(
            () ->
                shifts.update(
                    cast.store, moved, 0L, new ShiftPatch(null, null, TEN, null, null), actor));

    assertDuplicateOfStartTime(lost);
    assertThat(startTimeOf(moved)).isEqualTo("11:00:00");
    assertThat(versionOf(moved)).isZero();
  }

  /**
   * 時刻だけの編集も今のキャストの在籍行を押さえるので、敗者はシフトの行にも一意索引にも届く前に在籍行で待つ。
   * 枠を入れ替える編集同士が互いの未確定の行を一意索引で待ち合わないのは、この待ち場所による。
   */
  @Test
  void theLoserOfAConcurrentMoveIntoTheSameSlotGetsTheSameDuplicate() throws Exception {
    var cast = enroll();
    String moved =
        shifts.create(cast.store, create(cast, ELEVEN, EIGHTEEN, null), actor).shift().getId();

    Throwable lost =
        loserWhileHeld(
            () -> shifts.create(cast.store, create(cast, TEN, EIGHTEEN, null), actor),
            () ->
                shifts.update(
                    cast.store, moved, 0L, new ShiftPatch(null, null, TEN, null, null), actor),
            "t_cast_enrollments");

    assertDuplicateOfStartTime(lost);
    assertThat(startTimeOf(moved)).isEqualTo("11:00:00");
    assertThat(versionOf(moved)).isZero();
  }

  /** 別キャストからの付け替えも、行き先の在籍行で同じ枠の作成と直列になり、敗者は逐次の二度目と同じ応答を返す。 */
  @Test
  void theLoserOfAConcurrentReassignmentIntoTheSameSlotGetsTheSameDuplicate() throws Exception {
    var from = enroll();
    var to = enrollIn(from.store);
    String moved =
        shifts.create(from.store, create(from, TEN, EIGHTEEN, null), actor).shift().getId();

    Throwable lost =
        loserWhileHeld(
            () -> shifts.create(to.store, create(to, TEN, EIGHTEEN, null), actor),
            () ->
                shifts.update(
                    from.store, moved, 0L, new ShiftPatch(to.id, null, null, null, null), actor),
            "t_cast_enrollments");

    assertDuplicateOfStartTime(lost);
    assertThat(castOf(moved)).isEqualTo(from.id);
    assertThat(versionOf(moved)).isZero();
  }

  @Test
  void approvingASecondNewRequestForTheSameSlotIsAConflictAndLeavesItPending() {
    var cast = enroll();
    String first = request(cast, "NEW", null, TEN, EIGHTEEN);
    String second = request(cast, "NEW", null, TEN, EIGHTEEN);
    decisions.approve(cast.store, first, 0L, null, actor);

    Throwable lost = catchThrowable(() -> decisions.approve(cast.store, second, 0L, null, actor));

    assertConflictWithoutDetails(lost);
    assertThat(slots(cast)).isEqualTo(1);
    assertStillPending(second, null);
  }

  /** 承認も在籍行を {@code for update} で押さえるので、並行の承認は在籍行で直列になり、敗者は逐次の二件目と同じ応答を返す。 */
  @Test
  void theLoserOfAConcurrentSameSlotApprovalGetsTheSameConflict() throws Exception {
    var cast = enroll();
    String first = request(cast, "NEW", null, TEN, EIGHTEEN);
    String second = request(cast, "NEW", null, TEN, EIGHTEEN);

    Throwable lost =
        loserWhileHeld(
            () -> decisions.approve(cast.store, first, 0L, null, actor),
            () -> decisions.approve(cast.store, second, 0L, null, actor),
            "t_cast_enrollments");

    assertConflictWithoutDetails(lost);
    assertThat(slots(cast)).isEqualTo(1);
    assertStillPending(second, null);
  }

  @Test
  void approvingAChangeIntoAnOccupiedSlotIsAConflictAndLeavesBothUnchanged() {
    var cast = enroll();
    shifts.create(cast.store, create(cast, ELEVEN, EIGHTEEN, ShiftStatus.CONFIRMED), actor);
    String target =
        shifts
            .create(cast.store, create(cast, TEN, EIGHTEEN, ShiftStatus.CONFIRMED), actor)
            .shift()
            .getId();
    String change = request(cast, "CHANGE", target, ELEVEN, EIGHTEEN);

    Throwable lost = catchThrowable(() -> decisions.approve(cast.store, change, 0L, null, actor));

    assertConflictWithoutDetails(lost);
    assertThat(startTimeOf(target)).isEqualTo("10:00:00");
    assertThat(versionOf(target)).isZero();
    assertStillPending(change, target);
  }

  private static void assertDuplicateOfStartTime(Throwable lost) {
    assertThat(lost)
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("start_time", DUPLICATE)))
        .hasMessage(DUPLICATE);
  }

  private static void assertConflictWithoutDetails(Throwable lost) {
    assertThat(lost)
        .isExactlyInstanceOf(ConflictException.class)
        .hasMessage(DUPLICATE_ON_APPROVAL)
        .satisfies(e -> assertThat(((ConflictException) e).details()).isEmpty());
  }

  private void assertStillPending(String request, String shift) {
    assertThat(
            jdbc.queryForMap(
                "select status, shift_id, version from t_shift_requests where id=?", request))
        .containsEntry("status", "PENDING")
        .containsEntry("shift_id", shift)
        .containsEntry("version", 0L);
  }

  /** 勝者の書き込みを未確定のまま保ち、敗者を {@code blockedOn} を含む文で待たせてから勝者を確定させ、敗者が投げた例外を返す。 */
  private Throwable loserWhileHeld(Runnable winner, Runnable loser, String blockedOn)
      throws Exception {
    var written = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> held =
          pool.submit(
              () ->
                  transactions.executeWithoutResult(
                      status -> {
                        winner.run();
                        written.countDown();
                        await(release);
                      }));
      await(written);
      Future<?> lost = pool.submit(loser);
      try {
        assertThat(locks.awaitBlockedStatement()).contains(blockedOn);
      } finally {
        release.countDown();
      }
      held.get(10, TimeUnit.SECONDS);
      return catchThrowable(() -> lost.get(10, TimeUnit.SECONDS)).getCause();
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

  private record Cast(long store, String id) {}

  private Cast enroll() {
    return enrollIn(
        jdbc.queryForObject(
            "insert into t_stores(name,short_name,domain) values ('枠検証',?,?) returning id",
            Long.class,
            StoreShortNames.next(),
            UUID.randomUUID() + ".example.test"));
  }

  private Cast enrollIn(long store) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "insert into t_cast_enrollments(id,store_id,started_on) values (?,?,current_date)",
        id,
        store);
    return new Cast(store, id);
  }

  private static CreateShift create(Cast cast, LocalTime start, LocalTime end, ShiftStatus status) {
    return new CreateShift(cast.id, DATE, start, end, status, null);
  }

  /** 申請は提出の経路を通さずに置く。CHANGE の original_* は対象シフトの今の時間帯（10:00〜18:00）に合わせる。 */
  private String request(Cast cast, String type, String shift, LocalTime start, LocalTime end) {
    String id = UUID.randomUUID().toString();
    boolean change = "CHANGE".equals(type);
    jdbc.update(
        "insert into t_shift_requests(id,store_id,cast_id,request_type,shift_id,work_date,start_time,"
            + "end_time,original_work_date,original_start_time,original_end_time)"
            + " values (?,?,?,?,?,?,?,?,?,?,?)",
        id,
        cast.store,
        cast.id,
        type,
        shift,
        DATE,
        start,
        end,
        change ? DATE : null,
        change ? TEN : null,
        change ? EIGHTEEN : null);
    return id;
  }

  private long slots(Cast cast) {
    return jdbc.queryForObject(
        "select count(*) from t_shifts where cast_id=? and work_date=?", Long.class, cast.id, DATE);
  }

  private String startTimeOf(String shift) {
    return jdbc.queryForObject(
        "select start_time::text from t_shifts where id=?", String.class, shift);
  }

  private String castOf(String shift) {
    return jdbc.queryForObject("select cast_id from t_shifts where id=?", String.class, shift);
  }

  private long versionOf(String shift) {
    return jdbc.queryForObject("select version from t_shifts where id=?", Long.class, shift);
  }

  @Configuration
  @EnableTransactionManagement
  @EnableJpaRepositories(
      basePackageClasses = {
        ShiftRepository.class,
        CastEnrollmentRepository.class,
        StoreRepository.class
      })
  @Import({ShiftService.class, ShiftRequestService.class})
  static class Config extends LiquibaseSchemaJpaConfig {
    @Override
    protected Class<?> owner() {
      return ShiftSlotIntegrationTest.class;
    }

    /** 敗者は書き込みの flush で止まり、監査まで進まない。勝者の監査はこの検証の対象ではない。 */
    @Bean
    BusinessAudit businessAudit() {
      return mock(BusinessAudit.class);
    }

    /** 営業日の終了は判定しない（未終了と答える）。表示用の日付変更時刻も読まない。 */
    @Bean
    BusinessDateService businessDateService() {
      return mock(BusinessDateService.class);
    }
  }
}
