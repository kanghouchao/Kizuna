package com.kizuna.memberwithdrawal.api.me;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.member.domain.MemberAlreadyWithdrawnException;
import com.kizuna.memberwithdrawal.application.MemberWithdrawalService;
import com.kizuna.settings.application.SystemConfigService;
import com.kizuna.shared.exception.CommonExceptionHandler;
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
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** 退会の入口が会員本人にだけ開き、会員行の版を If-Match で受け、理由の無い要求を 400、再退会を 409 で返すことの単体テスト。 */
@WebMvcTest(MemberWithdrawalController.class)
@Import({
  MemberWithdrawalControllerTest.MethodSecurityConfig.class,
  CommonExceptionHandler.class,
  StoreScopeHolder.class
})
class MemberWithdrawalControllerTest {

  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  private static final String PATH = "/me/member/withdrawal";

  @Autowired private MockMvc mockMvc;

  @MockitoBean private MemberWithdrawalService memberWithdrawalService;
  @MockitoBean private SystemConfigService systemConfigService;
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean private StoreScopeResolver storeScopeResolver;

  @Test
  @DisplayName("会員は If-Match の版と理由を添えて退会でき、本文の無い 204 が返ること")
  void memberCanWithdraw() throws Exception {
    mockMvc
        .perform(request("{\"reason\":\"引っ越しのため\"}").with(member()))
        .andExpect(status().isNoContent());

    verify(memberWithdrawalService).withdrawSelf(10L, 5L, "引っ越しのため");
  }

  @Test
  @DisplayName("If-Match の無い退会は 428 で、退会処理には到達しないこと")
  void missingIfMatchIsPreconditionRequired() throws Exception {
    mockMvc
        .perform(
            post(PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"理由\"}")
                .with(member()))
        .andExpect(status().isPreconditionRequired());

    verify(memberWithdrawalService, never()).withdrawSelf(anyLong(), anyLong(), anyString());
  }

  @Test
  @DisplayName("見た版より会員行が新しければ 412 で返ること")
  void staleVersionIsPreconditionFailed() throws Exception {
    doThrow(new PreconditionFailedException("会員が他の操作で更新されています"))
        .when(memberWithdrawalService)
        .withdrawSelf(anyLong(), anyLong(), anyString());

    mockMvc
        .perform(request("{\"reason\":\"理由\"}").with(member()))
        .andExpect(status().isPreconditionFailed());
  }

  @Test
  @DisplayName("理由が空なら 400 で、退会処理には到達しないこと")
  void blankReasonIsRejected() throws Exception {
    mockMvc
        .perform(request("{\"reason\":\"  \"}").with(member()))
        .andExpect(status().isBadRequest());

    verify(memberWithdrawalService, never()).withdrawSelf(anyLong(), anyLong(), anyString());
  }

  @Test
  @DisplayName("退会済みの再退会は 409 で返ること")
  void secondWithdrawalConflicts() throws Exception {
    doThrow(new MemberAlreadyWithdrawnException())
        .when(memberWithdrawalService)
        .withdrawSelf(anyLong(), anyLong(), anyString());

    mockMvc.perform(request("{\"reason\":\"再度\"}").with(member())).andExpect(status().isConflict());
  }

  @Test
  @DisplayName("会員以外（職員）は 403 で拒まれること")
  void staffIsForbidden() throws Exception {
    mockMvc
        .perform(request("{\"reason\":\"理由\"}").with(jwtUser(20L, "PERM_CUSTOMER_MANAGE")))
        .andExpect(status().isForbidden());
  }

  private static RequestPostProcessor member() {
    return jwtUser(10L, "ROLE_MEMBER");
  }

  private static MockHttpServletRequestBuilder request(String body) {
    return post(PATH)
        .contentType(MediaType.APPLICATION_JSON)
        .header("If-Match", "\"5\"")
        .content(body);
  }
}
