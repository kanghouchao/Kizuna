package com.kizuna.service.api.me;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.service.application.OwnConsentCommand;
import com.kizuna.service.application.OwnServiceCondition;
import com.kizuna.service.application.OwnServiceConditionService;
import com.kizuna.service.domain.ConsentDecision;
import com.kizuna.service.domain.ConsentStatus;
import com.kizuna.service.domain.ServiceItem;
import com.kizuna.service.domain.ServiceKind;
import com.kizuna.settings.application.SystemConfigService;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 本人のサービス条件は store_id で指名した店舗を service へ渡すこと。 */
@WebMvcTest(OwnServiceConditionController.class)
@Import({OwnServiceConditionControllerTest.MethodSecurityConfig.class, StoreScopeHolder.class})
class OwnServiceConditionControllerTest {

  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  private static final Long STORE_ID = 7L;
  private static final long CAST_USER_ID = 12L;

  private static final String DECISION =
      """
      {"terms_version": 1, "decision": "ACCEPTED"}
      """;

  @Autowired private MockMvc mockMvc;

  @MockitoBean private OwnServiceConditionService service;
  @MockitoBean private SystemConfigService systemConfigService;
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @Test
  @DisplayName("一覧は store_id の店舗で service を呼ぶこと")
  void listPassesTheNamedStore() throws Exception {
    when(service.list(eq(STORE_ID), eq(CAST_USER_ID), any(), any())).thenReturn(Page.empty());

    mockMvc
        .perform(
            get("/me/service-conditions")
                .param("store_id", STORE_ID.toString())
                .with(jwtUser(CAST_USER_ID, "ROLE_CAST")))
        .andExpect(status().isOk());

    verify(service)
        .list(STORE_ID, CAST_USER_ID, null, PageRequest.of(0, 20, Sort.by(ServiceItem::getId)));
  }

  @Test
  @DisplayName("受諾の決定は store_id の店舗と If-Match の意思版で service を呼ぶこと")
  void decidePassesTheNamedStoreAndTheIfMatchVersion() throws Exception {
    when(service.decide(eq(STORE_ID), eq(CAST_USER_ID), eq("s1"), eq(0L), any()))
        .thenReturn(
            new OwnServiceCondition(
                "s1",
                STORE_ID,
                ServiceKind.SPECIAL_SERVICE,
                "特殊",
                null,
                null,
                0,
                0,
                1L,
                ConsentStatus.ACCEPTED,
                1L));
    mockMvc
        .perform(consent().header("If-Match", "\"0\"").content(DECISION))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.consent_version").value(1));

    verify(service)
        .decide(
            STORE_ID, CAST_USER_ID, "s1", 0L, new OwnConsentCommand(1L, ConsentDecision.ACCEPTED));
  }

  @Test
  @DisplayName("受諾の決定は If-Match が無ければ 428、本文に意思版が残れば 400 で、service を呼ばないこと")
  void decideRequiresIfMatchAndRejectsTheConsentVersionInTheBody() throws Exception {
    mockMvc.perform(consent().content(DECISION)).andExpect(status().isPreconditionRequired());
    mockMvc
        .perform(
            consent()
                .header("If-Match", "\"0\"")
                .content(
                    """
                    {"terms_version": 1, "consent_version": 0, "decision": "ACCEPTED"}
                    """))
        .andExpect(status().isBadRequest());

    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("意思版が古ければ 412、条件版が古ければ 409 を返すこと")
  void staleConsentIsPreconditionFailedAndStaleTermsAreAConflict() throws Exception {
    when(service.decide(eq(STORE_ID), eq(CAST_USER_ID), eq("s1"), eq(0L), any()))
        .thenThrow(new PreconditionFailedException("意思が変更されています。最新の内容を再取得して確認してください"));
    when(service.decide(eq(STORE_ID), eq(CAST_USER_ID), eq("s1"), eq(1L), any()))
        .thenThrow(new ConflictException("条件が変更されています。最新の内容を再取得して確認してください"));

    mockMvc
        .perform(consent().header("If-Match", "\"0\"").content(DECISION))
        .andExpect(status().isPreconditionFailed());
    mockMvc
        .perform(consent().header("If-Match", "\"1\"").content(DECISION))
        .andExpect(status().isConflict());
  }

  private static MockHttpServletRequestBuilder consent() {
    return put("/me/service-conditions/s1/consent")
        .param("store_id", STORE_ID.toString())
        .with(jwtUser(CAST_USER_ID, "ROLE_CAST"))
        .contentType(MediaType.APPLICATION_JSON);
  }
}
