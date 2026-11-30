package com.kizuna.medium;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kizuna.medium.domain.Medium;
import com.kizuna.medium.domain.MediumStatus;
import com.kizuna.shared.exception.PreconditionFailedException;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class MediumDomainTest {

  @Test
  void nameKeepsCaseAndWidthButDropsSurroundingWhitespaceIncludingFullWidth() {
    assertThat(Medium.normalizeName("　 Ｈｅａｖｅｎ ﾍﾌﾞﾝ \t")).isEqualTo("Ｈｅａｖｅｎ ﾍﾌﾞﾝ");
    assertThat(Medium.normalizeName(null)).isNull();
  }

  @Test
  void newMediumIsActiveAndStopResumeReportWhetherTheStateChanged() {
    var medium = Medium.builder().name("ヘブン").build();
    assertThat(medium.getStatus()).isEqualTo(MediumStatus.ACTIVE);

    assertThat(medium.resume()).isFalse();
    assertThat(medium.getStatus()).isEqualTo(MediumStatus.ACTIVE);
    assertThat(medium.stop()).isTrue();
    assertThat(medium.getStatus()).isEqualTo(MediumStatus.STOPPED);
    assertThat(medium.stop()).isFalse();
    assertThat(medium.getStatus()).isEqualTo(MediumStatus.STOPPED);
    assertThat(medium.resume()).isTrue();
    assertThat(medium.getStatus()).isEqualTo(MediumStatus.ACTIVE);
  }

  @Test
  void staleVersionIsAFailedPrecondition() {
    var medium = Medium.builder().name("ヘブン").build();
    ReflectionTestUtils.setField(medium, "version", 2L);

    medium.requireVersion(2);
    assertThatThrownBy(() -> medium.requireVersion(1))
        .isInstanceOf(PreconditionFailedException.class);
  }
}
