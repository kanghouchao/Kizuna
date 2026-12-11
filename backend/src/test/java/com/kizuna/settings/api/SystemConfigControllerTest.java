package com.kizuna.settings.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.settings.application.SystemConfigService;
import com.kizuna.settings.application.SystemConfigView;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(SystemConfigController.class)
@Import({SystemConfigControllerTest.MethodSecurityConfig.class, StoreScopeHolder.class})
class SystemConfigControllerTest {

  /** テスト用にメソッドセキュリティ（@PreAuthorize）を有効化する設定 */
  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  @Autowired private MockMvc mockMvc;

  @MockitoBean private SystemConfigService systemConfigService;

  // CurrentStoreArgumentResolver（引数解決器）の依存。@WebMvcTest は引数解決器を取り込むため、
  // ポートのモックを用意する。
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @Test
  @DisplayName("PERM_SYSTEM_CONFIG_MANAGE 権限があれば設定一覧を取得できること")
  void listWithAuthority() throws Exception {
    // 準備
    when(systemConfigService.getAllConfigs()).thenReturn(List.of(view("site_name", "Kizuna")));

    // 実行・検証
    mockMvc
        .perform(get("/system-configs").with(jwtUser(42L, "PERM_SYSTEM_CONFIG_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].config_key").value("site_name"));
  }

  // 秘匿設定は値を null で受け取り、応答は null の項目を書かないため config_value そのものが現れない。
  @Test
  @DisplayName("設定一覧の要素は snake_case の全項目と版を返し、秘匿設定の値を出さないこと")
  void listWritesEveryFieldAndOmitsMaskedValue() throws Exception {
    OffsetDateTime at = OffsetDateTime.of(2026, 1, 2, 3, 4, 5, 0, ZoneOffset.UTC);
    when(systemConfigService.getAllConfigs())
        .thenReturn(
            List.of(
                new SystemConfigView(
                    1L,
                    "smtp_host",
                    "smtp.example.test",
                    "SMTP",
                    "ホスト",
                    "STRING",
                    false,
                    at,
                    at,
                    4L),
                new SystemConfigView(
                    2L, "smtp_password", null, "SMTP", "パスワード", "STRING", true, at, at, 0L)));

    mockMvc
        .perform(get("/system-configs").with(jwtUser(42L, "PERM_SYSTEM_CONFIG_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(
            content()
                .json(
                    """
                    [{"id":1,"config_key":"smtp_host","config_value":"smtp.example.test",
                      "category":"SMTP","description":"ホスト","value_type":"STRING","secret":false,
                      "created_at":"2026-01-02T03:04:05Z","updated_at":"2026-01-02T03:04:05Z","version":4},
                     {"id":2,"config_key":"smtp_password",
                      "category":"SMTP","description":"パスワード","value_type":"STRING","secret":true,
                      "created_at":"2026-01-02T03:04:05Z","updated_at":"2026-01-02T03:04:05Z","version":0}]
                    """,
                    JsonCompareMode.STRICT));
  }

  @Test
  @DisplayName("PERM_SYSTEM_CONFIG_MANAGE 権限がなければ 403 を返すこと")
  void listWithoutAuthority() throws Exception {
    // 実行・検証
    mockMvc
        .perform(get("/system-configs").with(jwtUser(42L, "OTHER_PERMISSION")))
        .andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("PERM_SYSTEM_CONFIG_MANAGE 権限がなければ更新も 403 を返すこと")
  void updateWithoutAuthority() throws Exception {
    // 実行・検証
    mockMvc
        .perform(
            put("/system-configs/site_name")
                .header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"config_value\":\"新しい名前\"}")
                .with(jwtUser(42L, "OTHER_PERMISSION")))
        .andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("存在しない設定キーの更新は 400 とエラーメッセージを返すこと")
  void updateUnknownKey() throws Exception {
    // 準備
    when(systemConfigService.updateConfig(eq(42L), any(String.class), eq(0L), any(String.class)))
        .thenThrow(new ServiceException("設定キーが見つかりません: unknown_key"));

    // 実行・検証
    mockMvc
        .perform(
            put("/system-configs/unknown_key")
                .header("If-Match", "\"0\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"config_value\":\"v\"}")
                .with(jwtUser(42L, "PERM_SYSTEM_CONFIG_MANAGE")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").value("設定キーが見つかりません: unknown_key"));
  }

  /** 実在する設定キー（{@code seed} が入れる形）が path 変数として欠けずにサービスへ届くことを固定する。 */
  @Test
  @DisplayName("更新の宛先は path の設定キーで、値だけを本体で受けること")
  void updateAddressesTheKeyInThePath() throws Exception {
    when(systemConfigService.updateConfig(eq(42L), any(String.class), eq(2L), any(String.class)))
        .thenReturn(view("line_channel_id", "1234567890"));

    mockMvc
        .perform(
            put("/system-configs/line_channel_id")
                .header("If-Match", "\"2\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"config_value\":\"1234567890\"}")
                .with(jwtUser(42L, "PERM_SYSTEM_CONFIG_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.config_key").value("line_channel_id"))
        .andExpect(jsonPath("$.version").value(3));

    ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
    verify(systemConfigService).updateConfig(eq(42L), key.capture(), eq(2L), value.capture());
    assertThat(key.getValue()).isEqualTo("line_channel_id");
    assertThat(value.getValue()).isEqualTo("1234567890");
  }

  @Test
  @DisplayName("更新は If-Match が無ければ 428 で、service を呼ばないこと")
  void updateRequiresIfMatch() throws Exception {
    mockMvc
        .perform(
            put("/system-configs/smtp_host")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"config_value\":\"v\"}")
                .with(jwtUser(42L, "PERM_SYSTEM_CONFIG_MANAGE")))
        .andExpect(status().isPreconditionRequired());

    verifyNoInteractions(systemConfigService);
  }

  @Test
  @DisplayName("更新の版が古ければ 412 を返すこと")
  void staleUpdateIsPreconditionFailed() throws Exception {
    when(systemConfigService.updateConfig(42L, "smtp_host", 1L, "v"))
        .thenThrow(new PreconditionFailedException("設定が他の操作で更新されています。最新の状態を取得してやり直してください"));

    mockMvc
        .perform(
            put("/system-configs/smtp_host")
                .header("If-Match", "\"1\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"config_value\":\"v\"}")
                .with(jwtUser(42L, "PERM_SYSTEM_CONFIG_MANAGE")))
        .andExpect(status().isPreconditionFailed());
  }

  private static SystemConfigView view(String key, String value) {
    return new SystemConfigView(null, key, value, null, null, null, null, null, null, 3L);
  }
}
