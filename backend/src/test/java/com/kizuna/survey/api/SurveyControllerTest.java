package com.kizuna.survey.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.receipt.once.Receipt;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.survey.application.SurveyReadService;
import com.kizuna.survey.application.SurveyService;
import com.kizuna.survey.application.SurveyViews.RevisionWritten;
import com.kizuna.survey.application.SurveyViews.Written;
import com.kizuna.survey.domain.SurveyCommand;
import com.kizuna.survey.domain.SurveyDefinition;
import com.kizuna.survey.domain.SurveyHistory;
import com.kizuna.survey.domain.SurveyRevision;
import com.kizuna.survey.domain.SurveySeries;
import com.kizuna.survey.domain.SurveyValues.Operation;
import com.kizuna.survey.domain.SurveyValues.QuestionType;
import com.kizuna.user.application.StoreScopeResolver;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** handler が X-Store-ID で名乗られた店舗をそのまま service へ渡すことの単体テスト。 */
@WebMvcTest({SurveyController.class, SurveyResponseController.class})
@Import({SurveyControllerTest.MethodSecurityConfig.class, StoreScopeHolder.class})
class SurveyControllerTest {

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  private static final Long STORE_ID = 7L;

  @Autowired private MockMvc mockMvc;

  @MockitoBean private SurveyService service;
  @MockitoBean private SurveyReadService reads;

