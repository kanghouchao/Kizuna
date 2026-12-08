package com.kizuna.advertising;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.advertising.api.AdvertisingCostController;
import com.kizuna.advertising.api.AdvertisingMediaController;
import com.kizuna.advertising.api.AdvertisingOrderCostController;
import com.kizuna.advertising.api.AdvertisingRecruitmentEffectController;
import com.kizuna.advertising.api.dto.AdvertisingRecruitmentEffectResponse;
import com.kizuna.advertising.application.AdvertisingExportService;
import com.kizuna.advertising.application.AdvertisingMediaService;
import com.kizuna.advertising.application.AdvertisingOrderCostService;
import com.kizuna.advertising.application.AdvertisingRecruitmentEffectService;
import com.kizuna.advertising.application.AdvertisingService;
import com.kizuna.advertising.application.AdvertisingViews.CopyResult;
import com.kizuna.advertising.application.AdvertisingViews.CostView;
import com.kizuna.advertising.domain.AdvertisingCategory;
import com.kizuna.advertising.domain.AdvertisingChange;
import com.kizuna.advertising.domain.AdvertisingCommand;
import com.kizuna.advertising.domain.AdvertisingMediaReport;
import com.kizuna.advertising.domain.AdvertisingMedium;
import com.kizuna.advertising.domain.AdvertisingOrderCostReport;
import com.kizuna.advertising.domain.AdvertisingRecruitmentEffectReport;
import com.kizuna.settings.application.SystemConfigService;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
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
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest({
  AdvertisingCostController.class,
  AdvertisingMediaController.class,
  AdvertisingOrderCostController.class,
  AdvertisingRecruitmentEffectController.class
})
@Import({AdvertisingControllerTest.MethodSecurity.class, StoreScopeHolder.class})
class AdvertisingControllerTest {
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurity {}

