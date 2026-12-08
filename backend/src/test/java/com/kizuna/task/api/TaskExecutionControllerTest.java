package com.kizuna.task.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.audit.recording.AuditActor;
import com.kizuna.shared.config.AppProperties;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.task.application.TaskLifecycle;
import com.kizuna.task.application.TaskOptions;
import com.kizuna.task.application.TaskQuery;
import com.kizuna.task.domain.ExecutionAttempt;
import com.kizuna.task.execution.ExecutionResult;
import com.kizuna.task.execution.TaskCommand;
import com.kizuna.task.execution.TaskExecutor;
import com.kizuna.user.application.ActorIdentityService;
import com.kizuna.user.application.StoreScopeResolver;
import com.kizuna.user.domain.User;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 実行履歴が開始の新しい順を既定の並びとして Page で返し、実行の記録に解決した実行者を渡すことの単体テスト。 */
@WebMvcTest(TaskExecutionController.class)
@Import({TaskExecutionControllerTest.MethodSecurityConfig.class, StoreScopeHolder.class})
class TaskExecutionControllerTest {

  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  @Autowired private MockMvc mockMvc;

  @MockitoBean private TaskExecutor executor;
  @MockitoBean private TaskOptions options;
  @MockitoBean private TaskLifecycle lifecycle;
  @MockitoBean private TaskQuery query;
  @MockitoBean private ActorIdentityService identities;
  @MockitoBean private AppProperties properties;
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean private StoreScopeResolver storeScopeResolver;

