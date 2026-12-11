package com.kizuna.storeprofile.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.storeprofile.api.dto.StoreProfileMapperImpl;
import com.kizuna.storeprofile.application.StoreProfileService;
import com.kizuna.storeprofile.domain.StoreProfile;
import com.kizuna.storeprofile.domain.StoreProfilePatch;
import com.kizuna.user.application.StoreScopeResolver;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

/** handler が X-Store-ID で名乗られた店舗をそのまま service へ渡すことの単体テスト。 */
@WebMvcTest(StoreProfileController.class)
@Import({
  StoreProfileControllerTest.MethodSecurityConfig.class,
  StoreScopeHolder.class,
  StoreProfileMapperImpl.class
})
class StoreProfileControllerTest {

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  private static final Long STORE_ID = 7L;

  @Autowired private MockMvc mockMvc;

  @MockitoBean private StoreProfileService storeProfileService;

  // CurrentStoreArgumentResolver（引数解決器）は @WebMvcTest に自動で取り込まれるため、
  // その依存もモックで満たす必要がある。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @BeforeEach
  void installStoreScope() {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(STORE_ID)));
  }

  @Test
  @DisplayName("店舗設定の取得は名乗られた店舗の id で service を呼び、設定の版を返すこと")
  void getPassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(storeProfileService.get(STORE_ID)).thenReturn(profile(5L));

    mockMvc
        .perform(
            get("/config")
                .header("X-Store-ID", STORE_ID.toString())
                .with(jwtUser(42L, "PERM_STORE_PROFILE_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(5));

    verify(storeProfileService).get(STORE_ID);
  }

  @Test
  @DisplayName("店舗設定の更新は名乗られた店舗の id と If-Match の版で service を呼び、新しい版を返すこと")
  void updatePassesTheCurrentStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(storeProfileService.update(eq(STORE_ID), eq(5L), eq(42L), any(StoreProfilePatch.class)))
        .thenReturn(profile(6L));

    mockMvc
        .perform(
            put("/config")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"5\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"description\":\"店舗紹介\"}")
                .with(jwtUser(42L, "PERM_STORE_PROFILE_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(6));
  }

  @Test
  @DisplayName("店舗設定の更新は If-Match が無ければ 428 で、service を呼ばないこと")
  void updateRequiresIfMatch() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(
            put("/config")
                .header("X-Store-ID", STORE_ID.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"description\":\"店舗紹介\"}")
                .with(jwtUser(42L, "PERM_STORE_PROFILE_MANAGE")))
        .andExpect(status().isPreconditionRequired());

    verifyNoInteractions(storeProfileService);
  }

  @Test
  @DisplayName("店舗設定の更新の版が古ければ 412 を返すこと")
  void staleUpdateIsPreconditionFailed() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
    when(storeProfileService.update(eq(STORE_ID), eq(4L), eq(42L), any(StoreProfilePatch.class)))
        .thenThrow(new PreconditionFailedException("店舗設定が他の操作で更新されています。最新の状態を取得してやり直してください"));

    mockMvc
        .perform(
            put("/config")
                .header("X-Store-ID", STORE_ID.toString())
                .header("If-Match", "\"4\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"description\":\"店舗紹介\"}")
                .with(jwtUser(42L, "PERM_STORE_PROFILE_MANAGE")))
        .andExpect(status().isPreconditionFailed());
  }

  private static StoreProfile profile(long version) {
    StoreProfile profile = StoreProfile.createDefault(STORE_ID);
    ReflectionTestUtils.setField(profile, "version", version);
    return profile;
  }

  @Test
  @DisplayName("匿名の公開店舗設定もヘッダで名乗られた店舗の id で service を呼ぶこと")
  @WithAnonymousUser
  void publicGetPassesTheNamedStore() throws Exception {
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);

    mockMvc
        .perform(get("/config/public").header("X-Store-ID", STORE_ID.toString()))
        .andExpect(status().isOk());

    verify(storeProfileService).get(STORE_ID);
  }
}
