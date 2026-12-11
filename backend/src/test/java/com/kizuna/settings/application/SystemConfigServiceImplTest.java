package com.kizuna.settings.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.kizuna.settings.domain.SystemConfig;
import com.kizuna.settings.domain.SystemConfigRepository;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.user.application.BusinessAudit;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class SystemConfigServiceImplTest {

  @Mock private SystemConfigRepository systemConfigRepository;
  @Mock private BusinessAudit businessAudit;

  @InjectMocks private SystemConfigServiceImpl systemConfigService;

  @Test
  @DisplayName("全設定を取得できること")
  void getAllConfigs() {
    // 準備
    SystemConfig config =
        versioned(SystemConfig.builder().configKey("key1").configValue("value1").build());

    when(systemConfigRepository.findAll()).thenReturn(List.of(config));

    // 実行
    List<SystemConfigView> result = systemConfigService.getAllConfigs();

    // 検証
    assertEquals(1, result.size());
    assertEquals("key1", result.get(0).configKey());
    verify(systemConfigRepository, times(1)).findAll();
  }

  @Test
  @DisplayName("カテゴリ指定で設定を取得できること")
  void getConfigsByCategory() {
    // 準備
    String category = "SMTP";
    SystemConfig config =
        versioned(SystemConfig.builder().configKey("smtp_host").category(category).build());

    when(systemConfigRepository.findByCategory(category)).thenReturn(List.of(config));

    // 実行
    List<SystemConfigView> result = systemConfigService.getConfigsByCategory(category);

    // 検証
    assertEquals(1, result.size());
    assertEquals(category, result.get(0).category());
    verify(systemConfigRepository, times(1)).findByCategory(category);
  }

  @Test
  @DisplayName("設定を更新できること")
  void updateConfig() {
    // 準備
    String key = "smtp_host";
    String newValue = "smtp.example.com";
    String configValue = newValue;

    SystemConfig existingConfig =
        versioned(SystemConfig.builder().configKey(key).configValue("").build());
    existingConfig.setId(1L);
    SystemConfig updatedConfig =
        versioned(SystemConfig.builder().configKey(key).configValue(newValue).build());
    updatedConfig.setId(1L);

    when(systemConfigRepository.findByConfigKey(key)).thenReturn(Optional.of(existingConfig));
    when(systemConfigRepository.saveAndFlush(existingConfig)).thenReturn(updatedConfig);

    // 実行
    SystemConfigView result = systemConfigService.updateConfig(9L, key, 0L, configValue);

    // 検証
    assertNotNull(result);
    assertEquals(newValue, result.configValue());
    assertEquals(newValue, existingConfig.getConfigValue());
    verify(systemConfigRepository, times(1)).saveAndFlush(existingConfig);
  }

  // 版の照合は設定が見つかった後・値の検証より前。古い版は値が不正でも 412 で、何も書かない
  @Test
  @DisplayName("古い版の更新は値の検証より先に 412 で拒み、書き込まないこと")
  void updateConfig_staleVersion_failsThePreconditionBeforeValidation() {
    SystemConfig config =
        versioned(SystemConfig.builder().configKey("smtp_port").valueType("NUMBER").build());
    ReflectionTestUtils.setField(config, "version", 2L);
    when(systemConfigRepository.findByConfigKey("smtp_port")).thenReturn(Optional.of(config));

    assertThrows(
        PreconditionFailedException.class,
        () -> systemConfigService.updateConfig(9L, "smtp_port", 1L, "not-a-number"));

    verify(systemConfigRepository, never()).saveAndFlush(any());
    verifyNoInteractions(businessAudit);
  }

  @Test
  @DisplayName("応答は書き込み後の版を持ち、秘匿設定の値は出さないこと")
  void updateConfig_returnsTheVersionAfterTheWriteAndMasksTheSecret() {
    SystemConfig config =
        versioned(
            SystemConfig.builder()
                .configKey("smtp_password")
                .configValue("old-secret")
                .secret(true)
                .build());
    when(systemConfigRepository.findByConfigKey("smtp_password")).thenReturn(Optional.of(config));
    when(systemConfigRepository.saveAndFlush(config))
        .thenAnswer(
            call -> {
              ReflectionTestUtils.setField(config, "version", 1L);
              return config;
            });

    SystemConfigView result =
        systemConfigService.updateConfig(9L, "smtp_password", 0L, "new-secret");

    assertEquals(1L, result.version());
    assertNull(result.configValue());
  }

  @Test
  @DisplayName("数値型の設定に不正な値を指定すると例外が発生すること")
  void updateConfig_invalidNumber() {
    String configValue = "abc";
    SystemConfig config =
        versioned(SystemConfig.builder().configKey("smtp_port").valueType("NUMBER").build());
    when(systemConfigRepository.findByConfigKey("smtp_port")).thenReturn(Optional.of(config));

    assertThrows(
        ServiceException.class,
        () -> systemConfigService.updateConfig(9L, "smtp_port", 0L, configValue));
  }

  @Test
  @DisplayName("数値型の設定に int の範囲を超える値を指定すると例外が発生すること")
  void updateConfig_numberBeyondIntRange() {
    String configValue = "9999999999";
    SystemConfig config =
        versioned(SystemConfig.builder().configKey("point_usage_unit").valueType("NUMBER").build());
    when(systemConfigRepository.findByConfigKey("point_usage_unit"))
        .thenReturn(Optional.of(config));

    assertThrows(
        ServiceException.class,
        () -> systemConfigService.updateConfig(9L, "point_usage_unit", 0L, configValue));
  }

  @Test
  @DisplayName("int の上限ちょうどの数値は保存できること")
  void updateConfig_numberAtIntMax() {
    String value = String.valueOf(Integer.MAX_VALUE);
    String configValue = value;
    SystemConfig config =
        versioned(SystemConfig.builder().configKey("point_usage_unit").valueType("NUMBER").build());
    when(systemConfigRepository.findByConfigKey("point_usage_unit"))
        .thenReturn(Optional.of(config));
    when(systemConfigRepository.saveAndFlush(config)).thenReturn(config);

    assertEquals(
        value,
        systemConfigService.updateConfig(9L, "point_usage_unit", 0L, configValue).configValue());
  }

  @Test
  @DisplayName("時刻型の設定に不正な値を指定すると例外が発生すること")
  void updateConfig_invalidTime() {
    // 読み手は解釈できない値を 00:00 へ倒すため、保存を通すと暦日と同じ挙動へ静かに入れ替わる。
    String configValue = "25:00";
    SystemConfig config =
        versioned(
            SystemConfig.builder()
                .configKey("business_date_change_time")
                .valueType("TIME")
                .build());
    when(systemConfigRepository.findByConfigKey("business_date_change_time"))
        .thenReturn(Optional.of(config));

    assertThrows(
        ServiceException.class,
        () -> systemConfigService.updateConfig(9L, "business_date_change_time", 0L, configValue));
  }

  @Test
  @DisplayName("秒より細かい時刻は撥ねること（文案どおりの分精度を強制する）")
  void updateConfig_timeWithFinerPrecision() {
    String configValue = "05:00:30";
    SystemConfig config =
        versioned(
            SystemConfig.builder()
                .configKey("business_date_change_time")
                .valueType("TIME")
                .build());
    when(systemConfigRepository.findByConfigKey("business_date_change_time"))
        .thenReturn(Optional.of(config));

    assertThrows(
        ServiceException.class,
        () -> systemConfigService.updateConfig(9L, "business_date_change_time", 0L, configValue));
  }

  @Test
  @DisplayName("24:00 は撥ねること（丸めて受理すると読み手が撥ねる値が保存される）")
  void updateConfig_timeAtEndOfDay() {
    String configValue = "24:00";
    SystemConfig config =
        versioned(
            SystemConfig.builder()
                .configKey("business_date_change_time")
                .valueType("TIME")
                .build());
    when(systemConfigRepository.findByConfigKey("business_date_change_time"))
        .thenReturn(Optional.of(config));

    assertThrows(
        ServiceException.class,
        () -> systemConfigService.updateConfig(9L, "business_date_change_time", 0L, configValue));
  }

  @Test
  @DisplayName("HH:mm 形式の時刻は保存できること")
  void updateConfig_validTime() {
    String configValue = "05:00";
    SystemConfig config =
        versioned(
            SystemConfig.builder()
                .configKey("business_date_change_time")
                .valueType("TIME")
                .build());
    when(systemConfigRepository.findByConfigKey("business_date_change_time"))
        .thenReturn(Optional.of(config));
    when(systemConfigRepository.saveAndFlush(config)).thenReturn(config);

    assertEquals(
        "05:00",
        systemConfigService
            .updateConfig(9L, "business_date_change_time", 0L, configValue)
            .configValue());
  }

  @Test
  @DisplayName("秘匿設定の値はレスポンスでマスクされること")
  void getAllConfigs_masksSecret() {
    SystemConfig config =
        versioned(
            SystemConfig.builder()
                .configKey("smtp_password")
                .configValue("secret-value")
                .secret(true)
                .build());
    when(systemConfigRepository.findAll()).thenReturn(List.of(config));

    List<SystemConfigView> result = systemConfigService.getAllConfigs();

    assertEquals(1, result.size());
    assertNull(result.get(0).configValue());
  }

  @Test
  @DisplayName("getConfigValue で設定値を取得できること")
  void getConfigValue() {
    SystemConfig config =
        versioned(
            SystemConfig.builder().configKey("smtp_host").configValue("smtp.example.com").build());
    when(systemConfigRepository.findByConfigKey("smtp_host")).thenReturn(Optional.of(config));

    assertEquals(Optional.of("smtp.example.com"), systemConfigService.getConfigValue("smtp_host"));
  }

  @Test
  @DisplayName("存在しないキーの getConfigValue は空を返すこと")
  void getConfigValue_missing() {
    when(systemConfigRepository.findByConfigKey("unknown")).thenReturn(Optional.empty());

    assertEquals(Optional.empty(), systemConfigService.getConfigValue("unknown"));
  }

  @Test
  @DisplayName("存在しない設定キーの更新で例外が発生すること")
  void updateConfig_NotFound() {
    // 準備
    String key = "unknown_key";
    String configValue = null;

    when(systemConfigRepository.findByConfigKey(key)).thenReturn(Optional.empty());

    // 実行・検証
    assertThrows(
        NotFoundException.class, () -> systemConfigService.updateConfig(9L, key, 0L, configValue));
  }

  @Test
  void smtpSettings_buildsTypedSnapshotFromKeys() {
    when(systemConfigRepository.findByConfigKey("smtp_host"))
        .thenReturn(Optional.of(config("smtp_host", "smtp.example.com")));
    when(systemConfigRepository.findByConfigKey("smtp_port"))
        .thenReturn(Optional.of(config("smtp_port", "587")));
    when(systemConfigRepository.findByConfigKey("smtp_username"))
        .thenReturn(Optional.of(config("smtp_username", "user")));
    when(systemConfigRepository.findByConfigKey("smtp_password"))
        .thenReturn(Optional.of(config("smtp_password", "test-placeholder-secret")));
    when(systemConfigRepository.findByConfigKey("smtp_from"))
        .thenReturn(Optional.of(config("smtp_from", "noreply@kizuna.test")));

    SmtpSettings smtp = systemConfigService.smtpSettings();

    assertThat(smtp.configured()).isTrue();
    assertThat(smtp.port()).isEqualTo(587);
    assertThat(smtp.hasAuth()).isTrue();
    assertThat(smtp.from()).isEqualTo("noreply@kizuna.test");
  }

  @Test
  void smtpSettings_defaultsWhenUnset() {
    when(systemConfigRepository.findByConfigKey(org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(Optional.empty());

    SmtpSettings smtp = systemConfigService.smtpSettings();

    assertThat(smtp.configured()).isFalse();
    assertThat(smtp.port()).isEqualTo(25);
    assertThat(smtp.hasAuth()).isFalse();
    assertThat(smtp.hasFrom()).isFalse();
  }

  @Test
  void lineChannelSettings_buildsTypedSnapshotFromKeys() {
    when(systemConfigRepository.findByConfigKey("line_channel_id"))
        .thenReturn(Optional.of(config("line_channel_id", "2000000000")));
    when(systemConfigRepository.findByConfigKey("line_channel_secret"))
        .thenReturn(Optional.of(config("line_channel_secret", "test-placeholder-secret")));

    LineChannelSettings line = systemConfigService.lineChannelSettings();

    assertThat(line.configured()).isTrue();
    assertThat(line.channelId()).isEqualTo("2000000000");
    assertThat(line.channelSecret()).isEqualTo("test-placeholder-secret");
  }

  @Test
  void lineChannelSettings_notConfiguredWhenUnset() {
    when(systemConfigRepository.findByConfigKey(org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(Optional.empty());

    assertThat(systemConfigService.lineChannelSettings().configured()).isFalse();
  }

  @Test
  void pointSettings_buildsTypedSnapshotFromKeys() {
    when(systemConfigRepository.findByConfigKey("point_grant_unit_amount"))
        .thenReturn(Optional.of(config("point_grant_unit_amount", "100")));
    when(systemConfigRepository.findByConfigKey("point_grant_points_per_unit"))
        .thenReturn(Optional.of(config("point_grant_points_per_unit", "2")));
    when(systemConfigRepository.findByConfigKey("point_usage_unit"))
        .thenReturn(Optional.of(config("point_usage_unit", "500")));

    PointSettings point = systemConfigService.pointSettings();

    assertThat(point.grantUnitAmount()).isEqualTo(100);
    assertThat(point.grantPointsPerUnit()).isEqualTo(2);
    assertThat(point.usageUnit()).isEqualTo(500);
  }

  @Test
  void pointSettings_defaultsWhenUnset() {
    when(systemConfigRepository.findByConfigKey(org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(Optional.empty());

    PointSettings point = systemConfigService.pointSettings();

    assertThat(point.grantUnitAmount()).isZero();
    assertThat(point.grantPointsPerUnit()).isZero();
    assertThat(point.usageUnit()).isEqualTo(1);
  }

  @Test
  void pointSettings_defaultsWhenUnparsable() {
    when(systemConfigRepository.findByConfigKey("point_grant_unit_amount"))
        .thenReturn(Optional.of(config("point_grant_unit_amount", "abc")));
    when(systemConfigRepository.findByConfigKey("point_grant_points_per_unit"))
        .thenReturn(Optional.of(config("point_grant_points_per_unit", " ")));
    when(systemConfigRepository.findByConfigKey("point_usage_unit"))
        .thenReturn(Optional.of(config("point_usage_unit", "1e3")));

    PointSettings point = systemConfigService.pointSettings();

    assertThat(point.grantUnitAmount()).isZero();
    assertThat(point.grantPointsPerUnit()).isZero();
    assertThat(point.usageUnit()).isEqualTo(1);
  }

  @Test
  void memberRankSettings_buildsTypedSnapshotFromKeys() {
    when(systemConfigRepository.findByConfigKey("member_rank_silver_visit_count"))
        .thenReturn(Optional.of(config("member_rank_silver_visit_count", "5")));
    when(systemConfigRepository.findByConfigKey("member_rank_silver_granted_points"))
        .thenReturn(Optional.of(config("member_rank_silver_granted_points", "5000")));
    when(systemConfigRepository.findByConfigKey("member_rank_gold_visit_count"))
        .thenReturn(Optional.of(config("member_rank_gold_visit_count", "20")));
    when(systemConfigRepository.findByConfigKey("member_rank_gold_granted_points"))
        .thenReturn(Optional.of(config("member_rank_gold_granted_points", "20000")));

    MemberRankSettings rank = systemConfigService.memberRankSettings();

    assertThat(rank.silver().visitCount()).isEqualTo(5);
    assertThat(rank.silver().grantedPoints()).isEqualTo(5000);
    assertThat(rank.gold().visitCount()).isEqualTo(20);
    assertThat(rank.gold().grantedPoints()).isEqualTo(20000);
  }

  @Test
  void memberRankSettings_unsetThresholdsCanNeverBeReached() {
    // 未設定を 0 へ倒したうえで「0 以上で達成」と読ませない。読ませると最初の付与で全員が最上位へ上がる
    when(systemConfigRepository.findByConfigKey(org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(Optional.empty());

    MemberRankSettings rank = systemConfigService.memberRankSettings();

    assertThat(rank.silver().isReachedBy(Long.MAX_VALUE, Long.MAX_VALUE)).isFalse();
    assertThat(rank.gold().isReachedBy(Long.MAX_VALUE, Long.MAX_VALUE)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"-1", "1201"})
  @DisplayName("保持期間に 0〜1200 か月の範囲外を指定すると例外が発生すること")
  void updateConfig_retentionMonthsOutOfRange(String value) {
    // 負数は「既に満了」と読め、過大な値は満了日の計算が日付の範囲を超えて定期処理を毎回落とす
    SystemConfig config =
        versioned(
            SystemConfig.builder()
                .configKey("applicant_retention_rejected_months")
                .valueType("NUMBER")
                .build());
    when(systemConfigRepository.findByConfigKey("applicant_retention_rejected_months"))
        .thenReturn(Optional.of(config));

    assertThrows(
        ServiceException.class,
        () ->
            systemConfigService.updateConfig(9L, "applicant_retention_rejected_months", 0L, value));
  }

  @ParameterizedTest
  @ValueSource(strings = {"1.5", "abc"})
  @DisplayName("保持期間に整数以外を指定すると例外が発生すること")
  void updateConfig_nonIntegerRetentionMonths(String value) {
    SystemConfig config =
        versioned(
            SystemConfig.builder()
                .configKey("applicant_retention_hired_months")
                .valueType("NUMBER")
                .build());
    when(systemConfigRepository.findByConfigKey("applicant_retention_hired_months"))
        .thenReturn(Optional.of(config));

    assertThrows(
        ServiceException.class,
        () -> systemConfigService.updateConfig(9L, "applicant_retention_hired_months", 0L, value));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "1200", ""})
  @DisplayName("保持期間は 0〜1200 か月の整数と空欄（未設定）を保存できること")
  void updateConfig_acceptsRetentionMonths(String value) {
    SystemConfig config =
        versioned(
            SystemConfig.builder()
                .configKey("applicant_retention_withdrawn_months")
                .valueType("NUMBER")
                .build());
    when(systemConfigRepository.findByConfigKey("applicant_retention_withdrawn_months"))
        .thenReturn(Optional.of(config));
    when(systemConfigRepository.saveAndFlush(config)).thenReturn(config);

    assertEquals(
        value,
        systemConfigService
            .updateConfig(9L, "applicant_retention_withdrawn_months", 0L, value)
            .configValue());
  }

  @Test
  void applicantRetentionSettings_buildsTypedSnapshotFromKeys() {
    when(systemConfigRepository.findByConfigKey("applicant_retention_rejected_months"))
        .thenReturn(Optional.of(config("applicant_retention_rejected_months", "6")));
    when(systemConfigRepository.findByConfigKey("applicant_retention_withdrawn_months"))
        .thenReturn(Optional.of(config("applicant_retention_withdrawn_months", "0")));
    when(systemConfigRepository.findByConfigKey("applicant_retention_hired_months"))
        .thenReturn(Optional.of(config("applicant_retention_hired_months", "36")));

    assertThat(systemConfigService.applicantRetentionSettings())
        .isEqualTo(new ApplicantRetentionSettings(6, 0, 36));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "abc", "-1", "1201"})
  void applicantRetentionSettings_unsetOrInvalidMeansDoNothing(String value) {
    // 未設定・不正値を 0 か月へ倒すと、方針を決める前に終端の応募者が匿名化される
    when(systemConfigRepository.findByConfigKey(anyString()))
        .thenReturn(Optional.of(config("applicant_retention_rejected_months", value)));

    assertThat(systemConfigService.applicantRetentionSettings())
        .isEqualTo(new ApplicantRetentionSettings(null, null, null));
  }

  @Test
  void pointExpiryNoticeSettings_readsTheConfiguredDays() {
    when(systemConfigRepository.findByConfigKey("point_expiry_notice_days"))
        .thenReturn(Optional.of(config("point_expiry_notice_days", " 7 ")));

    assertThat(systemConfigService.pointExpiryNoticeSettings())
        .isEqualTo(new PointExpiryNoticeSettings(7));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "abc", "0", "366"})
  void pointExpiryNoticeSettings_unsetOrInvalidIsNull(String value) {
    // 未設定を 0 日と読むと失効当日の案内になり、処理が黙って別の意味で動く
    when(systemConfigRepository.findByConfigKey("point_expiry_notice_days"))
        .thenReturn(Optional.of(config("point_expiry_notice_days", value)));

    assertThat(systemConfigService.pointExpiryNoticeSettings())
        .isEqualTo(new PointExpiryNoticeSettings(null));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "366", "-3"})
  void updateConfig_expiryNoticeDaysOutOfRange(String value) {
    SystemConfig config =
        versioned(
            SystemConfig.builder()
                .configKey("point_expiry_notice_days")
                .valueType("NUMBER")
                .build());
    when(systemConfigRepository.findByConfigKey("point_expiry_notice_days"))
        .thenReturn(Optional.of(config));

    assertThrows(
        ServiceException.class,
        () -> systemConfigService.updateConfig(9L, "point_expiry_notice_days", 0L, value));
  }

  private SystemConfig config(String key, String value) {
    return versioned(SystemConfig.builder().configKey(key).configValue(value).build());
  }

  private static SystemConfig versioned(SystemConfig config) {
    ReflectionTestUtils.setField(config, "version", 0L);
    return config;
  }
}
