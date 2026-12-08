package com.kizuna.task.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class ExecutionAttemptTest {
  private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-10-07T10:00:00+09:00");

  @Test
  void completedWorkCannotBeRewrittenAsFailure() {
    var attempt = ExecutionAttempt.start(11L, 1, null, "MANUAL", 21L, "初回実行", NOW, "定期処理");
    attempt.succeed(3, NOW.plusSeconds(1));
    assertThat(attempt.getStatus()).isEqualTo(ExecutionStatus.SUCCEEDED);
    assertThat(attempt.getProcessedCount()).isEqualTo(3);
    assertThatThrownBy(() -> attempt.fail("EXECUTION_FAILED", NOW.plusSeconds(2)))
        .isInstanceOf(ConflictException.class);
  }

  @Test
  @DisplayName("読んだ版と一致すれば通し、異なれば 412 の例外で拒むこと")
  void versionMustMatchTheOneTheCallerRead() {
    var attempt = ExecutionAttempt.start(11L, 1, null, "MANUAL", 21L, "初回実行", NOW, "定期処理");
    ReflectionTestUtils.setField(attempt, "version", 2L);
    attempt.requireVersion(2);
    assertThatThrownBy(() -> attempt.requireVersion(1))
        .isInstanceOf(PreconditionFailedException.class)
        .hasMessage("実行履歴が他の操作で更新されています。最新の状態を取得してやり直してください");
  }
}