  @Test
  @DisplayName("実行履歴は開始の新しい順を既定の並びとして query を呼び、Page で返すこと")
  void listIsAPageNewestFirst() throws Exception {
    var pageable = ArgumentCaptor.forClass(Pageable.class);
    when(query.list(pageable.capture()))
        .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 50), 0));

    mockMvc
        .perform(get("/task-executions").with(jwtUser(9L, "PERM_TASK_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(pageable.getValue().getPageSize()).isEqualTo(50);
    assertThat(pageable.getValue().getSort())
        .isEqualTo(
            Sort.by(Sort.Direction.DESC, ExecutionAttempt::getStartedAt, ExecutionAttempt::getId));
  }

  @Test
  @DisplayName("どのサービス ID の店舗集合にも入っていない店舗を、呼び出し側の店舗集合で絞って id と名前で返すこと")
  void uncoveredStoresAreListedWithinTheCallerScope() throws Exception {
    var scope = new StoreScope(Set.of(3L));
    when(storeScopeResolver.resolve(any())).thenReturn(scope);
    when(options.uncoveredStores(scope))
        .thenReturn(List.of(new TaskOptions.UncoveredStore(3L, "新店")));

    mockMvc
        .perform(get("/task-executions/uncovered-stores").with(jwtUser(9L, "PERM_TASK_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].id").value(3))
        .andExpect(jsonPath("$[0].name").value("新店"));
  }

  @Test
  @DisplayName("店舗集合を解決できなければ未登録の店舗を返さず 403 にすること")
  void uncoveredStoresWithoutAScopeAreForbidden() throws Exception {
    mockMvc
        .perform(get("/task-executions/uncovered-stores").with(jwtUser(9L, "PERM_TASK_MANAGE")))
        .andExpect(status().isForbidden());

    verify(options, never()).uncoveredStores(any());
  }

  @Test
  @DisplayName("どの端点も、処理の管理権限を欠く要求を 403 で拒み、何も読まず実行もしないこと")
  void everyEndpointRequiresTaskManage() throws Exception {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(3L)));
    var other = jwtUser(9L, "PERM_TASK_EXECUTE", "PERM_AUDIT_VIEW");
    String reason = "{\"reason\":\"確認\"}";
    String execution =
        "{\"task_name\":\"NOTIFICATION_DELIVER\",\"logical_key\":\"k\",\"service_user_id\":10,"
            + "\"period_start\":\"2026-10-07\",\"period_end\":\"2026-10-07\"}";
    for (var request :
        List.of(
            get("/task-executions"),
            get("/task-executions/service-identities"),
            get("/task-executions/task-types"),
            get("/task-executions/uncovered-stores"),
            get("/task-executions/1"),
            post("/task-executions").contentType(MediaType.APPLICATION_JSON).content(execution),
            post("/task-executions/1/retries")
                .header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content(reason),
            post("/task-executions/1/interruption")
                .header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content(reason)))
      mockMvc.perform(request.with(other)).andExpect(status().isForbidden());

    verifyNoInteractions(executor, options, lifecycle, query, identities);
  }

  @Test
  @DisplayName("実行主体の候補は名前順の Page で返し、範囲外のページを 400 にすること")
  void candidatesArePagesInNameOrder() throws Exception {
    var candidates = ArgumentCaptor.forClass(Pageable.class);
    when(options.candidates(eq("SERVICE_IDENTITY_CHECK"), candidates.capture()))
        .thenReturn(new PageImpl<>(List.of()));
    var auth = jwtUser(9L, "PERM_TASK_MANAGE");

    mockMvc
        .perform(get("/task-executions/service-identities").with(auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));
    mockMvc
        .perform(
            get("/task-executions/service-identities")
                .param("page", "99999999")
                .param("size", "100")
                .with(auth))
        .andExpect(status().isBadRequest());

    assertThat(candidates.getValue())
        .isEqualTo(PageRequest.of(0, 20, Sort.by(User::getDisplayName, User::getId)));
  }

  @Test
  @DisplayName("実行要求を処理条件のとおりに渡し、店舗の指定を受け付けないこと")
  void executeBindsTheCommandAndRejectsAStore() throws Exception {
    var command = ArgumentCaptor.forClass(TaskCommand.class);
    var auth = jwtUser(9L, "PERM_TASK_MANAGE");
    String body =
        "{\"task_name\":\"NOTIFICATION_DELIVER\",\"logical_key\":\"k\",\"service_user_id\":10,"
            + "\"period_start\":\"2026-10-07\",\"period_end\":\"2026-10-07\"%s}";

    var day = LocalDate.of(2026, 10, 7);
    var execution = execution(1L, "SUCCEEDED", 0L);
    var actor = new AuditActor(9L, "STAFF", "運用担当");
    when(identities.requireActor(9L)).thenReturn(actor);
    when(executor.execute(any(), eq(actor)))
        .thenReturn(new TaskExecutor.Submission(execution, true));

    mockMvc
        .perform(
            post("/task-executions")
                .with(auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.formatted("")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.execution.id").value(1))
        .andExpect(jsonPath("$.execution.task_name").value("NOTIFICATION_DELIVER"))
        .andExpect(jsonPath("$.execution.store_id").doesNotExist());
    verify(executor).execute(command.capture(), eq(actor));
    assertThat(command.getValue())
        .isEqualTo(new TaskCommand("NOTIFICATION_DELIVER", "k", 10L, day, day));

    mockMvc
        .perform(
            post("/task-executions")
                .with(auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.formatted(",\"store_id\":\"1\"")))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("中断の記録で実行中の処理が行を押さえていれば、423 と Retry-After: 1 で返し details を付けないこと")
  void interruptOnALockedExecutionIsReportedAsLocked() throws Exception {
    var actor = new AuditActor(9L, "STAFF", "運用担当");
    when(identities.requireActor(9L)).thenReturn(actor);
    when(properties.getTasks()).thenReturn(new AppProperties.Tasks());
    when(lifecycle.interrupt(eq(1L), eq(0L), eq("確認"), eq(actor), anyInt()))
        .thenThrow(new CannotAcquireLockException("locked"));

    mockMvc
        .perform(
            post("/task-executions/1/interruption")
                .header("If-Match", "\"0\"")
                .with(jwtUser(9L, "PERM_TASK_MANAGE"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"確認\"}"))
        .andExpect(status().isLocked())
        .andExpect(header().string("Retry-After", "1"))
        .andExpect(jsonPath("$.error").value("処理が実行中のため中断として記録できません"))
        .andExpect(jsonPath("$.details").doesNotExist());
  }

  private static ExecutionResult execution(Long id, String status, Long version) {
    var day = LocalDate.of(2026, 10, 7);
    return new ExecutionResult(
        id,
        2L,
        1,
        null,
        "NOTIFICATION_DELIVER",
        "k",
        10L,
        "通知主体",
        day,
        day,
        "MANUAL",
        null,
        "初回実行",
        status,
        null,
        null,
        null,
        null,
        version);
  }

  /** 再試行・中断。版を If-Match で受ける端点の、If-Match を除いた要求。 */
  private static List<MockHttpServletRequestBuilder> actions() {
    var reason = "{\"reason\":\"確認\"}";
    return List.of(
        post("/task-executions/1/retries").contentType(MediaType.APPLICATION_JSON).content(reason),
        post("/task-executions/1/interruption")
            .contentType(MediaType.APPLICATION_JSON)
            .content(reason));
  }

  @Test
  @DisplayName("一覧と詳細は、操作の対象にする試行の版を version で返すこと")
  void listAndDetailCarryTheAttemptVersion() throws Exception {
    when(query.list(any()))
        .thenReturn(new PageImpl<>(List.of(execution(1L, "FAILED", 3L)), PageRequest.of(0, 50), 1));
    when(lifecycle.get(1L)).thenReturn(execution(1L, "FAILED", 3L));
    var auth = jwtUser(9L, "PERM_TASK_MANAGE");

    mockMvc
        .perform(get("/task-executions").with(auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].version").value(3));
    mockMvc
        .perform(get("/task-executions/1").with(auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.execution.version").value(3));
  }

  @Test
  @DisplayName("再試行と中断は、If-Match が無ければ 428、形が誤っていれば 400 で、実行も記録もしないこと")
  void actionsRequireAWellFormedIfMatch() throws Exception {
    var auth = jwtUser(9L, "PERM_TASK_MANAGE");
    for (var request : actions())
      mockMvc
          .perform(request.with(auth))
          .andExpect(status().isPreconditionRequired())
          .andExpect(jsonPath("$.error").isNotEmpty());
    for (var malformed : List.of("3", "W/\"3\"", "\"-1\"", "*"))
      for (var request : actions())
        mockMvc
            .perform(request.header("If-Match", malformed).with(auth))
            .andExpect(status().isBadRequest());

    verifyNoInteractions(executor, lifecycle);
  }

  @Test
  @DisplayName("再試行と中断は、本文に版を受け付けず 400 で拒むこと")
  void actionsRejectAVersionInTheBody() throws Exception {
    var auth = jwtUser(9L, "PERM_TASK_MANAGE");
    for (var path : List.of("/task-executions/1/retries", "/task-executions/1/interruption"))
      mockMvc
          .perform(
              post(path)
                  .header("If-Match", "\"3\"")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"version\":3,\"reason\":\"確認\"}")
                  .with(auth))
          .andExpect(status().isBadRequest());

    verifyNoInteractions(executor, lifecycle);
  }

  @Test
  @DisplayName("再試行は If-Match の版と理由を渡して 201 で、中断は 200 で結果を返すこと")
  void actionsPassTheIfMatchVersion() throws Exception {
    var actor = new AuditActor(9L, "STAFF", "運用担当");
    when(identities.requireActor(9L)).thenReturn(actor);
    when(properties.getTasks()).thenReturn(new AppProperties.Tasks());
    when(executor.retry(1L, 3L, "確認", actor)).thenReturn(execution(5L, "SUCCEEDED", 1L));
    when(lifecycle.interrupt(eq(1L), eq(3L), eq("確認"), eq(actor), anyInt()))
        .thenReturn(execution(1L, "INTERRUPTED", 4L));
    var auth = jwtUser(9L, "PERM_TASK_MANAGE");
    var requests = actions();

    mockMvc
        .perform(requests.get(0).header("If-Match", "\"3\"").with(auth))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.execution.id").value(5))
        .andExpect(jsonPath("$.execution.version").value(1));
    mockMvc
        .perform(requests.get(1).header("If-Match", "\"3\"").with(auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.execution.status").value("INTERRUPTED"))
        .andExpect(jsonPath("$.execution.version").value(4));
  }

  @Test
  @DisplayName("古い版の再試行・中断は 412 で、利用者向けの文言を返すこと")
  void staleVersionIsPreconditionFailed() throws Exception {
    var actor = new AuditActor(9L, "STAFF", "運用担当");
    when(identities.requireActor(9L)).thenReturn(actor);
    when(properties.getTasks()).thenReturn(new AppProperties.Tasks());
    var stale = new PreconditionFailedException("実行履歴が他の操作で更新されています。最新の状態を取得してやり直してください");
    when(executor.retry(1L, 2L, "確認", actor)).thenThrow(stale);
    when(lifecycle.interrupt(eq(1L), eq(2L), eq("確認"), eq(actor), anyInt())).thenThrow(stale);
    var auth = jwtUser(9L, "PERM_TASK_MANAGE");

    for (var request : actions())
      mockMvc
          .perform(request.header("If-Match", "\"2\"").with(auth))
          .andExpect(status().isPreconditionFailed())
          .andExpect(jsonPath("$.error").value(stale.getMessage()));
  }

  @Test
  @DisplayName("処理種別の手動実行可否は、トークンの利用者 ID で判定させること")
  void taskTypesAreJudgedForTheTokenUser() throws Exception {
    when(options.taskTypes(9L))
        .thenReturn(List.of(new TaskOptions.TaskType("NOTIFICATION_DELIVER", true)));

    mockMvc
        .perform(get("/task-executions/task-types").with(jwtUser(9L, "PERM_TASK_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].manual_allowed").value(true));

    verify(options).taskTypes(9L);
  }
}
