package com.todayit.member.dto.request;

import com.todayit.common.exception.InvalidRequestException;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 로그아웃 요청이다.
 *
 * @param refreshToken 현재 로그인 세션의 Refresh Token
 */
@Schema(description = "로그아웃 요청입니다.")
public record LogoutRequest(
    @Schema(
            description =
                """
                종료할 로그인 세션의 Refresh Token입니다.

                - Access Token은 `Authorization` 헤더로 전달합니다.
                - 현재 회원에게 발급된 세션만 종료합니다.
                """,
            example = "example-refresh-token",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String refreshToken) {

  /**
   * 로그아웃 요청값을 확인한다.
   *
   * @throws InvalidRequestException Refresh Token이 없거나 공백일 때
   */
  public void validate() {
    if (refreshToken == null || refreshToken.isBlank()) {
      throw new InvalidRequestException("Refresh Token은 필수입니다.");
    }
  }
}
