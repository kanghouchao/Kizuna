package com.kizuna.store.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.store.application.StoreActivationService;
import com.kizuna.user.application.StoreScopeResolver;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(StoreActivationController.class)
@Import({StoreActivationControllerTest.MethodSecurityConfig.class, StoreScopeHolder.class})
class StoreActivationControllerTest {

  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  private static final Long STORE_ID = 7L;

  @Autowired private MockMvc mockMvc;

  @MockitoBean private StoreActivationService storeActivationService;
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @BeforeEach
  void allowStore() {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE_ID)));
  }

  @Test
  @DisplayName("稼働は名乗られた店舗と If-Match の版で service を呼び、204 を返すこと")
  void activatePassesTheCurrentStoreAndTheIfMatchVersion() throws Exception {
    mockMvc
        .perform(
            post("/config/activation")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"4\"")
                .with(jwtUser(42L, "PERM_STORE_PROFILE_MANAGE")))
        .andExpect(status().isNoContent());

    verify(storeActivationService).activate(STORE_ID, 4L, 42L);
  }

  @Test
  @DisplayName("If-Match が無ければ 428 で、service を呼ばないこと")
  void activateRequiresIfMatch() throws Exception {
    mockMvc
        .perform(
            post("/config/activation")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_STORE_PROFILE_MANAGE")))
        .andExpect(status().isPreconditionRequired());

    verifyNoInteractions(storeActivationService);
  }

  @Test
  @DisplayName("版が古ければ 412 を返すこと")
  void staleActivationIsPreconditionFailed() throws Exception {
    doThrow(new PreconditionFailedException("店舗が他の操作で更新されています。最新の状態を取得してやり直してください"))
        .when(storeActivationService)
        .activate(STORE_ID, 3L, 42L);

    mockMvc
        .perform(
            post("/config/activation")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"3\"")
                .with(jwtUser(42L, "PERM_STORE_PROFILE_MANAGE")))
        .andExpect(status().isPreconditionFailed());
  }

  @Test
  @DisplayName("既に稼働中なら 409 を返すこと")
  void repeatedActivationIsConflict() throws Exception {
    doThrow(new ConflictException("この店舗は既に稼働中です"))
        .when(storeActivationService)
        .activate(STORE_ID, 4L, 42L);

    mockMvc
        .perform(
            post("/config/activation")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"4\"")
                .with(jwtUser(42L, "PERM_STORE_PROFILE_MANAGE")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error").value("この店舗は既に稼働中です"));
  }
}
