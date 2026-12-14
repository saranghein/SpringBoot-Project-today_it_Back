package com.todayit.member.dto.request;

import com.todayit.common.exception.InvalidRequestException;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Kakao OAuth 로그인 요청이다.
 *
 * @param authorizationCode Kakao에서 발급한 인가 코드
 * @param redirectUri 인가 코드를 발급받을 때 사용한 Redirect URI
 */
@Schema(description = "Kakao OAuth 로그인 요청입니다.")
public record KakaoLoginRequest(
    @Schema(
            description = "Kakao에서 발급한 일회성 인가 코드입니다.",
            example = "kakao-authorization-code",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String authorizationCode,
    @Schema(
            description =
                """
                인가 코드를 발급받을 때 사용한 Redirect URI입니다.

                - 인가 요청에 사용한 URI와 동일해야 합니다.
                - 백엔드에 등록된 허용 URI를 전달합니다.
                """,
            example = "http://localhost:3000/oauth/kakao/callback",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String redirectUri) {

  /**
   * OAuth 인가 코드와 Redirect URI의 필수 입력값을 검증한다.
   *
   * @throws InvalidRequestException 인가 코드 또는 Redirect URI가 누락되거나 공백인 경우
   */
  public void validate() {
    // Kakao 인가 코드 필수
    if (authorizationCode == null || authorizationCode.isBlank()) {
      throw new InvalidRequestException("Kakao 인가 코드는 필수입니다.");
    }

    // 인가 코드 발급에 사용한 Redirect URI 필수
    if (redirectUri == null || redirectUri.isBlank()) {
      throw new InvalidRequestException("Redirect URI는 필수입니다.");
    }
  }
}
