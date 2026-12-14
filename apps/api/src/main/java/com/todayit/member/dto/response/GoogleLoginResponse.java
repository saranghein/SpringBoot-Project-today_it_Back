package com.todayit.member.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.todayit.member.service.model.GoogleLoginResult;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Google 로그인 및 신규 회원 인증 결과이다.
 *
 * @param isNewMember 신규 회원 여부
 * @param signupToken 신규 회원의 임시 가입 토큰
 * @param accessToken 기존 회원의 Access Token
 * @param refreshToken 기존 회원의 Refresh Token
 * @param expiresIn Access Token 유효 시간(초)
 * @param member 기존 회원의 정보
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Google 로그인 및 신규 회원 인증 응답입니다.")
public record GoogleLoginResponse(
    @Schema(
            description =
                """
                신규 회원 여부입니다.

                - `true`: 회원가입이 필요한 신규 사용자
                - `false`: 로그인 토큰을 발급한 기존 회원
                """,
            example = "true",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean isNewMember,
    @Schema(
            description =
                """
                회원가입용 임시 토큰입니다.

                - 신규 사용자에게만 반환하며 30분 동안 유효합니다.
                - 기존 회원 로그인 응답에서는 생략합니다.
                """,
            example = "example-signup-token",
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String signupToken,
    @Schema(
            description =
                """
                API 인증에 사용할 Access Token입니다.

                - 기존 회원에게만 반환하며 신규 사용자 응답에서는 생략합니다.
                """,
            example = "eyJ...",
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String accessToken,
    @Schema(
            description =
                """
                토큰 갱신 및 로그아웃에 사용할 Refresh Token입니다.

                - 기존 회원에게만 반환하며 신규 사용자 응답에서는 생략합니다.
                """,
            example = "example-refresh-token",
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String refreshToken,
    @Schema(
            description =
                """
                Access Token 유효 시간(초)입니다.

                - 기존 회원에게만 반환하며 실제 값은 JWT 설정에 따라 달라집니다.
                - 신규 사용자 응답에서는 생략합니다.
                """,
            example = "3600",
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        Long expiresIn,
    @Schema(
            description =
                """
                로그인한 회원 정보입니다.

                - 기존 회원에게만 반환하며 신규 사용자 응답에서는 생략합니다.
                """,
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        LoginResponse.MemberResponse member) {

  /**
   * Google 로그인 서비스 결과를 HTTP 응답 데이터로 변환한다.
   *
   * @param result Google 로그인 처리 결과
   * @return 신규 여부에 맞춰 구성한 Google 로그인 응답
   */
  public static GoogleLoginResponse from(GoogleLoginResult result) {
    // 아직 가입하지 않은 사용자는 로그인 토큰 대신 가입용 토큰만 전달
    if (result.isNewMember()) {
      return new GoogleLoginResponse(true, result.signupToken(), null, null, null, null);
    }

    // 기존 회원은 LOCAL 로그인과 같은 회원 정보 및 토큰 응답을 재사용
    LoginResponse login = LoginResponse.from(result.loginResult());

    return new GoogleLoginResponse(
        false, null, login.accessToken(), login.refreshToken(), login.expiresIn(), login.member());
  }
}