  // CurrentStoreArgumentResolver（引数解決器）は @WebMvcTest に自動で取り込まれるため、
  // その依存もモックで満たす必要がある。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @BeforeEach
  void installStoreScope() {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE_ID)));
  }

  @Test
  @DisplayName("アンケート一覧は名乗られた店舗の id で service を呼ぶこと")
  void listPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(reads.list(any(), any(), any(), any(), any(), any()))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/surveys")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_SURVEY_VIEW")))
        .andExpect(status().isOk());

    verify(reads)
        .list(
            STORE_ID,
            PageRequest.of(0, 20, Sort.by(SurveySeries::getId)),
            null,
            null,
            null,
            "CREATED_DESC");
  }

  @Test
  @DisplayName("アンケート作成は名乗られた店舗の id で service を呼ぶこと")
  void createPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(service.write(eq(STORE_ID), eq(42L), any()))
        .thenReturn(
            new RevisionWritten(
                revision(),
                new Receipt(
                    "op",
                    Operation.DRAFT_CREATED.receiptName(),
                    "r1",
                    Map.of("committed_version", 0L),
                    false)));

    mockMvc
        .perform(
            post("/surveys")
                .header("X-Store-ID", STORE_ID.toString())
                .contentType("application/json")
                .content(
                    """
                    {"title":"利用後アンケート","questions":[{"question_key":"q1","type":"TEXT","prompt":"ご意見","required":true,"options":[]}],"dedupe_key":"create"}
                    """)
                .with(jwtUser(42L, "PERM_SURVEY_VIEW", "PERM_SURVEY_MANAGE")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.revision.id").value("r1"))
        .andExpect(jsonPath("$.revision.survey_id").value("s1"))
        .andExpect(jsonPath("$.operation.resource_id").value("r1"));

    verify(service).write(eq(STORE_ID), eq(42L), any(SurveyCommand.Create.class));
  }

  @Test
  @DisplayName("回答詳細は名乗られた店舗の id で service を呼ぶこと")
  void answerPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            get("/survey-responses/101")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_SURVEY_VIEW")))
        .andExpect(status().isOk());

    verify(service).answer(STORE_ID, "101");
  }

  @Test
  @DisplayName("改訂と回答の履歴は新しい順の Page で返すこと")
  void historiesArePagesNewestFirst() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<Pageable> revisions = ArgumentCaptor.forClass(Pageable.class);
    ArgumentCaptor<Pageable> answers = ArgumentCaptor.forClass(Pageable.class);
    when(reads.revisionHistory(eq(STORE_ID), eq("s1"), eq("r1"), revisions.capture()))
        .thenReturn(new PageImpl<>(List.of()));
    when(reads.answerHistory(eq(STORE_ID), eq("101"), answers.capture()))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/surveys/s1/revisions/r1/history")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_SURVEY_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));
    mockMvc
        .perform(
            get("/survey-responses/101/history")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_SURVEY_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    Sort newestFirst = Sort.by(Sort.Direction.DESC, SurveyHistory::getId);
    assertThat(revisions.getValue().getSort()).isEqualTo(newestFirst);
    assertThat(answers.getValue().getSort()).isEqualTo(newestFirst);
  }

  @Test
  @DisplayName("設問版と回答の一覧は Page で返し、範囲外のページを 400 にすること")
  void revisionAndAnswerListsArePages() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    ArgumentCaptor<Pageable> revisions = ArgumentCaptor.forClass(Pageable.class);
    when(reads.revisions(eq(STORE_ID), eq("s1"), revisions.capture()))
        .thenReturn(new PageImpl<>(List.of()));
    ArgumentCaptor<Pageable> answers = ArgumentCaptor.forClass(Pageable.class);
    when(reads.answers(
            eq(STORE_ID),
            eq("s1"),
            eq("r1"),
            answers.capture(),
            eq(null),
            eq(null),
            eq("RECEIVED_ASC")))
        .thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/surveys/s1/revisions")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_SURVEY_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));
    mockMvc
        .perform(
            get("/surveys/s1/revisions/r1/responses")
                .param("sort", "RECEIVED_ASC")
                .param("page", "2")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_SURVEY_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));
    mockMvc
        .perform(
            get("/surveys/s1/revisions")
                .param("page", "99999999")
                .param("size", "100")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_SURVEY_VIEW")))
        .andExpect(status().isBadRequest());

    assertThat(revisions.getValue())
        .isEqualTo(
            PageRequest.of(
                0,
                20,
                Sort.by(
                    Sort.Direction.DESC,
                    SurveyRevision::getRevisionNumber,
                    SurveyRevision::getId)));
    assertThat(answers.getValue().getPageNumber()).isEqualTo(2);
    assertThat(answers.getValue().getPageSize()).isEqualTo(20);
  }

  private static final List<String> ALL =
      List.of("PERM_SURVEY_VIEW", "PERM_SURVEY_MANAGE", "PERM_SURVEY_RECORD");

  private record Guarded(MockHttpServletRequestBuilder request, List<String> required) {}

  private static List<Guarded> guarded() {
    var view = List.of("PERM_SURVEY_VIEW");
    var manage = List.of("PERM_SURVEY_VIEW", "PERM_SURVEY_MANAGE");
    var record = List.of("PERM_SURVEY_VIEW", "PERM_SURVEY_RECORD");
    String revision = "/surveys/s1/revisions/r1";
    // 引数の解決は権限の判定より先なので、版を求める端点には If-Match を付けて権限の拒否まで届かせる
    String version = "\"0\"";
    return List.of(
        new Guarded(get("/surveys"), view),
        new Guarded(get("/surveys/s1"), view),
        new Guarded(get("/surveys/s1/revisions"), view),
        new Guarded(get(revision), view),
        new Guarded(get(revision + "/response-counts"), view),
        new Guarded(get(revision + "/responses"), view),
        new Guarded(get(revision + "/history"), view),
        new Guarded(get("/survey-responses/101"), view),
        new Guarded(get("/survey-responses/101/history"), view),
        new Guarded(post("/surveys"), manage),
        new Guarded(post("/surveys/s1/revisions"), manage),
        new Guarded(put(revision).header("If-Match", version), manage),
        new Guarded(post(revision + "/openings").header("If-Match", version), manage),
        new Guarded(post(revision + "/closures").header("If-Match", version), manage),
        new Guarded(post(revision + "/responses"), record),
        new Guarded(post("/survey-responses/101/withdrawals").header("If-Match", version), record),
        new Guarded(post("/survey-responses/101/corrections").header("If-Match", version), record));
  }

  @Test
  @DisplayName("どの端点も、必要な権限を一つでも欠く要求を 403 で拒み service を呼ばないこと")
  void everyEndpointRejectsACallerMissingARequiredPermission() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    for (var endpoint : guarded())
      for (var missing : endpoint.required())
        mockMvc
            .perform(
                endpoint
                    .request()
                    .with(holding(ALL.stream().filter(p -> !p.equals(missing)).toList()))
                    .header("X-Store-ID", STORE_ID.toString())
                    .contentType("application/json")
                    .content("{}"))
            .andExpect(status().isForbidden());

    verifyNoInteractions(service, reads);
  }

  private static RequestPostProcessor holding(List<String> permissions) {
    return jwtUser(42L, permissions.toArray(String[]::new));
  }

  private static SurveyRevision revision() {
    var series = SurveySeries.create(STORE_ID, 1L, "担当者");
    ReflectionTestUtils.setField(series, "id", "s1");
    var revision =
        SurveyRevision.draft(
            series,
            1,
            null,
            new SurveyDefinition(
                "利用後アンケート",
                List.of(
                    new SurveyDefinition.Question(
                        "q1", QuestionType.TEXT, "ご意見", true, List.of()))),
            1L,
            "担当者");
    ReflectionTestUtils.setField(revision, "id", "r1");
    return revision;
  }

  private static final String SID = "00000000-0000-7000-8000-000000000001";
  private static final String RID = "00000000-0000-7000-8000-000000000002";
  private static final String AID = "00000000-0000-7000-8000-000000000003";
  private static final String REVISION = "/surveys/" + SID + "/revisions/" + RID;
  private static final String ANSWER = "/survey-responses/" + AID;
  private static final String DEFINITION_BODY =
      "{\"title\":\"題名\",\"questions\":[{\"question_key\":\"q1\",\"type\":\"TEXT\",\"prompt\":\"設問\",\"required\":true,\"options\":[]}],\"dedupe_key\":\"k\"}";
  private static final String ACTION_BODY = "{\"reason\":\"理由\",\"dedupe_key\":\"k\"}";
  private static final String ANSWER_INPUT =
      "\"received_via\":\"PAPER\",\"received_at\":\"2026-01-01T00:00:00Z\",\"answers\":[{\"question_key\":\"q1\",\"text\":\"回答\"}],\"dedupe_key\":\"k\"}";
  private static final String CORRECTION_BODY = "{\"reason\":\"理由\"," + ANSWER_INPUT;
  private static final String RECEIVE_BODY = "{\"revision_version\":4," + ANSWER_INPUT;

  /** 既存の設問版・回答を URL で指す書き込み。If-Match の版が命令の版になる。 */
  private static List<MockHttpServletRequestBuilder> addressed() {
    return List.of(
        put(REVISION).content(DEFINITION_BODY),
        post(REVISION + "/openings").content(ACTION_BODY),
        post(REVISION + "/closures").content(ACTION_BODY),
        post(ANSWER + "/withdrawals").content(ACTION_BODY),
        post(ANSWER + "/corrections").content(CORRECTION_BODY));
  }

  private ResultActions write(MockHttpServletRequestBuilder request, String ifMatch)
      throws Exception {
    request
        .header("X-Store-ID", STORE_ID.toString())
        .contentType("application/json")
        .with(jwtUser(42L, ALL.toArray(String[]::new)));
    if (ifMatch != null) request.header("If-Match", ifMatch);
    return mockMvc.perform(request);
  }

  private static Written written() {
    return new RevisionWritten(
        revision(),
        new Receipt(
            "op",
            Operation.DRAFT_REPLACED.receiptName(),
            "r1",
            Map.of("committed_version", 0L),
            false));
  }

  @Test
  @DisplayName("設問版の差し替え・開始・終了と回答の取り下げ・訂正は、対象の版を If-Match で受け取り命令へ渡すこと")
  void addressedWritesTakeTheVersionFromIfMatch() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(service.write(eq(STORE_ID), eq(42L), any())).thenReturn(written());
    for (var request : addressed()) write(request, "\"5\"").andExpect(status().is2xxSuccessful());
    var commands = ArgumentCaptor.forClass(SurveyCommand.class);
    verify(service, times(5)).write(eq(STORE_ID), eq(42L), commands.capture());
    assertThat(commands.getAllValues())
        .extracting(
            command ->
                switch (command) {
                  case SurveyCommand.Replace c -> c.version();
                  case SurveyCommand.RevisionAction c -> c.version();
                  case SurveyCommand.Withdraw c -> c.version();
                  case SurveyCommand.Correct c -> c.version();
                  default -> -1L;
                })
        .containsOnly(5L);
  }

  @Test
  @DisplayName("If-Match の欠落は 428、形式違いは 400 で、service に届かないこと")
  void missingIfMatchIs428AndMalformedIs400() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    for (var request : addressed()) write(request, null).andExpect(status().is(428));
    for (var malformed : List.of("5", "W/\"5\"", "\"-1\"", "\"5\", \"6\""))
      for (var request : addressed()) write(request, malformed).andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("本文に残した対象の版は未知の項目として 400 になること")
  void addressedVersionLeftInTheBodyIsRejected() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    for (var request :
        List.of(
            put(REVISION).content(DEFINITION_BODY.replace("{", "{\"version\":5,")),
            post(REVISION + "/openings").content(ACTION_BODY.replace("{", "{\"version\":5,")),
            post(REVISION + "/closures").content(ACTION_BODY.replace("{", "{\"version\":5,")),
            post(ANSWER + "/withdrawals").content(ACTION_BODY.replace("{", "{\"version\":5,")),
            post(ANSWER + "/corrections")
                .content(CORRECTION_BODY.replace("{\"reason\"", "{\"version\":5,\"reason\""))))
      write(request, "\"5\"").andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("回答の受付は設問版の下への追加なので If-Match を求めず、設問版の版を本文から命令へ渡すこと")
  void receivingTakesTheRevisionVersionFromTheBodyWithoutIfMatch() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(service.write(eq(STORE_ID), eq(42L), any())).thenReturn(written());
    write(post(REVISION + "/responses").content(RECEIVE_BODY), null)
        .andExpect(status().isCreated());
    var command = ArgumentCaptor.forClass(SurveyCommand.Receive.class);
    verify(service).write(eq(STORE_ID), eq(42L), command.capture());
    assertThat(command.getValue().version()).isEqualTo(4L);
  }
}
