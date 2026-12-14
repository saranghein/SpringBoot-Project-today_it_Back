package com.todayit.member.dto.request;

import com.todayit.common.exception.InvalidRequestException;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 토큰 갱신 요청이다.
 *
 * @param refreshToken 로그인 세션의 Refresh Token
 */
@Schema(description = "Access Token 갱신 및 Refresh Token 회전 요청입니다.")
public record TokenRefreshRequest(
    @Schema(
            description =
                """
                현재 유효한 Refresh Token입니다.

                - Access Token은 별도로 요구하지 않습니다.
                - 갱신 후에는 새로 발급받은 Refresh Token을 사용합니다.
                """,
            example = "example-refresh-token",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String refreshToken) {

  /**
   * 토큰 갱신 요청값을 확인한다.
   *
   * @throws InvalidRequestException Refresh Token이 없거나 공백일 때
   */
  public void validate() {
    if (refreshToken == null || refreshToken.isBlank()) {
      throw new InvalidRequestException("Refresh Token은 필수입니다.");
    }
  }
}
