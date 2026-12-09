package com.kizuna.member.api.me;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.member.application.MemberHome;
import com.kizuna.member.application.MemberSelfService;
import com.kizuna.settings.application.SystemConfigService;
import com.kizuna.shared.exception.CommonExceptionHandler;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 会員ポータルのホームが、本人退会の If-Match に送る会員行の版を返すことの単体テスト。 */
@WebMvcTest(MemberHomeController.class)
@Import({
  MemberHomeControllerTest.MethodSecurityConfig.class,
  CommonExceptionHandler.class,
  StoreScopeHolder.class
})
class MemberHomeControllerTest {

  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  @Autowired private MockMvc mockMvc;

  @MockitoBean private MemberSelfService memberSelfService;
  @MockitoBean private SystemConfigService systemConfigService;
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean private StoreScopeResolver storeScopeResolver;

  @Test
  @DisplayName("ホームは会員コード・表示名と会員行の版を返すこと")
  void homeCarriesMemberVersion() throws Exception {
    when(memberSelfService.home(10L)).thenReturn(new MemberHome("123456789012", "会員 花子", 6L));

    mockMvc
        .perform(get("/me/member").with(jwtUser(10L, "ROLE_MEMBER")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.member_code").value("123456789012"))
        .andExpect(jsonPath("$.display_name").value("会員 花子"))
        .andExpect(jsonPath("$.version").value(6));
  }
}
