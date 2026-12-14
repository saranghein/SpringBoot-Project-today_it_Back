package com.todayit.member.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.todayit.member.entity.EmailVerificationPurpose;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 이메일 인증번호 확인 성공 응답이다.
 *
 * @param verificationToken 회원가입 인증 완료 토큰
 * @param resetToken 비밀번호 재설정 인증 완료 토큰
 * @param expiresIn 인증 완료 토큰 유효 시간(초)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "이메일 인증번호 확인 성공 응답입니다.")
public record EmailVerificationConfirmResponse(
    @Schema(
            description =
                """
                회원가입 인증 완료 토큰입니다.

                - `SIGNUP` 인증에 성공한 경우에만 반환합니다.
                - 30분 동안 유효하며 비밀번호 재설정 응답에서는 생략합니다.
                """,
            example = "example-verification-token",
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String verificationToken,
    @Schema(
            description =
                """
                비밀번호 재설정 인증 완료 토큰입니다.

                - `PASSWORD_RESET` 인증에 성공한 경우에만 반환합니다.
                - 인증을 완료한 회원에게 연결되며 30분 동안 유효합니다.
                - 한 번만 사용할 수 있으며 새 토큰 발급 시 이전 토큰은 무효화됩니다.
                - 회원가입 인증 응답에서는 생략합니다.
                """,
            example = "example-reset-token",
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String resetToken,
    @Schema(
            description = "인증 완료 토큰 유효 시간(초)입니다.",
            example = "1800",
            requiredMode = Schema.RequiredMode.REQUIRED)
        long expiresIn) {

  /**
   * 인증 목적에 맞는 응답을 생성한다.
   *
   * @param token 인증 완료 토큰
   * @param purpose 이메일 인증 목적
   * @param expiresIn 토큰 유효 시간(초)
   * @return 인증 목적에 맞는 응답
   */
  public static EmailVerificationConfirmResponse from(
      String token, EmailVerificationPurpose purpose, long expiresIn) {

    if (purpose == EmailVerificationPurpose.PASSWORD_RESET) {
      return new EmailVerificationConfirmResponse(null, token, expiresIn);
    }

    return new EmailVerificationConfirmResponse(token, null, expiresIn);
  }
}