  @Autowired MockMvc mvc;
  @MockitoBean AdvertisingService service;
  @MockitoBean AdvertisingMediaService media;
  @MockitoBean AdvertisingOrderCostService orderCosts;
  @MockitoBean AdvertisingRecruitmentEffectService recruitmentEffects;
  @MockitoBean AdvertisingExportService exports;
  @MockitoBean SystemConfigService configs;
  @MockitoBean StoreExistenceCheck stores;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @BeforeEach
  void setup() {
    when(stores.exists(anyLong())).thenReturn(true);
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(1L, 7L)));
  }

  private RequestPostProcessor permissions(String... permissions) {
    return jwtUser(
        42L,
        Arrays.stream(permissions).map(p -> "PERM_ADVERTISING_COST_" + p).toArray(String[]::new));
  }

  private String body() {
    return "{\"month\":\"2026-09\",\"category\":\"SALES\",\"medium_id\":\"m1\",\"amount\":0,\"inquiry_count\":null,\"request_id\":\"b57cfd30-22c8-4fb7-b4ab-de479d723978\"}";
  }

  @Test
  void changesAreAPageNewestFirstAndRejectOutOfRangePages() throws Exception {
    var pageable = ArgumentCaptor.forClass(Pageable.class);
    when(service.changes(eq(1L), eq("2026-09"), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

    mvc.perform(
            get("/advertising-cost-months/2026-09/changes")
                .header("X-Store-ID", "1")
                .with(permissions("VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));
    assertThat(pageable.getValue().getSort())
        .isEqualTo(
            Sort.by(
                Sort.Direction.DESC, AdvertisingChange::getCreatedAt, AdvertisingChange::getId));

    mvc.perform(
            get("/advertising-cost-months/2026-09/changes")
                .param("page", "99999999")
                .param("size", "100")
                .header("X-Store-ID", "1")
                .with(permissions("VIEW")))
        .andExpect(status().isBadRequest());
  }

  @Test
  void creationPreservesRequiredNullFields() throws Exception {
    var at = OffsetDateTime.now();
    when(service.create(any(), any(), anyLong()))
        .thenReturn(
            new CostView(
                "c",
                1L,
                "2026-09",
                AdvertisingCategory.SALES,
                new AdvertisingMedium("m1", "媒体"),
                null,
                null,
                null,
                0,
                0,
                at,
                at));
    var result =
        mvc.perform(
                post("/advertising-costs")
                    .header("X-Store-ID", "1")
                    .with(permissions("VIEW", "MANAGE"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body()))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.amount").value(0))
            .andExpect(jsonPath("$.medium.id").value("m1"))
            .andExpect(jsonPath("$.medium.name").value("媒体"))
            .andExpect(jsonPath("$.media_name").doesNotExist())
            .andReturn();
    assertThat(result.getResponse().getContentAsString())
        .contains("\"inquiry_count\":null", "\"agency_name\":null", "\"plan_name\":null");
    var request = ArgumentCaptor.forClass(AdvertisingCommand.Create.class);
    verify(service).create(eq(1L), request.capture(), anyLong());
    assertThat(request.getValue().mediumId()).isEqualTo("m1");
  }

  @Test
  void readPassesTheNamedStoreToTheService() throws Exception {
    var at = OffsetDateTime.now();
    when(service.get(7L, "c"))
        .thenReturn(
            new CostView(
                "c",
                7L,
                "2026-09",
                AdvertisingCategory.SALES,
                new AdvertisingMedium("m1", "媒体"),
                null,
                null,
                null,
                0,
                0,
                at,
                at));
    mvc.perform(get("/advertising-costs/c").header("X-Store-ID", "7").with(permissions("VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.store_id").value(7));
    verify(service).get(7L, "c");
  }

  @Test
  void writePassesTheNamedStoreToTheService() throws Exception {
    mvc.perform(
            post("/advertising-costs")
                .header("X-Store-ID", "7")
                .with(permissions("VIEW", "MANAGE"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body()))
        .andExpect(status().isCreated());
    verify(service).create(eq(7L), any(), eq(42L));
  }

  @Test
  void exportReadsAndNamesTheFileAfterTheNamedStore() throws Exception {
    when(exports.export(7L, "2026-09", "csv")).thenReturn(new byte[] {1});
    mvc.perform(
            get("/advertising-costs/exports")
                .param("month", "2026-09")
                .param("format", "csv")
                .header("X-Store-ID", "7")
                .with(permissions("VIEW", "EXPORT")))
        .andExpect(status().isOk())
        .andExpect(
            header()
                .string(
                    "Content-Disposition",
                    "attachment; filename=\"advertising-costs-7-2026-09.csv\""));
    verify(exports).export(7L, "2026-09", "csv");
  }

  @Test
  void independentPermissionChecksRejectDirectMutationsAndExport() throws Exception {
    mvc.perform(
            post("/advertising-costs")
                .header("X-Store-ID", "1")
                .with(permissions("VIEW"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body()))
        .andExpect(status().isForbidden());
    mvc.perform(
            post("/advertising-costs")
                .header("X-Store-ID", "1")
                .with(permissions("MANAGE"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body()))
        .andExpect(status().isForbidden());
    mvc.perform(
            get("/advertising-costs/exports")
                .param("month", "2026-09")
                .param("format", "csv")
                .header("X-Store-ID", "1")
                .with(permissions("VIEW")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(service, exports);
  }

  @Test
  void rejectsFractionalStringOverflowAndMissingReplacementKeys() throws Exception {
    for (String amount : List.of("1.5", "\"1\"", "2147483648", "-1"))
      mvc.perform(
              post("/advertising-costs")
                  .header("X-Store-ID", "1")
                  .with(permissions("VIEW", "MANAGE"))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body().replace("\"amount\":0", "\"amount\":" + amount)))
          .andExpect(status().isBadRequest());
    mvc.perform(
            put("/advertising-costs/c")
                .header("X-Store-ID", "1")
                .header("If-Match", "\"0\"")
                .with(permissions("VIEW", "MANAGE"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"category\":\"SALES\",\"medium_id\":\"m1\",\"amount\":0,\"reason\":\"修正\",\"request_id\":\"b57cfd30-22c8-4fb7-b4ab-de479d723978\"}"))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @Test
  void mediaReadPreservesNullAndPagesWholeMonthAndRejectsInvalidQueries() throws Exception {
    var snapshot =
        new AdvertisingMediaService.Snapshot(
            1,
            "2026-09",
            1,
            OffsetDateTime.now(),
            AdvertisingMediaReport.aggregate(
                List.of(
                    new AdvertisingMediaReport.Entry(
                        AdvertisingCategory.SALES, new AdvertisingMedium("m1", "媒体"), 0, null))));
    when(media.view(1L, "2026-09")).thenReturn(snapshot);
    var query =
        get("/advertising-media-summaries")
            .param("month", "2026-09")
            .header("X-Store-ID", "1")
            .with(permissions("VIEW"));
    var result =
        mvc.perform(query)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.rows.content[0].inquiry_status").value("UNRECORDED"))
            .andExpect(jsonPath("$.media_matching").value("MEDIUM_ID"))
            .andExpect(jsonPath("$.rows.content[0].medium.id").value("m1"))
            .andExpect(jsonPath("$.rows.content[0].medium.name").value("媒体"))
            .andExpect(jsonPath("$.rows.page.size").value(20))
            .andReturn();
    assertThat(result.getResponse().getContentAsString())
        .contains("\"recorded_inquiry_count_sum\":null");
    assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    mvc.perform(
            get("/advertising-media-summaries")
                .param("month", "2026-09")
                .param("size", "1000")
                .header("X-Store-ID", "1")
                .with(permissions("VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.rows.page.size").value(100));
    mvc.perform(query.param("page", "2147483647").param("size", "1000"))
        .andExpect(status().isBadRequest());
    for (var normalized : List.of("page=-1", "page=0.1", "size=0", "size=")) {
      var pair = normalized.split("=", -1);
      mvc.perform(
              get("/advertising-media-summaries")
                  .param("month", "2026-09")
                  .param(pair[0], pair[1])
                  .header("X-Store-ID", "1")
                  .with(permissions("VIEW")))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.rows.page.number").value(0))
          .andExpect(jsonPath("$.rows.page.size").value(20));
    }
    for (var invalid : List.of("sort=amount", "month=2026-09", "page=0&page=1")) {
      var request =
          get("/advertising-media-summaries")
              .param("month", "2026-09")
              .header("X-Store-ID", "1")
              .with(permissions("VIEW"));
      for (var param : invalid.split("&")) {
        var pair = param.split("=", -1);
        request.param(pair[0], pair[1]);
      }
      mvc.perform(request).andExpect(status().isBadRequest());
    }
    mvc.perform(
            get("/advertising-media-summaries").header("X-Store-ID", "1").with(permissions("VIEW")))
        .andExpect(status().isBadRequest());
  }

  @Test
  void mediaExportRequiresBothPermissionsAndRejectsPaging() throws Exception {
    for (var permissions :
        List.of(
            new String[] {"VIEW"},
            new String[] {"EXPORT"},
            new String[] {"SET_VIEW", "SET_EXPORT"})) {
      mvc.perform(
              get("/advertising-media-summaries/exports")
                  .param("month", "2026-09")
                  .param("format", "csv")
                  .header("X-Store-ID", "1")
                  .with(permissions(permissions)))
          .andExpect(status().isForbidden());
    }
    mvc.perform(
            get("/advertising-media-summaries/exports")
                .param("month", "2026-09")
                .param("format", "csv")
                .param("page", "0")
                .header("X-Store-ID", "1")
                .with(permissions("VIEW", "EXPORT")))
        .andExpect(status().isBadRequest());
    mvc.perform(
            get("/advertising-media-summaries").param("month", "2026-09").with(permissions("VIEW")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(exports, media);
  }

  @Test
  void deleteHasNoResponseBody() throws Exception {
    mvc.perform(
            delete("/advertising-costs/c")
                .header("X-Store-ID", "1")
                .header("If-Match", "\"0\"")
                .with(permissions("VIEW", "MANAGE"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(DELETE_BODY))
        .andExpect(status().isNoContent());
  }

  private static final String KEY = "\"request_id\":\"b57cfd30-22c8-4fb7-b4ab-de479d723978\"";
  private static final String REPLACE_BODY =
      "{\"category\":\"SALES\",\"medium_id\":\"m1\",\"agency_name\":null,\"plan_name\":null,\"inquiry_count\":null,\"amount\":0,\"reason\":\"修正\","
          + KEY
          + "}";
  private static final String DELETE_BODY = "{\"reason\":\"誤入力\"," + KEY + "}";
  private static final String COPY_BODY = "{\"source_version\":3,\"reason\":\"引継ぎ\"," + KEY + "}";

  private ResultActions write(MockHttpServletRequestBuilder request, String ifMatch, String body)
      throws Exception {
    request
        .header("X-Store-ID", "1")
        .with(permissions("VIEW", "MANAGE"))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
    if (ifMatch != null) request.header("If-Match", ifMatch);
    return mvc.perform(request);
  }

  @Test
  @DisplayName("変更・削除・前月コピーは対象の版を If-Match で受け取り、命令へ渡すこと")
  void writesTakeTheAddressedVersionFromIfMatch() throws Exception {
    when(service.copy(any(), any(), anyLong()))
        .thenReturn(
            new CopyResult("copy", 1L, "2026-09", "2026-10", 1, 3, 1, OffsetDateTime.now()));
    write(put("/advertising-costs/c"), "\"5\"", REPLACE_BODY).andExpect(status().isOk());
    write(delete("/advertising-costs/c"), "\"6\"", DELETE_BODY).andExpect(status().isNoContent());
    write(post("/advertising-cost-months/2026-10/copies"), "\"0\"", COPY_BODY)
        .andExpect(status().isCreated());
    var replace = ArgumentCaptor.forClass(AdvertisingCommand.Replace.class);
    verify(service).replace(eq(1L), replace.capture(), eq(42L));
    assertThat(replace.getValue().version()).isEqualTo(5L);
    var deletion = ArgumentCaptor.forClass(AdvertisingCommand.Delete.class);
    verify(service).delete(eq(1L), deletion.capture(), eq(42L));
    assertThat(deletion.getValue().version()).isEqualTo(6L);
    var copy = ArgumentCaptor.forClass(AdvertisingCommand.Copy.class);
    verify(service).copy(eq(1L), copy.capture(), eq(42L));
    assertThat(copy.getValue().targetVersion()).isEqualTo(0L);
    assertThat(copy.getValue().sourceVersion()).isEqualTo(3L);
  }

  @Test
  @DisplayName("If-Match の欠落は 428、形式違いは 400 で、サービスに届かないこと")
  void missingIfMatchIs428AndMalformedIs400() throws Exception {
    write(put("/advertising-costs/c"), null, REPLACE_BODY).andExpect(status().is(428));
    write(delete("/advertising-costs/c"), null, DELETE_BODY).andExpect(status().is(428));
    write(post("/advertising-cost-months/2026-10/copies"), null, COPY_BODY)
        .andExpect(status().is(428));
    write(put("/advertising-costs/c"), "5", REPLACE_BODY).andExpect(status().isBadRequest());
    write(delete("/advertising-costs/c"), "W/\"6\"", DELETE_BODY)
        .andExpect(status().isBadRequest());
    write(post("/advertising-cost-months/2026-10/copies"), "\"-1\"", COPY_BODY)
        .andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("本文に残した対象の版は未知の項目として 400 になること")
  void addressedVersionLeftInTheBodyIsRejected() throws Exception {
    write(put("/advertising-costs/c"), "\"5\"", REPLACE_BODY.replace("{", "{\"version\":5,"))
        .andExpect(status().isBadRequest());
    write(delete("/advertising-costs/c"), "\"6\"", DELETE_BODY.replace("{", "{\"version\":6,"))
        .andExpect(status().isBadRequest());
    write(
            post("/advertising-cost-months/2026-10/copies"),
            "\"0\"",
            COPY_BODY.replace("{", "{\"target_version\":0,"))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("登録は If-Match を求めないこと")
  void creationTakesNoIfMatch() throws Exception {
    write(post("/advertising-costs"), null, body()).andExpect(status().isCreated());
  }

  private RequestPostProcessor orderPermissions(String... codes) {
    return jwtUser(42L, Arrays.stream(codes).map(c -> "PERM_" + c).toArray(String[]::new));
  }

  @Test
  void orderCostsKeepMissingAmountsAndRatiosAndNormalizeOrRejectPaging() throws Exception {
    var report =
        AdvertisingOrderCostReport.aggregate(
            List.of(),
            List.of(
                new AdvertisingOrderCostReport.Order(
                    new AdvertisingMedium("m9", "注文だけ"), false, true)));
    when(orderCosts.view(1L, "2026-09"))
        .thenReturn(
            new AdvertisingOrderCostService.Snapshot(
                1, "2026-09", 0, OffsetDateTime.now(), report));
    var result =
        mvc.perform(
                get("/advertising-order-costs")
                    .param("month", "2026-09")
                    .header("X-Store-ID", "1")
                    .with(orderPermissions("ADVERTISING_COST_VIEW", "ORDER_MANAGE")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.rows.page.size").value(20))
            .andExpect(jsonPath("$.rows.content[0].calculation_status").value("NO_COST_RECORDS"))
            .andExpect(jsonPath("$.rows.content[0].medium.id").value("m9"))
            .andExpect(jsonPath("$.rows.content[0].medium.name").value("注文だけ"))
            .andReturn();
    assertThat(result.getResponse().getContentAsString())
        .contains("\"recorded_sales_amount\":null", "\"cost_per_order\":null");
    assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    mvc.perform(
            get("/advertising-order-costs")
                .param("month", "2026-09")
                .param("page", "2147483647")
                .param("size", "1000")
                .header("X-Store-ID", "1")
                .with(orderPermissions("ADVERTISING_COST_VIEW", "ORDER_MANAGE")))
        .andExpect(status().isBadRequest());
    for (var normalized : List.of("page=-1", "page=0.1", "size=0", "page=2147483648")) {
      var pair = normalized.split("=", -1);
      mvc.perform(
              get("/advertising-order-costs")
                  .param("month", "2026-09")
                  .param(pair[0], pair[1])
                  .header("X-Store-ID", "1")
                  .with(orderPermissions("ADVERTISING_COST_VIEW", "ORDER_MANAGE")))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.rows.page.number").value(0))
          .andExpect(jsonPath("$.rows.page.size").value(20));
    }
    for (var invalid : List.of("sort=amount", "month=2026-09")) {
      var pair = invalid.split("=", -1);
      mvc.perform(
              get("/advertising-order-costs")
                  .param("month", "2026-09")
                  .param(pair[0], pair[1])
                  .header("X-Store-ID", "1")
                  .with(orderPermissions("ADVERTISING_COST_VIEW", "ORDER_MANAGE")))
          .andExpect(status().isBadRequest());
    }
  }

  @Test
  void orderCountsAndExportsRequireBothSourcePermissions() throws Exception {
    for (var codes :
        List.of(
            new String[] {"ADVERTISING_COST_VIEW"},
            new String[] {"ORDER_MANAGE"},
            new String[] {"ADVERTISING_COST_VIEW", "ADVERTISING_COST_EXPORT"})) {
      for (var path : List.of("/advertising-order-costs", "/advertising-order-costs/exports")) {
        mvc.perform(
                get(path)
                    .param("month", "2026-09")
                    .param("format", "csv")
                    .header("X-Store-ID", "1")
                    .with(orderPermissions(codes)))
            .andExpect(status().isForbidden());
      }
    }
    mvc.perform(
            get("/advertising-order-costs/exports")
                .param("month", "2026-09")
                .param("format", "csv")
                .header("X-Store-ID", "1")
                .with(orderPermissions("ADVERTISING_COST_VIEW", "ORDER_MANAGE")))
        .andExpect(status().isForbidden());
    when(exports.exportOrderCost(1L, "2026-09", "csv")).thenReturn(new byte[] {1});
    mvc.perform(
            get("/advertising-order-costs/exports")
                .param("month", "2026-09")
                .param("format", "csv")
                .header("X-Store-ID", "1")
                .with(
                    orderPermissions(
                        "ADVERTISING_COST_VIEW", "ORDER_MANAGE", "ADVERTISING_COST_EXPORT")))
        .andExpect(status().isOk());
    mvc.perform(
            get("/advertising-order-costs/exports")
                .param("month", "2026-09")
                .param("format", "csv")
                .param("page", "0")
                .header("X-Store-ID", "1")
                .with(
                    orderPermissions(
                        "ADVERTISING_COST_VIEW", "ORDER_MANAGE", "ADVERTISING_COST_EXPORT")))
        .andExpect(status().isBadRequest());
  }

  @Test
  void recruitmentEffectsKeepNotComputedRatiosAndRetentionCounts() throws Exception {
    var report =
        AdvertisingRecruitmentEffectReport.aggregate(
            List.of(
                new AdvertisingRecruitmentEffectReport.Cost(
                    new AdvertisingMedium("m2", "費用だけ"), 30000)),
            List.of(
                new AdvertisingRecruitmentEffectReport.Hire(
                    new AdvertisingMedium("m1", "入店だけ"), LocalDate.of(2026, 5, 1), null),
                new AdvertisingRecruitmentEffectReport.Hire(null, LocalDate.of(2026, 5, 2), null)),
            LocalDate.of(2026, 7, 15),
            ZoneOffset.UTC);
    when(recruitmentEffects.view(1L, "2026-05"))
        .thenReturn(
            new AdvertisingRecruitmentEffectService.Snapshot(
                1, "2026-05", 0, OffsetDateTime.now(), LocalDate.of(2026, 7, 15), report));
    var result =
        mvc.perform(
                get("/advertising-recruitment-effects")
                    .param("month", "2026-05")
                    .header("X-Store-ID", "1")
                    .with(orderPermissions("ADVERTISING_COST_VIEW", "RECRUITMENT_VIEW")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unnamed_media_hire_count").value(1))
            .andExpect(jsonPath("$.retention_as_of").value("2026-07-15"))
            .andExpect(jsonPath("$.rows.content[0].medium.id").value("m1"))
            .andExpect(jsonPath("$.rows.content[0].medium.name").value("入店だけ"))
            .andExpect(jsonPath("$.rows.content[0].calculation_status").value("NO_COST_RECORDS"))
            .andExpect(jsonPath("$.rows.content[0].retention[0].months").value(2))
            .andExpect(jsonPath("$.rows.content[0].retention[0].judgeable_count").value(1))
            .andExpect(jsonPath("$.rows.content[0].retention[0].retained_count").value(1))
            .andExpect(jsonPath("$.rows.content[0].retention[1].judgeable_count").value(0))
            .andExpect(jsonPath("$.rows.content[1].calculation_status").value("NO_HIRES"))
            .andReturn();
    assertThat(result.getResponse().getContentAsString())
        .contains("\"recorded_recruitment_amount\":null", "\"cost_per_hire\":null");
    assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    mvc.perform(
            get("/advertising-recruitment-effects")
                .param("month", "2026-05")
                .param("sort", "media")
                .header("X-Store-ID", "1")
                .with(orderPermissions("ADVERTISING_COST_VIEW", "RECRUITMENT_VIEW")))
        .andExpect(status().isBadRequest());
  }

  @Test
  void recruitmentEffectsRequireBothCostAndRecruitmentPermissions() throws Exception {
    for (var codes :
        List.of(
            new String[] {"ADVERTISING_COST_VIEW"},
            new String[] {"RECRUITMENT_VIEW"},
            new String[] {"ADVERTISING_COST_VIEW", "ORDER_MANAGE"})) {
      mvc.perform(
              get("/advertising-recruitment-effects")
                  .param("month", "2026-05")
                  .header("X-Store-ID", "1")
                  .with(orderPermissions(codes)))
          .andExpect(status().isForbidden());
    }
    verifyNoInteractions(recruitmentEffects);
  }

  @Test
  void recruitmentEffectResponseTypesCarryNoApplicantIdentity() {
    for (var type :
        List.of(
            AdvertisingRecruitmentEffectResponse.class,
            AdvertisingRecruitmentEffectResponse.RecruitmentEffectSummary.class,
            AdvertisingRecruitmentEffectResponse.RetentionSummary.class)) {
      assertThat(
              Arrays.stream(type.getRecordComponents())
                  .map(c -> c.getName().toLowerCase(Locale.ROOT)))
          .noneMatch(
              n ->
                  n.contains("applicant")
                      || n.contains("enrollment")
                      || n.equals("id")
                      || n.equals("name")
                      || n.contains("phone")
                      || n.contains("email")
                      || n.contains("address"));
    }
  }
}
