package com.todayit.member.dto.request;

import com.todayit.common.exception.InvalidRequestException;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 비밀번호 재설정 요청이다.
 *
 * @param resetToken 이메일 인증 완료 후 발급된 재설정 토큰
 * @param newPassword 새 비밀번호
 */
@Schema(description = "이메일 인증 완료 토큰을 이용한 비밀번호 재설정 요청입니다.")
public record PasswordResetRequest(
    @Schema(
            description =
                """
                `PASSWORD_RESET` 이메일 인증 완료 후 발급받은 토큰입니다.

                - 인증을 완료한 회원에게 연결되며 30분 동안 유효합니다.
                - 한 번만 사용할 수 있으며 탈퇴 전 발급된 토큰은 재가입한 회원에게 사용할 수 없습니다.
                """,
            example = "example-reset-token",
            accessMode = Schema.AccessMode.WRITE_ONLY,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String resetToken,
    @Schema(
            description =
                """
                새 비밀번호입니다.

                - 10~72자이며 UTF-8 기준 최대 72바이트입니다.
                - 영문, 숫자, ASCII 특수문자를 각각 1개 이상 포함해야 합니다.
                - 기존 비밀번호와 동일하거나 금칙어인 값은 사용할 수 없습니다.
                """,
            example = "NewPassword123!",
            minLength = 10,
            maxLength = 72,
            format = "password",
            accessMode = Schema.AccessMode.WRITE_ONLY,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String newPassword) {

  /**
   * 비밀번호 재설정 요청의 필수 입력값을 검증한다.
   *
   * <p>비밀번호 길이와 문자 조합은 Service에서 기존 PasswordValidator를 사용해 검증하므로 여기서는 중복 검사하지 않는다.
   *
   * @throws InvalidRequestException 재설정 토큰 또는 새 비밀번호가 누락된 경우
   */
  public void validate() {
    if (resetToken == null || resetToken.isBlank()) {
      throw new InvalidRequestException("비밀번호 재설정 토큰은 필수입니다.");
    }

    if (newPassword == null || newPassword.isBlank()) {
      throw new InvalidRequestException("새 비밀번호는 필수입니다.");
    }
  }
}
