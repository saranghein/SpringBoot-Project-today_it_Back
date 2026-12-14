package com.todayit.member.dto.request;

import com.todayit.common.exception.InvalidRequestException;
import com.todayit.member.entity.EmailVerificationPurpose;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 이메일 인증번호 발급 요청이다.
 *
 * @param email 인증할 이메일
 * @param purpose 이메일 인증 목적
 */
@Schema(description = "이메일 인증번호 발급 요청입니다.")
public record EmailVerificationRequest(
    @Schema(
            description =
                """
                인증할 이메일입니다.

                - 필수 입력값이며 최대 100자입니다.
                """,
            example = "user@example.com",
            maxLength = 100,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String email,
    @Schema(
            description =
                """
                이메일 인증 목적입니다.

                - `SIGNUP`: 회원가입
                - `PASSWORD_RESET`: 비밀번호 재설정
                """,
            example = "SIGNUP",
            requiredMode = Schema.RequiredMode.REQUIRED)
        EmailVerificationPurpose purpose) {

  /**
   * 이메일 인증번호 발급에 필요한 입력값을 확인한다.
   *
   * @throws InvalidRequestException 이메일 또는 인증 목적이 없거나 이메일이 100자를 초과한 경우
   */
  public void validate() {
    if (email == null || email.isBlank()) {
      throw new InvalidRequestException("이메일은 필수입니다.");
    }

    if (email.length() > 100) {
      throw new InvalidRequestException("이메일은 100자 이하로 입력해 주세요.");
    }

    if (purpose == null) {
      throw new InvalidRequestException("인증 목적은 필수입니다.");
    }
  }
}
