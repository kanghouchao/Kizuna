package com.kizuna.remuneration.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.kizuna.cast.remuneration.RemunerationPersonLookup;
import com.kizuna.order.remuneration.OrderRemunerationFacts;
import com.kizuna.receipt.once.Committed;
import com.kizuna.receipt.once.OperationReceipts;
import com.kizuna.receipt.once.Receipt;
import com.kizuna.receipt.once.ReceiptKey;
import com.kizuna.remuneration.api.dto.RemunerationRequests.BonusCreateRequest;
import com.kizuna.remuneration.api.me.SelfRemunerationStatementController;
import com.kizuna.remuneration.api.me.SelfStatementAcceptanceController;
import com.kizuna.remuneration.application.RemunerationManagementService;
import com.kizuna.remuneration.application.RemunerationStatementService;
import com.kizuna.remuneration.application.StatementAcceptanceService;
import com.kizuna.remuneration.application.StatementContents;
import com.kizuna.remuneration.domain.BonusAward;
import com.kizuna.remuneration.domain.GuaranteeState;
import com.kizuna.remuneration.domain.GuaranteeTerm;
import com.kizuna.remuneration.domain.GuaranteeTimeline;
import com.kizuna.remuneration.domain.RemunerationChange;
import com.kizuna.remuneration.domain.RemunerationChangeRepository;
import com.kizuna.remuneration.domain.StatementAcceptance;
import com.kizuna.remuneration.domain.StatementAcceptanceRepository;
import com.kizuna.remuneration.infrastructure.RemunerationRecords;
import com.kizuna.settings.application.BusinessDateService;
import com.kizuna.settings.application.SystemConfigService;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.persistence.StoreScopedEntity;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.shift.remuneration.AttendanceFacts;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.application.StoreScopeResolver;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;

@WebMvcTest({
  GuaranteeController.class,
  BonusController.class,
  RemunerationStatementController.class,
  SelfRemunerationStatementController.class,
  SelfStatementAcceptanceController.class
})
@Import({
  RemunerationControllerTest.Security.class,
  RemunerationStatementService.class,
  RemunerationManagementService.class,
  StatementContents.class,
  StatementAcceptanceService.class,
  StoreScopeHolder.class
})
class RemunerationControllerTest {
  private static final long USER_ID = 12L;

  private static RequestPostProcessor person() {
    return jwtUser(
        USER_ID,
        "PERM_ORDER_MANAGE",
        "PERM_REMUNERATION_VIEW",
        "PERM_GUARANTEE_MANAGE",
        "PERM_BONUS_AWARD",
        "PERM_REMUNERATION_CORRECT",
        "ROLE_CAST");
  }

  @TestConfiguration
  @EnableMethodSecurity
  static class Security {}

  @Autowired MockMvc mvc;
  @MockitoBean RemunerationRecords records;
  @MockitoBean RemunerationChangeRepository changes;
  @MockitoBean StatementAcceptanceRepository acceptances;
  @MockitoBean RemunerationPersonLookup people;
  @MockitoBean OrderRemunerationFacts orders;
  @MockitoBean AttendanceFacts attendances;
  @MockitoBean BusinessDateService dates;
  @MockitoBean BusinessAudit audit;
  @MockitoBean SystemConfigService settings;
  @MockitoBean StoreExistenceCheck stores;
  @MockitoBean StoreScopeResolver storeScopeResolver;
  @MockitoBean PlatformTransactionManager transactions;
  @MockitoBean OperationReceipts operations;
  private static final LocalDate DAY = LocalDate.of(2026, 9, 30);

