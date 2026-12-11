package com.kizuna.recruitment.application;

import com.kizuna.recruitment.domain.ApplicantStatus;

/** 応募者のユースケースが受ける命令。入力の検証は要求の側で済んでいる。 */
public final class ApplicantCommands {
  private ApplicantCommands() {}

  public record StatusChange(ApplicantStatus status, String reason) {}
}