  @BeforeEach
  void setup() {
    when(stores.exists(anyLong())).thenReturn(true);
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(1L, 7L)));
    when(people.require(1L, 34L))
        .thenReturn(new RemunerationPersonLookup.Person(34L, "本人", "過去在籍店舗"));
    when(people.require(1L, 999L)).thenThrow(new NotFoundException("見つかりません"));
    when(people.self(12L)).thenReturn(34L);
    when(orders.basis(eq(1L), eq(34L), any(), any()))
        .thenReturn(List.of(new OrderRemunerationFacts.Basis(DAY, "o1", 7000, false)));
    when(orders.orders(eq(1L), eq(34L), any(), any())).thenReturn(new PageImpl<>(List.of()));
    when(attendances.between(eq(1L), eq(34L), any(), any()))
        .thenReturn(
            List.of(
                new AttendanceFacts.Interval(
                    DAY, DAY.atTime(20, 0), DAY.plusDays(1).atTime(0, 0))));
    when(records.activeTerms(1L, 34L))
        .thenReturn(List.of(new GuaranteeTerm(34L, DAY, GuaranteeState.ACTIVE, 10000L, "日額")));
    var bonus = BonusAward.builder().personId(34L).date(DAY).amount(2000).reason("指名").build();
    ReflectionTestUtils.setField(bonus, "id", "b1");
    when(records.activeBonuses(eq(1L), eq(34L), any(), any())).thenReturn(List.of(bonus));
    when(records.bonuses(eq(1L), eq(34L), any(), any(), any()))
        .thenReturn(new PageImpl<>(List.of()));
    when(dates.currentBusinessDate()).thenReturn(DAY);
    when(operations.once(any(), anyString(), any(), any()))
        .thenAnswer(
            call -> {
              Committed committed = call.<Supplier<Committed>>getArgument(2).get();
              return call.<Function<Receipt, Object>>getArgument(3)
                  .apply(
                      new Receipt(
                          "r",
                          committed.operation(),
                          committed.targetId(),
                          committed.facts(),
                          false));
            });
  }

  @ParameterizedTest
  @ValueSource(strings = {"/remuneration-statements", "/me/remuneration-statements"})
  void safeStatementUsesDailyTopUpAndAuthenticatedPerson(String path) throws Exception {
    mvc.perform(
            get(path)
                .with(person())
                .header("X-Store-ID", "1")
                .param("store_id", "1")
                .param("person_id", "34")
                .param("month", "2026-09"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.order_total").value(7000))
        .andExpect(jsonPath("$.guarantee_total").value(3000))
        .andExpect(jsonPath("$.bonus_total").value(2000))
        .andExpect(jsonPath("$.total").value(12000))
        .andExpect(jsonPath("$.actor_id").doesNotExist());
  }

  @Test
  void guaranteeListReadsTheNamedStore() throws Exception {
    when(people.require(7L, 34L)).thenReturn(new RemunerationPersonLookup.Person(34L, "本人", "七号店"));
    when(records.timeline(7L, 34L)).thenReturn(Optional.empty());
    when(records.terms(eq(7L), eq(34L), any())).thenReturn(new PageImpl<>(List.of()));
    mvc.perform(
            get("/remuneration-guarantees")
                .with(person())
                .header("X-Store-ID", "7")
                .param("person_id", "34"))
        .andExpect(status().isOk());
    verify(people).require(7L, 34L);
    verify(records).terms(eq(7L), eq(34L), any());
  }

  @Test
  void bonusCreationPassesTheReceiptAndStampsEveryRowInTheNamedStore() throws Exception {
    when(people.require(7L, 34L)).thenReturn(new RemunerationPersonLookup.Person(34L, "本人", "七号店"));
    doAnswer(
            invocation -> {
              Object row = invocation.getArgument(0);
              ReflectionTestUtils.setField(row, "id", "new");
              ReflectionTestUtils.setField(row, "version", 0L);
              if (row instanceof BonusAward bonus)
                when(records.findBonus(7L, "new")).thenReturn(Optional.of(bonus));
              return null;
            })
        .when(records)
        .persist(any());
    mvc.perform(
            post("/bonus-awards")
                .with(person())
                .header("X-Store-ID", "7")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"person_id\":34,\"award_date\":\"2026-09-30\",\"amount\":1000,\"reason\":\"付与\",\"request_id\":\"37caf776-d07e-418d-ad80-75c88de60480\"}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.bonus.id").value("new"))
        .andExpect(jsonPath("$.change_id").value("new"));
    var requestId = UUID.fromString("37caf776-d07e-418d-ad80-75c88de60480");
    verify(operations)
        .once(
            eq(new ReceiptKey(7L, 12L, requestId.toString())),
            eq(new BonusCreateRequest(34L, DAY, 1000, "付与", requestId).command().fingerprint()),
            any(),
            any());
    var persisted = ArgumentCaptor.forClass(Object.class);
    verify(records, times(2)).persist(persisted.capture());
    assertThat(persisted.getAllValues())
        .hasExactlyElementsOfTypes(BonusAward.class, RemunerationChange.class);
    assertThat(persisted.getAllValues())
        .allSatisfy(row -> assertThat(((StoreScopedEntity) row).getStoreId()).isEqualTo(7L));
  }

  private static final String PAST_GUARANTEE =
      "{\"person_id\":34,\"effective_from\":\"2026-09-30\",\"state\":\"ACTIVE\",\"daily_amount\":10000,\"reason\":\"日額\",\"expected_version\":0,\"request_id\":\"37caf776-d07e-418d-ad80-75c88de60480\"}";

  @Test
  void pastDatedGuaranteeIsRefusedWithoutCorrectionPermission() throws Exception {
    when(dates.currentBusinessDate()).thenReturn(DAY.plusDays(1));
    mvc.perform(
            post("/remuneration-guarantees")
                .with(
                    jwtUser(
                        USER_ID,
                        "PERM_ORDER_MANAGE",
                        "PERM_REMUNERATION_VIEW",
                        "PERM_GUARANTEE_MANAGE"))
                .header("X-Store-ID", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(PAST_GUARANTEE))
        .andExpect(status().isForbidden());
    verify(records, times(0)).persist(any());
  }

  @Test
  void pastDatedGuaranteeIsRegisteredWithCorrectionPermission() throws Exception {
    when(dates.currentBusinessDate()).thenReturn(DAY.plusDays(1));
    when(records.lockedTimeline(1L, 34L)).thenReturn(new GuaranteeTimeline(34L));
    when(records.activeTerms(1L, 34L)).thenReturn(List.of());
    doAnswer(
            invocation -> {
              Object row = invocation.getArgument(0);
              ReflectionTestUtils.setField(row, "id", "new");
              ReflectionTestUtils.setField(row, "version", 0L);
              if (row instanceof GuaranteeTerm term)
                when(records.findTerm(1L, "new")).thenReturn(Optional.of(term));
              return null;
            })
        .when(records)
        .persist(any());
    mvc.perform(
            post("/remuneration-guarantees")
                .with(person())
                .header("X-Store-ID", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(PAST_GUARANTEE))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.guarantee.id").value("new"));
  }

  private String acceptableDigest() throws Exception {
    when(dates.currentBusinessDate()).thenReturn(DAY.plusDays(1));
    when(dates.hasEnded(DAY)).thenReturn(true);
    var body =
        mvc.perform(
                get("/me/remuneration-statements")
                    .with(person())
                    .param("store_id", "1")
                    .param("month", "2026-09"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.days[29].acceptance_state").value("NOT_ACCEPTED"))
            .andExpect(jsonPath("$.days[29].latest_acceptance").doesNotExist())
            .andExpect(jsonPath("$.days[0].acceptance_state").value("NOT_ACCEPTABLE"))
            .andExpect(jsonPath("$.days[0].not_acceptable_reason").value("ALL_ZERO"))
            .andExpect(jsonPath("$.days[0].content_digest").doesNotExist())
            .andExpect(jsonPath("$.accepted_days").value(0))
            .andExpect(jsonPath("$.acceptable_days").value(1))
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(body, "$.days[29].content_digest");
  }

  private ResultActions accept(String digest) throws Exception {
    return accept(digest, person());
  }

  private ResultActions accept(String digest, RequestPostProcessor user) throws Exception {
    return mvc.perform(
        post("/me/statement-acceptances")
            .with(user)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"store_id\":1,\"business_date\":\"2026-09-30\",\"content_digest\":\""
                    + digest
                    + "\"}"));
  }

  @Test
  void acceptanceCreatesOnceAndThenReturnsTheSameRow() throws Exception {
    String digest = acceptableDigest();
    when(acceptances.saveAndFlush(any()))
        .thenAnswer(
            call -> {
              StatementAcceptance row = call.getArgument(0);
              ReflectionTestUtils.setField(row, "id", "acc");
              when(acceptances.findByStoreIdAndPersonIdAndBusinessDateAndContentDigest(
                      1L, 34L, DAY, digest))
                  .thenReturn(Optional.of(row));
              return row;
            });
    accept(digest)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").value("acc"))
        .andExpect(jsonPath("$.order_amount").value(7000))
        .andExpect(jsonPath("$.guarantee_amount").value(3000))
        .andExpect(jsonPath("$.bonus_amount").value(2000))
        .andExpect(jsonPath("$.content").doesNotExist())
        .andExpect(jsonPath("$.person_id").doesNotExist());
    accept(digest).andExpect(status().isOk()).andExpect(jsonPath("$.id").value("acc"));
    verify(acceptances, times(1)).saveAndFlush(any());
    verify(audit, times(1))
        .record(
            eq(USER_ID),
            eq(1L),
            eq("STATEMENT_ACCEPTED"),
            eq("STATEMENT_ACCEPTANCE"),
            eq("acc"),
            eq(null),
            eq(null),
            eq(Map.of()),
            eq(
                Map.of(
                    "order_amount", "7000",
                    "guarantee_amount", "3000",
                    "bonus_amount", "2000",
                    "total", "12000")));
  }

  @Test
  void acceptanceOfOtherContentIsAConflictAndAnOpenDayIsRefused() throws Exception {
    acceptableDigest();
    accept("a".repeat(64)).andExpect(status().isConflict());
    when(dates.hasEnded(DAY)).thenReturn(false);
    accept("a".repeat(64)).andExpect(status().isBadRequest());
    verify(acceptances, times(0)).saveAndFlush(any());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"business_date\":\"2026-09-30\",\"content_digest\":\"%s\"}",
        "{\"store_id\":1,\"content_digest\":\"%s\"}",
        "{\"store_id\":1,\"business_date\":\"2026-09-30\",\"content_digest\":\"ABC\"}"
      })
  void malformedAcceptanceIsRejected(String body) throws Exception {
    mvc.perform(
            post("/me/statement-acceptances")
                .with(person())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.formatted("a".repeat(64))))
        .andExpect(status().isBadRequest());
  }

  @Test
  void staffCannotAcceptOnBehalfOfThePerson() throws Exception {
    accept(
            "a".repeat(64),
            jwtUser(
                USER_ID,
                "PERM_ORDER_MANAGE",
                "PERM_REMUNERATION_VIEW",
                "PERM_REMUNERATION_CORRECT"))
        .andExpect(status().isForbidden());
    verify(acceptances, times(0)).saveAndFlush(any());
  }

  @Test
  void selfCannotSelectAnotherPerson() throws Exception {
    mvc.perform(
            get("/me/remuneration-statements")
                .with(person())
                .param("store_id", "1")
                .param("person_id", "999")
                .param("month", "2026-09"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.person_id").value(34));
  }

  @ParameterizedTest
  @ValueSource(strings = {"/remuneration-statements", "/remuneration-guarantees", "/bonus-awards"})
  void allPersonReadsCheckHistoricalStoreRelation(String path) throws Exception {
    mvc.perform(
            get(path)
                .with(person())
                .header("X-Store-ID", "1")
                .param("person_id", "999")
                .param("month", "2026-09"))
        .andExpect(status().isNotFound());
  }

  @Test
  void allResourceOperationsCheckTargetPersonsStoreRelation() throws Exception {
    var bonus = new BonusAward(999L, DAY, 1000, "付与");
    var term = new GuaranteeTerm(999L, DAY, GuaranteeState.ACTIVE, 10000L, "日額");
    when(records.bonus(1L, "b")).thenReturn(bonus);
    when(records.term(1L, "g")).thenReturn(term);
    for (String base : List.of("/bonus-awards/b", "/remuneration-guarantees/g")) {
      mvc.perform(get(base + "/changes").with(person()).header("X-Store-ID", "1"))
          .andExpect(status().isNotFound());
      String correction =
          base.contains("bonus-awards")
              ? "\"award_date\":\"2026-09-30\",\"amount\":1000"
              : "\"effective_from\":\"2026-09-30\",\"state\":\"ACTIVE\",\"daily_amount\":10000";
      mvc.perform(
              post(base + "/corrections")
                  .with(person())
                  .header("X-Store-ID", "1")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      "{"
                          + correction
                          + ",\"reason\":\"条件\",\"correction_reason\":\"訂正\",\"expected_version\":0,\"request_id\":\"37caf776-d07e-418d-ad80-75c88de60480\"}"))
          .andExpect(status().isNotFound());
      mvc.perform(
              post(base + "/cancellation")
                  .with(person())
                  .header("X-Store-ID", "1")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      "{\"reason\":\"取消\",\"expected_version\":0,\"request_id\":\"37caf776-d07e-418d-ad80-75c88de60480\"}"))
          .andExpect(status().isNotFound());
    }
  }

  @Test
  void orderPermissionDoesNotGrantNewMoneyReads() throws Exception {
    mvc.perform(
            get("/remuneration-statements")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE"))
                .header("X-Store-ID", "1")
                .param("person_id", "34")
                .param("month", "2026-09"))
        .andExpect(status().isForbidden());
  }

  @Test
  void readingDoesNotGrantBonusWrite() throws Exception {
    mvc.perform(
            post("/bonus-awards")
                .with(jwtUser(USER_ID, "PERM_ORDER_MANAGE", "PERM_REMUNERATION_VIEW"))
                .header("X-Store-ID", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"person_id\":34,\"award_date\":\"2026-09-30\",\"amount\":1000,\"reason\":\"付与\",\"request_id\":\"37caf776-d07e-418d-ad80-75c88de60480\"}"))
        .andExpect(status().isForbidden());
  }

  @ParameterizedTest
  @ValueSource(strings = {"/remuneration-statements", "/remuneration-guarantees", "/bonus-awards"})
  void crossStoreViewerDoesNotReachStoreOnlyReads(String path) throws Exception {
    mvc.perform(
            get(path)
                .with(jwtUser(USER_ID, "PERM_ORDER_SET_VIEW", "PERM_REMUNERATION_VIEW"))
                .header("X-Store-ID", "1")
                .param("person_id", "34")
                .param("month", "2026-09"))
        .andExpect(status().isForbidden());
  }

  @Test
  void statementPagesAreBoundSeparatelyAndOutOfRangeValuesAreNormalized() throws Exception {
    var orderPage = ArgumentCaptor.forClass(Pageable.class);
    var bonusPage = ArgumentCaptor.forClass(Pageable.class);
    when(orders.orders(eq(1L), eq(34L), any(), orderPage.capture()))
        .thenReturn(new PageImpl<>(List.of()));
    when(records.bonuses(eq(1L), eq(34L), any(), any(), bonusPage.capture()))
        .thenReturn(new PageImpl<>(List.of()));
    mvc.perform(
            get("/remuneration-statements")
                .with(person())
                .header("X-Store-ID", "1")
                .param("person_id", "34")
                .param("month", "2026-09")
                .param("order_page", "2")
                .param("order_size", "0")
                .param("bonus_page", "-1")
                .param("bonus_size", "101"))
        .andExpect(status().isOk());
    assertThat(orderPage.getValue().getPageNumber()).isEqualTo(2);
    assertThat(orderPage.getValue().getPageSize()).isEqualTo(20);
    assertThat(bonusPage.getValue().getPageNumber()).isZero();
    assertThat(bonusPage.getValue().getPageSize()).isEqualTo(100);

    mvc.perform(
            get("/remuneration-statements")
                .with(person())
                .header("X-Store-ID", "1")
                .param("person_id", "34")
                .param("month", "2026-09")
                .param("bonus_page", "99999999")
                .param("bonus_size", "100"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void bonusListIsAPageWithTheDefaultPaging() throws Exception {
    var pageable = ArgumentCaptor.forClass(Pageable.class);
    when(records.bonuses(eq(1L), eq(34L), any(), any(), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of()));
    mvc.perform(
            get("/bonus-awards")
                .with(person())
                .header("X-Store-ID", "1")
                .param("person_id", "34")
                .param("month", "2026-09"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));
    assertThat(pageable.getValue().getPageNumber()).isZero();
    assertThat(pageable.getValue().getPageSize()).isEqualTo(20);
  }

  @Test
  void changeHistoriesArePagesNewestFirst() throws Exception {
    when(records.bonus(1L, "b")).thenReturn(new BonusAward(34L, DAY, 1000, "付与"));
    when(records.term(1L, "g"))
        .thenReturn(new GuaranteeTerm(34L, DAY, GuaranteeState.ACTIVE, 10000L, "日額"));
    var pageable = ArgumentCaptor.forClass(Pageable.class);
    when(changes.findByStoreIdAndResourceTypeAndResourceId(
            eq(1L), any(), any(), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of()));
    for (String base : List.of("/bonus-awards/b", "/remuneration-guarantees/g"))
      mvc.perform(get(base + "/changes").with(person()).header("X-Store-ID", "1"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.page.total_elements").value(0));
    verify(changes).findByStoreIdAndResourceTypeAndResourceId(eq(1L), eq("BONUS"), eq("b"), any());
    verify(changes)
        .findByStoreIdAndResourceTypeAndResourceId(eq(1L), eq("GUARANTEE"), eq("g"), any());
    assertThat(pageable.getAllValues())
        .allSatisfy(
            p ->
                assertThat(p.getSort())
                    .isEqualTo(
                        Sort.by(
                            Sort.Direction.DESC,
                            RemunerationChange::getCreatedAt,
                            RemunerationChange::getId)));
  }
}
