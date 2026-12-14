package com.todayit.member.controller.docs;

import com.todayit.common.openapi.OpenApiConfig;
import com.todayit.common.response.CommonResponse;
import com.todayit.common.response.ErrorResponse;
import com.todayit.member.dto.request.EmailVerificationConfirmRequest;
import com.todayit.member.dto.request.EmailVerificationRequest;
import com.todayit.member.dto.request.GoogleLoginRequest;
import com.todayit.member.dto.request.KakaoLoginRequest;
import com.todayit.member.dto.request.LoginRequest;
import com.todayit.member.dto.request.LogoutRequest;
import com.todayit.member.dto.request.PasswordResetRequest;
import com.todayit.member.dto.request.SignupRequest;
import com.todayit.member.dto.request.TokenRefreshRequest;
import com.todayit.member.dto.response.EmailAvailabilityResponse;
import com.todayit.member.dto.response.EmailVerificationConfirmResponse;
import com.todayit.member.dto.response.EmailVerificationResponse;
import com.todayit.member.dto.response.GoogleLoginResponse;
import com.todayit.member.dto.response.KakaoLoginResponse;
import com.todayit.member.dto.response.LoginResponse;
import com.todayit.member.dto.response.SignupResponse;
import com.todayit.member.dto.response.TokenRefreshResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Encoding;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;

/** 로그인, 회원가입, 이메일 인증 및 토큰 관리 API 명세이다. */
@Tag(name = "인증", description = "로컬·Google·Kakao 로그인, 회원가입, 이메일 인증 및 토큰 관리 API")
public interface AuthApiDocs {
  /**
   * 이메일과 비밀번호로 로그인한다.
   *
   * @param request 로그인 요청
   * @return 회원 정보와 인증 토큰
   */
  @Operation(
      summary = "로그인",
      description =
          """
          LOCAL 회원의 이메일과 비밀번호를 확인하고 Access Token과 Refresh Token을 발급합니다.

          - `email`: 필수 입력값이며 앞뒤 공백을 제거하고 영문을 소문자로 변환합니다.
          - `password`: 필수 입력값이며 UTF-8 기준 최대 72바이트입니다.
          - 로그인에 성공하면 회원 정보와 토큰을 반환하고 로그인 실패 횟수를 초기화합니다.
          - 비밀번호가 틀리면 `401 LOGIN_FAILED`와 실패 횟수를 반환합니다. 존재하지 않거나 비활성화된 회원은 `failureCount`가 `null`입니다.
          - 5회 실패하면 `401 LOGIN_LOCKED`를 반환하며 비밀번호 재설정으로 잠금을 해제할 수 있습니다.
          - 동일 이메일의 로그인 요청이 진행 중이면 `409 LOGIN_IN_PROGRESS`를 반환합니다. 동시 요청 제한은 로그인 실패 횟수에 포함하지 않습니다.
          - 기존 로그인 요청이 완료된 후 다시 요청할 수 있습니다.
          - `expiresIn`: Access Token 유효 시간(초)이며 서버 설정에 따라 달라집니다.
          """)
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "로그인 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": true,
                              "data": {
                                "accessToken": "eyJ...",
                                "refreshToken": "example-refresh-token",
                                "expiresIn": 3600,
                                "member": {
                                  "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                  "nickname": "유저",
                                  "coupleConnected": false,
                                  "roles": [
                                    "USER"
                                  ]
                                }
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "400",
        description = "이메일 또는 비밀번호 입력값 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "요청 본문 누락 또는 JSON 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"요청값이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "이메일 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"이메일은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "비밀번호 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호는 필수입니다.\"}"),
                  @ExampleObject(
                      name = "비밀번호 72바이트 초과",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호는 UTF-8 기준 72바이트 이하로 입력해 주세요.\"}")
                })),
    @ApiResponse(
        responseCode = "401",
        description = "로그인 실패 또는 로그인 잠금",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "로그인 실패",
                      value =
                          "{\"success\":false,\"code\":\"LOGIN_FAILED\",\"message\":\"이메일 또는 비밀번호가 올바르지 않습니다.\",\"failureCount\":1,\"maxFailureCount\":5}"),
                  @ExampleObject(
                      name = "존재하지 않거나 비활성화된 회원",
                      value =
                          "{\"success\":false,\"code\":\"LOGIN_FAILED\",\"message\":\"이메일 또는 비밀번호가 올바르지 않습니다.\",\"failureCount\":null,\"maxFailureCount\":5}"),
                  @ExampleObject(
                      name = "로그인 잠금",
                      value =
                          "{\"success\":false,\"code\":\"LOGIN_LOCKED\",\"message\":\"로그인 시도 횟수를 초과했습니다. 비밀번호를 변경해주세요.\",\"failureCount\":5,\"maxFailureCount\":5}")
                })),
    @ApiResponse(
        responseCode = "404",
        description = "토큰 발급 전 회원이 존재하지 않거나 비활성 상태",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"MEMBER_NOT_FOUND\",\"message\":\"회원을 찾을 수 없습니다.\"}"))),
    @ApiResponse(
        responseCode = "409",
        description = "동일 이메일의 로그인 요청 처리 중",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        name = "동시 로그인 요청 제한",
                        value =
                            "{\"success\":false,\"code\":\"LOGIN_IN_PROGRESS\","
                                + "\"message\":\"로그인 요청을 처리 중입니다. 잠시 후 다시 시도해 주세요.\"}"))),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}")))
  })
  ResponseEntity<CommonResponse<LoginResponse>> login(LoginRequest request);

  /**
   * Google 인가 코드로 로그인하거나 신규 회원가입을 준비한다.
   *
   * @param request Google 인가 코드와 Redirect URI
   * @return 기존 회원의 로그인 토큰 또는 신규 회원 임시 가입 토큰
   */
  @Operation(
      summary = "Google 로그인",
      description =
          """
          Google OAuth 인증 정보를 확인하고 기존 회원을 로그인시키거나 신규 회원가입을 준비합니다.

          - `authorizationCode`: Google에서 발급한 일회용 인가 코드입니다.
          - `redirectUri`: 인가 코드를 발급받을 때 사용한 Redirect URI이며 허용된 URI를 전달해야 합니다.
          - 기존 회원(`isNewMember: false`): Access Token, Refresh Token, `expiresIn`, `member`를 반환합니다.
          - 신규 사용자(`isNewMember: true`): 로그인 토큰 대신 30분 유효한 `signupToken`을 반환하며, 회원가입 API에 전달합니다.
          - 탈퇴 이전에 발급된 `signupToken`은 사용할 수 없습니다.
          - 같은 이메일의 LOCAL 계정과 자동으로 연결하지 않습니다.
          - `expiresIn`: Access Token 유효 시간(초)이며 서버 설정에 따라 달라집니다.
          """)
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "기존 회원 로그인 또는 신규 회원 인증 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples = {
                  @ExampleObject(
                      name = "기존 Google 회원",
                      value =
                          """
                                                                              {
                                                                                "success": true,
                                                                                "data": {
                                                                                  "isNewMember": false,
                                                                                  "accessToken": "eyJ...",
                                                                                  "refreshToken": "example-refresh-token",
                                                                                  "expiresIn": 3600,
                                                                                  "member": {
                                                                                    "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                                                                    "nickname": "유저",
                                                                                    "coupleConnected": false,
                                                                                    "roles": ["USER"]
                                                                                  }
                                                                                }
                                                                              }
                                                                              """),
                  @ExampleObject(
                      name = "신규 Google 사용자",
                      value =
                          """
                                                                              {
                                                                                "success": true,
                                                                                "data": {
                                                                                  "isNewMember": true,
                                                                                  "signupToken": "example-signup-token"
                                                                                }
                                                                              }
                                                                              """)
                })),
    @ApiResponse(
        responseCode = "400",
        description = "Google 인가 코드 또는 Redirect URI 누락",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "요청 본문 누락 또는 JSON 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"요청값이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "Google 인가 코드 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"Google 인가 코드는 필수입니다.\"}"),
                  @ExampleObject(
                      name = "Redirect URI 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"Redirect URI는 필수입니다.\"}")
                })),
    @ApiResponse(
        responseCode = "401",
        description = "Google 인증 실패 또는 토큰 발급 전 회원 비활성화",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "Google 인증 실패",
                      value =
                          """
                                                                            {
                                                                              "success": false,
                                                                              "code": "GOOGLE_AUTHENTICATION_FAILED",
                                                                              "message": "Google 인증에 실패했습니다."
                                                                            }
                                                                            """)
                })),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}"))),
    @ApiResponse(
        responseCode = "500",
        description = "Google 인증 서버 통신 장애",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                                                            {
                                                              "success": false,
                                                              "code": "GOOGLE_AUTH_SERVER_ERROR",
                                                              "message": "Google 인증 서버에 연결할 수 없습니다."
                                                            }
                                                            """)))
  })
  ResponseEntity<CommonResponse<GoogleLoginResponse>> googleLogin(GoogleLoginRequest request);

  /**
   * Kakao 인가 코드로 로그인하거나 신규 회원가입을 준비한다.
   *
   * @param request Kakao 인가 코드와 Redirect URI
   * @return 기존 회원의 로그인 토큰 또는 신규 회원 임시 가입 토큰
   */
  @Operation(
      summary = "Kakao 로그인",
      description =
          """
          Kakao OAuth 인증 정보를 확인하고 기존 회원을 로그인시키거나 신규 회원가입을 준비합니다.

          - `authorizationCode`: Kakao에서 발급한 일회용 인가 코드입니다.
          - `redirectUri`: 인가 코드를 발급받을 때 사용한 Redirect URI이며 허용된 URI를 전달해야 합니다.
          - 기존 회원(`isNewMember: false`): Access Token, Refresh Token, `expiresIn`, `member`를 반환합니다.
          - 신규 사용자(`isNewMember: true`): 로그인 토큰 대신 30분 유효한 `signupToken`을 반환하며, 회원가입 API에 전달합니다.
          - 탈퇴 이전에 발급된 `signupToken`은 사용할 수 없습니다.
          - 이메일이 없는 Kakao 계정도 가입할 수 있습니다.
          - 같은 이메일의 LOCAL 또는 GOOGLE 계정과 자동으로 연결하지 않습니다.
          - `expiresIn`: Access Token 유효 시간(초)이며 서버 설정에 따라 달라집니다.
          """)
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "기존 회원 로그인 또는 신규 회원 인증 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples = {
                  @ExampleObject(
                      name = "기존 Kakao 회원",
                      value =
                          """
                                                                              {
                                                                                "success": true,
                                                                                "data": {
                                                                                  "isNewMember": false,
                                                                                  "accessToken": "eyJ...",
                                                                                  "refreshToken": "example-refresh-token",
                                                                                  "expiresIn": 3600,
                                                                                  "member": {
                                                                                    "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                                                                    "nickname": "오늘이",
                                                                                    "coupleConnected": false,
                                                                                    "roles": ["USER"]
                                                                                  }
                                                                                }
                                                                              }
                                                                              """),
                  @ExampleObject(
                      name = "신규 Kakao 사용자",
                      value =
                          """
                                                                              {
                                                                                "success": true,
                                                                                "data": {
                                                                                  "isNewMember": true,
                                                                                  "signupToken": "example-signup-token"
                                                                                }
                                                                              }
                                                                              """)
                })),
    @ApiResponse(
        responseCode = "400",
        description = "Kakao 인가 코드 또는 Redirect URI 누락",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "요청 본문 누락 또는 JSON 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"요청값이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "Kakao 인가 코드 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"Kakao 인가 코드는 필수입니다.\"}"),
                  @ExampleObject(
                      name = "Redirect URI 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"Redirect URI는 필수입니다.\"}")
                })),
    @ApiResponse(
        responseCode = "401",
        description = "Kakao 인증 실패 또는 토큰 발급 전 회원 비활성화",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                                                            {
                                                              "success": false,
                                                              "code": "KAKAO_AUTHENTICATION_FAILED",
                                                              "message": "Kakao 인증에 실패했습니다."
                                                            }
                                                            """))),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}"))),
    @ApiResponse(
        responseCode = "500",
        description = "Kakao 인증 서버 통신 장애",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            """
                                                            {
                                                              "success": false,
                                                              "code": "KAKAO_AUTH_SERVER_ERROR",
                                                              "message": "Kakao 인증 서버에 연결할 수 없습니다."
                                                            }
                                                            """)))
  })
  ResponseEntity<CommonResponse<KakaoLoginResponse>> kakaoLogin(KakaoLoginRequest request);

  /**
   * 현재 기기의 로그인 세션을 종료한다.
   *
   * @param authentication 인증된 회원
   * @param request 로그아웃할 Refresh Token
   * @return 본문 없는 응답
   */
  @Operation(
      summary = "로그아웃",
      description =
          """
          인증된 회원이 지정한 Refresh Token에 연결된 현재 로그인 세션을 종료합니다.

          - `Authorization`: 유효한 Bearer Access Token이 필요합니다.
          - `refreshToken`: 종료할 세션의 Refresh Token을 필수로 전달합니다.
          - 다른 기기의 로그인 세션은 유지합니다.
          - 이미 삭제되었거나 현재 회원 소유가 아닌 Refresh Token은 세션을 삭제하지 않습니다.
          - 성공 시 `204 No Content`를 반환하며 응답 본문은 없습니다.
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "로그아웃 성공 (응답 본문 없음)", content = @Content),
    @ApiResponse(
        responseCode = "400",
        description = "Refresh Token 누락",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "요청 본문 누락 또는 JSON 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"요청값이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "Refresh Token 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"Refresh Token은 필수입니다.\"}")
                })),
    @ApiResponse(
        responseCode = "401",
        description = "인증 필요",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"AUTHENTICATION_REQUIRED\",\"message\":\"인증이 필요합니다.\"}"))),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}")))
  })
  ResponseEntity<Void> logout(
      @Parameter(hidden = true) Authentication authentication, LogoutRequest request);

  /**
   * 이메일의 사용 가능 여부를 확인한다.
   *
   * @param email 확인할 이메일
   * @return 이메일과 사용 가능 여부
   */
  @Operation(
      summary = "이메일 중복 확인",
      description =
          """
          LOCAL 회원가입에 사용할 이메일의 사용 가능 여부를 확인합니다.

          - `email`: 필수 입력값이며 최대 100자입니다.
          - 앞뒤 공백을 제거하고 영문을 소문자로 변환한 이메일로 중복 여부를 확인합니다.
          - 이미 등록된 LOCAL 이메일은 오류가 아닌 `available: false`로 반환합니다.
          - 이 조회는 회원가입 시의 중복 검증을 대신하지 않습니다.
          """)
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "조회 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples = {
                  @ExampleObject(
                      name = "사용 가능",
                      value =
                          """
                          {
                            "success": true,
                            "data": {
                              "email": "user@example.com",
                              "available": true
                            }
                          }
                          """),
                  @ExampleObject(
                      name = "이미 사용 중",
                      value =
                          """
                          {
                            "success": true,
                            "data": {
                              "email": "user@example.com",
                              "available": false
                            }
                          }
                          """)
                })),
    @ApiResponse(
        responseCode = "400",
        description = "이메일 누락 또는 100자 초과",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "이메일 누락",
                      value =
                          """
                                                                            {
                                                                              "success": false,
                                                                              "code": "INVALID_REQUEST",
                                                                              "message": "이메일은 필수입니다."
                                                                            }
                                                                            """),
                  @ExampleObject(
                      name = "이메일 100자 초과",
                      value =
                          """
                                                                            {
                                                                              "success": false,
                                                                              "code": "INVALID_REQUEST",
                                                                              "message": "이메일은 100자 이하로 입력해 주세요."
                                                                            }
                                                                            """)
                }))
  })
  ResponseEntity<CommonResponse<EmailAvailabilityResponse>> checkEmail(
      @Parameter(
              description = "사용 가능 여부를 확인할 이메일입니다.",
              example = "user@example.com",
              required = true,
              schema = @Schema(maxLength = 100))
          String email);

  /**
   * LOCAL·GOOGLE·KAKAO 회원가입, 선택적 프로필 이미지 등록 및 자동 로그인을 처리한다.
   *
   * @param request 회원가입 요청
   * @return 회원 정보, 프로필 이미지 등록 결과와 로그인 토큰
   */
  @Operation(
      summary = "회원가입 (LOCAL / GOOGLE / KAKAO)",
      description =
          """
                    LOCAL, GOOGLE, KAKAO 회원가입을 처리하고 선택한 프로필 이미지를 등록한 후 로그인 토큰을 발급합니다.
                    별도의 Access Token 없이 호출할 수 있습니다.

                    ### 가입 방식별 인증 정보
                    - `LOCAL` 또는 provider 생략: 이메일, 회원가입 목적의 이메일 인증 완료 토큰(`emailVerificationToken`), 비밀번호가 필요합니다.
                    - LOCAL은 이메일 앞뒤 공백을 제거하고 영문을 소문자로 변환합니다. 이메일은 100자 이하이며 `signupToken`은 입력할 수 없습니다.
                    - LOCAL 비밀번호는 10~72자, UTF-8 기준 72바이트 이하이며 영문, 숫자, ASCII 특수문자를 각각 1개 이상 포함해야 합니다. 금칙어 비밀번호는 사용할 수 없습니다.
                    - `GOOGLE`: Google 로그인 API에서 신규 회원에게 발급한 `signupToken`을 전달합니다.
                    - `KAKAO`: Kakao 로그인 API에서 신규 회원에게 발급한 `signupToken`을 전달합니다.
                    - 소셜 가입 토큰은 해당 제공자의 인증 정보에만 사용할 수 있으며, `email`, `emailVerificationToken`, `password`는 입력할 수 없습니다.
                    - GOOGLE·KAKAO 회원은 이메일을 저장하지 않고 제공자의 고유 ID로 식별합니다. 응답의 `email`은 null입니다.

                    ### 공통 입력 및 약관 동의
                    - `nickname`: 앞뒤 공백 제거 후 한글, 영문, 숫자로만 구성된 2~8자입니다. 금칙어와 중복 닉네임은 사용할 수 없습니다.
                    - `agreements`: 현재 적용 중인 약관 코드별 Boolean 동의값입니다.
                    - 필수 약관: `TOS`, `ACCOUNT_PRIVACY`는 모두 true여야 합니다.
                    - 선택 약관: `PREFERENCE`, `PROFILE_IMAGE`는 생략하거나 true/false로 전달할 수 있습니다. 프로필 이미지를 첨부하면 `PROFILE_IMAGE`는 반드시 true여야 합니다.
                    - 알 수 없는 약관 코드 또는 null 동의값은 허용하지 않습니다.
                    - 선호 지역, 선호 테마 및 커플 연결은 이 API에서 설정하지 않습니다.

                    ### 요청 형식
                    - `application/json`: 이미지를 첨부하지 않는 기존 회원가입 요청 형식입니다. 기존 가입 방식별 JSON 예시를 사용합니다.
                    - `multipart/form-data`: 이미지와 회원가입 정보를 함께 전달하는 요청 형식입니다.
                    - `request` (필수): `application/json` 타입의 JSON 파트입니다. JSON 회원가입과 동일한 필드를 전달합니다.
                    - `file` (선택): 프로필 이미지 파일 파트입니다. 사진을 선택하지 않았다면 파트를 생략합니다.

                    #### Multipart 요청 예시 (JavaScript)
                    ```javascript
                    const formData = new FormData();
                    formData.append('request', new Blob([JSON.stringify(signupRequest)], {
                      type: 'application/json'
                    }));
                    if (profileFile) {
                      formData.append('file', profileFile);
                    }
                    await fetch('/api/v1/auth/signup', {
                      method: 'POST',
                      body: formData
                    });
                    ```
                    - `signupRequest`는 가입 방식별 JSON 객체이며, 파일을 첨부할 경우 `agreements.PROFILE_IMAGE`를 true로 전달합니다.
                    - 브라우저에서 FormData를 전송할 때 Content-Type을 직접 지정하지 않습니다. 브라우저가 multipart boundary를 포함하여 설정합니다.

                    ### 프로필 이미지 등록 정책
                    - 업로드 파일은 최대 1개이며 허용 확장자는 jpg, jpeg, png, webp입니다.
                    - 최대 파일 크기 10MB, 전체 Multipart 요청 크기 32MB 설정을 적용합니다.
                    - 파일명, 파일 크기, 확장자, 선언된 MIME 타입과 실제 파일 형식을 검증합니다.
                    - 이미지 입력 및 약관 동의는 회원 생성 전에 검증합니다. 사전 검증에 실패한 요청은 회원을 생성하지 않습니다.
                    - 외부 파일 업로드는 회원 생성 커밋 후 수행합니다. 이미지 메타데이터와 회원 프로필 URL은 기존 파일 등록 처리에 따라 함께 저장합니다.
                    - 이미지 미첨부 시 기본 이미지를 유지하고 응답의 profileImage는 null입니다. 등록 실패로 응답한 경우에는 실제 등록 여부를 프로필 조회로 확인할 수 있습니다.

                    ### 회원가입 및 자동 로그인 처리
                    1. 가입 방식별 인증 정보, 닉네임, 약관 동의와 이미지 입력을 검증합니다.
                    2. 회원, 기본 USER 권한, 약관 동의를 저장하고 회원가입 트랜잭션을 커밋합니다.
                    3. 기존 정책에 따라 가입 인증 토큰 무효화를 시도합니다. 커밋 후 토큰 정리 장애가 발생해도 가입 결과를 유지합니다.
                    4. 첨부한 이미지가 있으면 프로필 이미지 등록을 진행합니다.
                    5. 활성 회원 상태와 실제 저장된 권한을 확인하여 기존 로그인 방식으로 Access Token과 Refresh Token을 발급합니다.
                    - Access Token은 JWT이며 Refresh Token은 기존 Redis 세션 관리 방식으로 발급합니다.
                    - `expiresIn`은 Access Token 유효 시간(초)이며 서버 설정에 따라 달라집니다.

                    ### 응답 및 후속 처리 결과 (`201 Created`)
                    - `success: true`는 회원 생성이 완료되었음을 의미합니다. 이미지 등록과 자동 로그인은 각 응답 필드로 판단합니다.

                    | profileImageStatus | profileImage | 의미 |
                    | --- | --- | --- |
                    | NOT_REQUESTED | null | 이미지를 첨부하지 않았습니다. |
                    | UPLOADED | 등록한 URL | 이미지 등록이 완료되었습니다. |
                    | FAILED | null | 이미지 등록 성공을 확인하지 못했습니다. |

                    - 파일 오류, 약관 동의 상태 변경, 저장소 접근 장애, 일시적 데이터 접근 오류 또는 트랜잭션 생성·시간 초과·시스템 오류가 발생하면 회원가입을 유지하고 자동 로그인을 계속 진행합니다.
                    - 자동 로그인 중 저장소 접근 장애, 일시적 데이터 접근 오류, Redis 명령 실행 오류, 트랜잭션 생성·시간 초과·시스템 오류 또는 JWT 발급 장애가 발생하면 회원 및 이미지 등록 결과를 유지하며 `accessToken`, `refreshToken`, `expiresIn`을 모두 null로 반환합니다.
                    - 이미지와 자동 로그인에 모두 장애가 발생해도 회원 생성이 완료되었다면 두 실패 결과를 함께 반환합니다.
                    - 회원 탈퇴에 따른 상태 검증 오류, 잘못된 SQL이나 트랜잭션 사용 오류 등 부분 성공 대상이 아닌 예외는 전파합니다.
                    - 예상하지 못한 서버 오류는 Spring의 기본 오류 응답이 반환될 수 있으며, 500 응답 예시는 회원 생성 전 FILE_READ_FAILED에 해당합니다.

                    ### 실패한 기능 재시도
                    - 201 응답을 받았다면 회원가입 API를 다시 호출하지 않습니다.
                    - 토큰이 null이면 POST /api/v1/auth/login 또는 새 Google·Kakao 인증을 통해 로그인합니다. 이미 사용한 가입 토큰으로 로그인할 수 없습니다.
                    - 이미지 등록 실패 시 로그인 후 GET /api/v1/members/me로 실제 등록 상태를 확인하고, 필요한 경우 POST /api/v1/members/me/profile-image로 이미지를 등록합니다.
                    - 응답이 유실되거나 커밋 결과를 확인하지 못했다면 무조건 가입을 반복하지 말고 기존 계정의 로그인 가능 여부를 먼저 확인합니다.

                    ### 탈퇴 및 재가입
                    - 탈퇴 이전에 발급된 회원가입 인증 토큰은 사용할 수 없습니다.
                    - 동일 계정으로 재가입하려면 새로운 인증 절차가 필요합니다.
                    """,
      requestBody =
          @RequestBody(
              required = true,
              description =
                  "가입 방식별 인증 정보, 닉네임 및 약관 동의 여부. Multipart 요청은 request(JSON)와 선택적 file 파트를 전달합니다.",
              content = {
                @Content(
                    mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = SignupRequest.class),
                    examples = {
                      @ExampleObject(
                          name = "LOCAL 회원가입",
                          value =
                              """
                                                                      {
                                                                        "provider": "LOCAL",
                                                                        "email": "user@example.com",
                                                                        "emailVerificationToken": "example-verification-token",
                                                                        "password": "ExamplePassword123!",
                                                                        "nickname": "유저",
                                                                        "agreements": {
                                                                          "TOS": true,
                                                                          "ACCOUNT_PRIVACY": true,
                                                                          "PREFERENCE": false,
                                                                          "PROFILE_IMAGE": false
                                                                        }
                                                                      }
                                                                      """),
                      @ExampleObject(
                          name = "GOOGLE 회원가입",
                          value =
                              """
                                                                      {
                                                                        "provider": "GOOGLE",
                                                                        "signupToken": "example-signup-token",
                                                                        "nickname": "유저",
                                                                        "agreements": {
                                                                          "TOS": true,
                                                                          "ACCOUNT_PRIVACY": true,
                                                                          "PREFERENCE": false,
                                                                          "PROFILE_IMAGE": false
                                                                        }
                                                                      }
                                                                      """),
                      @ExampleObject(
                          name = "KAKAO 회원가입",
                          value =
                              """
                                                                  {
                                                                    "provider": "KAKAO",
                                                                    "signupToken": "example-kakao-signup-token",
                                                                    "nickname": "오늘이",
                                                                    "agreements": {
                                                                      "TOS": true,
                                                                      "ACCOUNT_PRIVACY": true,
                                                                      "PREFERENCE": false,
                                                                      "PROFILE_IMAGE": false
                                                                    }
                                                                  }
                                                                  """)
                    }),
                @Content(
                    mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
                    schema =
                        @Schema(
                            type = "object",
                            requiredProperties = {"request"}),
                    schemaProperties = {
                      @SchemaProperty(
                          name = "request",
                          schema = @Schema(implementation = SignupRequest.class)),
                      @SchemaProperty(
                          name = "file",
                          schema = @Schema(type = "string", format = "binary"))
                    },
                    encoding =
                        @Encoding(name = "request", contentType = MediaType.APPLICATION_JSON_VALUE))
              }))
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description = "회원가입 성공 (이미지 등록 및 자동 로그인 결과 포함)",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples = {
                  @ExampleObject(
                      name = "LOCAL 회원가입 성공",
                      value =
                          """
                                                                  {
                                                                    "success": true,
                                                                    "data": {
                                                                      "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                                                      "email": "user@example.com",
                                                                      "nickname": "유저",
                                                                      "coupleConnected": false,
                                                                      "createdAt": "2026-10-11T09:00:00",
                                                                      "profileImage": null,
                                                                      "profileImageStatus": "NOT_REQUESTED",
                                                                      "accessToken": "eyJ...",
                                                                      "refreshToken": "example-refresh-token",
                                                                      "expiresIn": 3600
                                                                    }
                                                                  }
                                                                  """),
                  @ExampleObject(
                      name = "GOOGLE·KAKAO 회원가입 성공",
                      value =
                          """
                                                                  {
                                                                    "success": true,
                                                                    "data": {
                                                                      "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                                                      "email": null,
                                                                      "nickname": "오늘이",
                                                                      "coupleConnected": false,
                                                                      "createdAt": "2026-10-11T09:00:00",
                                                                      "profileImage": null,
                                                                      "profileImageStatus": "NOT_REQUESTED",
                                                                      "accessToken": "eyJ...",
                                                                      "refreshToken": "example-refresh-token",
                                                                      "expiresIn": 3600
                                                                    }
                                                                  }
                                                                  """),
                  @ExampleObject(
                      name = "프로필 이미지 등록 및 자동 로그인 성공",
                      value =
                          """
                                                                  {
                                                                    "success": true,
                                                                    "data": {
                                                                      "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                                                      "email": "user@example.com",
                                                                      "nickname": "오늘이",
                                                                      "coupleConnected": false,
                                                                      "createdAt": "2026-10-11T09:00:00",
                                                                      "profileImage": "https://example.com/profile.png",
                                                                      "profileImageStatus": "UPLOADED",
                                                                      "accessToken": "eyJ...",
                                                                      "refreshToken": "example-refresh-token",
                                                                      "expiresIn": 3600
                                                                    }
                                                                  }
                                                                  """),
                  @ExampleObject(
                      name = "프로필 이미지 등록 실패",
                      value =
                          """
                                                                  {
                                                                    "success": true,
                                                                    "data": {
                                                                      "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                                                      "email": "user@example.com",
                                                                      "nickname": "오늘이",
                                                                      "coupleConnected": false,
                                                                      "createdAt": "2026-10-11T09:00:00",
                                                                      "profileImage": null,
                                                                      "profileImageStatus": "FAILED",
                                                                      "accessToken": "eyJ...",
                                                                      "refreshToken": "example-refresh-token",
                                                                      "expiresIn": 3600
                                                                    }
                                                                  }
                                                                  """),
                  @ExampleObject(
                      name = "자동 로그인 실패",
                      value =
                          """
                                                                  {
                                                                    "success": true,
                                                                    "data": {
                                                                      "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                                                      "email": "user@example.com",
                                                                      "nickname": "오늘이",
                                                                      "coupleConnected": false,
                                                                      "createdAt": "2026-10-11T09:00:00",
                                                                      "profileImage": "https://example.com/profile.png",
                                                                      "profileImageStatus": "UPLOADED",
                                                                      "accessToken": null,
                                                                      "refreshToken": null,
                                                                      "expiresIn": null
                                                                    }
                                                                  }
                                                                  """),
                  @ExampleObject(
                      name = "프로필 이미지 및 자동 로그인 실패",
                      value =
                          """
                                                                  {
                                                                    "success": true,
                                                                    "data": {
                                                                      "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                                                      "email": "user@example.com",
                                                                      "nickname": "오늘이",
                                                                      "coupleConnected": false,
                                                                      "createdAt": "2026-10-11T09:00:00",
                                                                      "profileImage": null,
                                                                      "profileImageStatus": "FAILED",
                                                                      "accessToken": null,
                                                                      "refreshToken": null,
                                                                      "expiresIn": null
                                                                    }
                                                                  }
                                                                  """)
                })),
    @ApiResponse(
        responseCode = "400",
        description = "필수 입력, 형식, 약관 동의, 이미지, 이메일 인증 또는 소셜 가입 토큰 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "필수 request 파트 누락 또는 JSON 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"요청값이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "프로필 이미지 약관 미동의",
                      value =
                          "{\"success\":false,\"code\":\"PROFILE_IMAGE_CONSENT_REQUIRED\",\"message\":\"프로필 이미지 등록을 위한 약관 동의가 필요합니다.\"}"),
                  @ExampleObject(
                      name = "파일 목록 오류",
                      value =
                          "{\"success\":false,\"code\":\"FILE_INVALID_FILES\",\"message\":\"업로드할 파일과 사용처를 지정해 주세요.\"}"),
                  @ExampleObject(
                      name = "파일명 오류",
                      value =
                          "{\"success\":false,\"code\":\"FILE_INVALID_NAME\",\"message\":\"유효한 원본 파일명이 필요합니다.\"}"),
                  @ExampleObject(
                      name = "빈 파일 또는 파일 크기 오류",
                      value =
                          "{\"success\":false,\"code\":\"FILE_INVALID_SIZE\",\"message\":\"파일 크기가 허용 범위를 벗어났습니다.\"}"),
                  @ExampleObject(
                      name = "허용하지 않는 확장자",
                      value =
                          "{\"success\":false,\"code\":\"FILE_UNSUPPORTED_EXTENSION\",\"message\":\"허용 확장자는 jpg/jpeg/png/webp/pdf입니다.\"}"),
                  @ExampleObject(
                      name = "이미지가 아닌 파일",
                      value =
                          "{\"success\":false,\"code\":\"FILE_PROFILE_IMAGE_REQUIRED\",\"message\":\"프로필에는 이미지만 업로드할 수 있습니다.\"}"),
                  @ExampleObject(
                      name = "프로필 이미지 개수 초과",
                      value =
                          "{\"success\":false,\"code\":\"FILE_PROFILE_LIMIT_EXCEEDED\",\"message\":\"프로필 이미지는 하나만 업로드할 수 있습니다.\"}"),
                  @ExampleObject(
                      name = "MIME 불일치",
                      value =
                          "{\"success\":false,\"code\":\"FILE_MIME_MISMATCH\",\"message\":\"확장자와 MIME이 일치하지 않습니다.\"}"),
                  @ExampleObject(
                      name = "실제 파일 형식 불일치",
                      value =
                          "{\"success\":false,\"code\":\"FILE_CONTENT_MISMATCH\",\"message\":\"파일의 실제 형식이 확장자 및 MIME과 일치하지 않습니다.\"}"),
                  @ExampleObject(
                      name = "이메일 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"이메일은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "이메일 100자 초과",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"이메일은 100자 이하로 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "이메일 인증 토큰 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"이메일 인증 토큰은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "비밀번호 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호는 필수입니다.\"}"),
                  @ExampleObject(
                      name = "비밀번호 길이 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호는 10자 이상 72자 이하로 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "비밀번호 바이트 초과",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호는 UTF-8 기준 72바이트 이하로 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "비밀번호 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호는 영문, 숫자, 특수문자를 각각 1개 이상 포함해야 합니다.\"}"),
                  @ExampleObject(
                      name = "금칙어 비밀번호",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"쉽게 추측되거나 유출된 비밀번호입니다. 다른 비밀번호를 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "LOCAL 가입에 소셜 토큰 입력",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"LOCAL 회원가입에는 signupToken을 사용할 수 없습니다.\"}"),
                  @ExampleObject(
                      name = "Google 가입 토큰 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"Google 회원가입 토큰은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "Google 가입에 로컬 정보 입력",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"GOOGLE 회원가입에는 이메일 인증 정보나 비밀번호를 입력할 수 없습니다.\"}"),
                  @ExampleObject(
                      name = "Kakao 가입 토큰 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"Kakao 회원가입 토큰은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "Kakao 가입에 로컬 정보 입력",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"KAKAO 회원가입에는 이메일 인증 정보나 비밀번호를 입력할 수 없습니다.\"}"),
                  @ExampleObject(
                      name = "닉네임 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"닉네임은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "닉네임 길이 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"닉네임은 2자 이상 8자 이하이어야 합니다.\"}"),
                  @ExampleObject(
                      name = "닉네임 문자 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"닉네임은 한글, 영문, 숫자만 사용할 수 있습니다.\"}"),
                  @ExampleObject(
                      name = "닉네임 금칙어",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"사용할 수 없는 닉네임입니다.\"}"),
                  @ExampleObject(
                      name = "약관 동의 정보 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"약관 동의 정보는 필수입니다.\"}"),
                  @ExampleObject(
                      name = "알 수 없는 약관 코드",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"유효하지 않은 약관 코드가 포함되어 있습니다.\"}"),
                  @ExampleObject(
                      name = "약관 동의값 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"약관 동의 여부를 확인해 주세요.\"}"),
                  @ExampleObject(
                      name = "필수 약관 미동의",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"필수 약관과 동의 항목을 확인해 주세요.\"}"),
                  @ExampleObject(
                      name = "이메일 인증 토큰 오류",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_VERIFICATION_TOKEN_INVALID\",\"message\":\"이메일 인증 정보가 유효하지 않습니다.\"}"),
                  @ExampleObject(
                      name = "Google 가입 토큰 오류",
                      value =
                          "{\"success\":false,\"code\":\"GOOGLE_SIGNUP_TOKEN_INVALID\",\"message\":\"Google 회원가입 인증 정보가 만료되었거나 유효하지 않습니다.\"}"),
                  @ExampleObject(
                      name = "Kakao 가입 토큰 오류",
                      value =
                          "{\"success\":false,\"code\":\"KAKAO_SIGNUP_TOKEN_INVALID\",\"message\":\"Kakao 회원가입 인증 정보가 만료되었거나 유효하지 않습니다.\"}")
                })),
    @ApiResponse(
        responseCode = "404",
        description = "가입 후 회원이 비활성화되었거나 존재하지 않아 후속 처리를 수행할 수 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"MEMBER_NOT_FOUND\",\"message\":\"회원을 찾을 수 없습니다.\"}"))),
    @ApiResponse(
        responseCode = "409",
        description = "이메일, 닉네임 또는 소셜 계정 중복",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "이메일 중복",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_ALREADY_EXISTS\",\"message\":\"이미 사용 중인 이메일입니다.\"}"),
                  @ExampleObject(
                      name = "닉네임 중복",
                      value =
                          "{\"success\":false,\"code\":\"NICKNAME_ALREADY_EXISTS\",\"message\":\"이미 사용 중인 닉네임입니다.\"}"),
                  @ExampleObject(
                      name = "Google 계정 중복",
                      value =
                          "{\"success\":false,\"code\":\"GOOGLE_ACCOUNT_ALREADY_EXISTS\",\"message\":\"이미 가입된 Google 계정입니다.\"}"),
                  @ExampleObject(
                      name = "Kakao 계정 중복",
                      value =
                          """
                                                                  {
                                                                    "success": false,
                                                                    "code": "KAKAO_ACCOUNT_ALREADY_EXISTS",
                                                                    "message": "이미 가입된 Kakao 계정입니다."
                                                                  }
                                                                  """)
                })),
    @ApiResponse(
        responseCode = "413",
        description = "Multipart 파일 또는 요청 크기 제한 초과",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"PAYLOAD_TOO_LARGE\",\"message\":\"요청 크기가 허용 범위를 초과했습니다.\"}"))),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 또는 request 파트의 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}"))),
    @ApiResponse(
        responseCode = "500",
        description = "회원 생성 전 파일 읽기 실패 (공통 오류 응답)",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"FILE_READ_FAILED\",\"message\":\"업로드 파일을 읽을 수 없습니다.\"}")))
  })
  ResponseEntity<CommonResponse<SignupResponse>> signup(SignupRequest request);

  /**
   * 이메일 인증번호를 발급하고 발송한다.
   *
   * @param request 인증번호 발급 요청
   * @return 인증번호 유효 시간과 재발송 대기 시간
   */
  @Operation(
      summary = "이메일 인증번호 발송",
      description =
          """
                    회원가입 또는 비밀번호 재설정을 위한 이메일 인증번호를 발송합니다.

                    ### 요청 및 인증 목적
                    - `email`: 필수 입력값이며 최대 100자입니다.
                    - `purpose`: 인증 목적을 필수로 전달합니다.
                    - `SIGNUP`: 회원가입
                    - `PASSWORD_RESET`: 비밀번호 재설정
                    - 비밀번호 재설정은 활성 LOCAL 회원에게만 메일을 발송합니다.
                    - 재설정 대상 회원이 없는 경우에도 동일한 성공 응답과 발송 제한을 적용합니다.

                    ### 발송 정책
                    - 인증번호는 숫자 6자리이며 30분 동안 유효합니다.
                    - 동일 인증 목적의 일반 재발송은 1분 후 가능합니다.
                    - 동일 이메일의 발송 시도는 인증 목적과 관계없이 합산합니다.
                    - 10분 이내 최대 5회까지 발송할 수 있으며, 한도에 도달하면 30분간 추가 발송을 제한합니다.
                    - 실패한 이메일 발송 시도도 발송 횟수에 포함합니다.

                    - 성공 시 `expiresIn`(인증번호 유효 시간)과 `resendAvailableIn`(재발송 대기 시간)을 초 단위로 반환합니다.

                    ### 재발송
                    - 발송 성공 후 기존 인증번호를 교체하고 입력 실패 횟수를 초기화합니다.
                    - 일반 재발송에 실패하면 기존 유효 인증번호를 유지합니다.
                    - 단, 3회 오입력으로 무효화된 번호는 복구하지 않습니다.
                    - 비밀번호 재설정 인증번호는 발급 당시 회원에게만 사용할 수 있습니다.
                    """,
      requestBody =
          @RequestBody(
              required = true,
              description = "이메일과 인증 목적을 전달합니다.",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = EmailVerificationRequest.class),
                      examples = {
                        @ExampleObject(
                            name = "회원가입 인증번호 발송",
                            value =
                                """
                                                    {
                                                      "email": "user@example.com",
                                                      "purpose": "SIGNUP"
                                                    }
                                                    """),
                        @ExampleObject(
                            name = "비밀번호 재설정 인증번호 발송",
                            value =
                                """
                                                    {
                                                      "email": "user@example.com",
                                                      "purpose": "PASSWORD_RESET"
                                                    }
                                                    """)
                      })))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "인증번호 발송 요청 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples = {
                  @ExampleObject(
                      name = "회원가입 인증번호 발송",
                      value =
                          """
                                                                            {
                                                                              "success": true,
                                                                              "data": {
                                                                                "email": "user@example.com",
                                                                                "purpose": "SIGNUP",
                                                                                "expiresIn": 1800,
                                                                                "resendAvailableIn": 60
                                                                              }
                                                                            }
                                                                            """),
                  @ExampleObject(
                      name = "비밀번호 재설정 인증번호 발송 요청",
                      value =
                          """
                                                                            {
                                                                              "success": true,
                                                                              "data": {
                                                                                "email": "user@example.com",
                                                                                "purpose": "PASSWORD_RESET",
                                                                                "expiresIn": 1800,
                                                                                "resendAvailableIn": 60
                                                                              }
                                                                            }
                                                                            """)
                })),
    @ApiResponse(
        responseCode = "400",
        description = "요청값 오류, 재발송 대기 또는 발송 횟수 제한",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "요청 본문 누락, JSON 형식 오류 또는 지원하지 않는 인증 목적",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"요청값이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "이메일 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"이메일은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "이메일 100자 초과",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"이메일은 100자 이하로 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "인증 목적 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"인증 목적은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "1분 재발송 제한",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_VERIFICATION_RESEND_TOO_SOON\",\"message\":\"인증번호는 1분 후 다시 요청할 수 있습니다.\"}"),
                  @ExampleObject(
                      name = "30분 발송 제한",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_VERIFICATION_SEND_LIMIT_EXCEEDED\",\"message\":\"이메일 인증 요청 횟수를 초과했습니다. 30분 후 다시 시도해 주세요.\"}")
                })),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}"))),
    @ApiResponse(
        responseCode = "500",
        description = "인증 이메일 발송 또는 인증번호 활성화 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "인증 이메일 발송 실패",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_DELIVERY_FAILED\",\"message\":\"인증 이메일 발송에 실패했습니다.\"}"),
                  @ExampleObject(
                      name = "인증번호 활성화 실패",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_VERIFICATION_ACTIVATION_FAILED\",\"message\":\"인증번호 발송 후 인증 상태 저장에 실패했습니다. 잠시 후 다시 시도해 주세요.\"}")
                }))
  })
  ResponseEntity<CommonResponse<EmailVerificationResponse>> issueEmailVerification(
      EmailVerificationRequest request);

  /**
   * 이메일 인증번호를 검증하고 완료 토큰을 발급한다.
   *
   * @param request 인증번호 확인 요청
   * @return 인증 완료 토큰과 유효 시간
   */
  @Operation(
      summary = "이메일 인증번호 확인",
      description =
          """
                    이메일로 발송된 인증번호를 확인하고 인증 완료 토큰을 발급합니다.

                    ### 요청 및 인증 완료
                    - `email`: 필수 입력값이며 최대 100자입니다.
                    - `verificationCode`: 앞자리 0을 포함할 수 있는 숫자 6자리 문자열입니다.
                    - `purpose`: 인증번호 발송 시 사용한 인증 목적입니다.
                    - `SIGNUP`: `verificationToken`을 반환합니다.
                    - `PASSWORD_RESET`: `resetToken`을 반환합니다.
                    - 인증 완료 토큰은 30분 동안 유효하며 다른 목적의 API에는 사용할 수 없습니다.
                    - 인증에 성공한 인증번호는 재사용할 수 없습니다.
                    - 새 resetToken을 발급하면 이전 resetToken은 무효화됩니다.

                    ### 인증 실패 및 자동 재발급
                    - 인증번호가 올바르지 않으면 failureCount와 maxFailureCount를 반환합니다.
                    - 3회 오입력하면 기존 인증번호를 즉시 무효화하고 자동 재발급을 진행합니다.
                    - 기존 번호 무효화와 자동 재발급 진행 상태 선점은 원자적으로 처리합니다.
                    - 다른 인증번호 발급 요청이 진행 중이면 중복 발급하지 않으며 재발송 제한 오류를 반환합니다.
                    - 검증 중 인증번호가 교체되면 인증번호 만료 오류를 반환합니다.
                    - 자동 재발급 성공 시 failureCount와 maxFailureCount가 모두 3인 인증번호 오류를 반환하므로 새 번호를 입력해야 합니다.
                    - 자동 재발급에는 1분 대기시간을 적용하지 않지만 발송 횟수 제한은 적용합니다.
                    - 자동 재발급 실패 또는 발송 제한 발생 시 기존 번호는 복구하지 않습니다.

                    ### 비밀번호 재설정 및 탈퇴
                    - 인증번호 발급 당시 회원과 현재 재설정 대상 회원이 일치해야 합니다.
                    - 재설정 대상 회원이 없거나 일치하지 않으면 인증번호 만료 오류를 반환합니다.
                    - 탈퇴 전 인증번호는 동일 이메일로 재가입한 회원에게 사용할 수 없습니다.
                    - 탈퇴 시 기존 회원가입 및 재설정 인증정보는 무효화됩니다.
                    """,
      requestBody =
          @RequestBody(
              required = true,
              description = "이메일, 인증번호 및 인증 목적을 전달합니다.",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = EmailVerificationConfirmRequest.class),
                      examples = {
                        @ExampleObject(
                            name = "회원가입 이메일 인증",
                            value =
                                """
                                                    {
                                                      "email": "user@example.com",
                                                      "verificationCode": "012345",
                                                      "purpose": "SIGNUP"
                                                    }
                                                    """),
                        @ExampleObject(
                            name = "비밀번호 재설정 이메일 인증",
                            value =
                                """
                                                    {
                                                      "email": "user@example.com",
                                                      "verificationCode": "012345",
                                                      "purpose": "PASSWORD_RESET"
                                                    }
                                                    """)
                      })))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "이메일 인증 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples = {
                  @ExampleObject(
                      name = "회원가입 이메일 인증 성공",
                      value =
                          """
                                                                            {
                                                                              "success": true,
                                                                              "data": {
                                                                                "verificationToken": "example-verification-token",
                                                                                "expiresIn": 1800
                                                                              }
                                                                            }
                                                                            """),
                  @ExampleObject(
                      name = "비밀번호 재설정 이메일 인증 성공",
                      value =
                          """
                                                                            {
                                                                              "success": true,
                                                                              "data": {
                                                                                "resetToken": "example-reset-token",
                                                                                "expiresIn": 1800
                                                                              }
                                                                            }
                                                                            """)
                })),
    @ApiResponse(
        responseCode = "400",
        description = "요청값 오류, 인증번호 오류·만료 또는 재발급 제한",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "요청 본문 누락, JSON 형식 오류 또는 지원하지 않는 인증 목적",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"요청값이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "이메일 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"이메일은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "이메일 100자 초과",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"이메일은 100자 이하로 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "인증번호 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"인증번호는 필수입니다.\"}"),
                  @ExampleObject(
                      name = "인증번호 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"인증번호는 숫자 6자리로 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "인증 목적 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"인증 목적은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "인증번호 오류",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_VERIFICATION_CODE_INVALID\",\"message\":\"인증번호가 올바르지 않습니다.\",\"failureCount\":1,\"maxFailureCount\":3}"),
                  @ExampleObject(
                      name = "3회 실패 및 재발급",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_VERIFICATION_CODE_INVALID\",\"message\":\"인증번호가 올바르지 않습니다.\",\"failureCount\":3,\"maxFailureCount\":3}"),
                  @ExampleObject(
                      name = "인증번호 만료, 교체 또는 인증 대상 불일치",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_VERIFICATION_CODE_EXPIRED\",\"message\":\"인증번호가 만료되었거나 존재하지 않습니다.\"}"),
                  @ExampleObject(
                      name = "인증번호 재발급 제한",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_VERIFICATION_SEND_LIMIT_EXCEEDED\",\"message\":\"이메일 인증 요청 횟수를 초과했습니다. 30분 후 다시 시도해 주세요.\"}"),
                  @ExampleObject(
                      name = "인증번호 자동 재발급 중 중복 요청",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_VERIFICATION_RESEND_TOO_SOON\",\"message\":\"인증번호는 1분 후 다시 요청할 수 있습니다.\"}")
                })),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}"))),
    @ApiResponse(
        responseCode = "500",
        description = "인증번호 자동 재발급 중 이메일 발송 또는 인증번호 활성화 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "인증 이메일 발송 실패",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_DELIVERY_FAILED\",\"message\":\"인증 이메일 발송에 실패했습니다.\"}"),
                  @ExampleObject(
                      name = "인증번호 활성화 실패",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_VERIFICATION_ACTIVATION_FAILED\",\"message\":\"인증번호 발송 후 인증 상태 저장에 실패했습니다. 잠시 후 다시 시도해 주세요.\"}")
                }))
  })
  ResponseEntity<CommonResponse<EmailVerificationConfirmResponse>> confirmEmailVerification(
      EmailVerificationConfirmRequest request);

  /**
   * 이메일 인증 완료 토큰으로 비밀번호를 재설정한다.
   *
   * @param request 비밀번호 재설정 요청
   * @return 응답 본문 없음
   */
  @Operation(
      summary = "비밀번호 재설정",
      description =
          """
                    이메일 인증을 완료한 LOCAL 회원의 비밀번호를 재설정합니다.

                    ### 인증 및 권한
                    - 로그인하지 않은 상태에서 호출할 수 있습니다.
                    - `resetToken`: `PASSWORD_RESET` 목적으로 발급한 인증 완료 토큰입니다.
                    - resetToken은 인증을 완료한 회원에게 연결되며 30분 동안 유효하고 한 번만 사용할 수 있습니다.
                    - 동일 회원에게 새 resetToken이 발급되면 이전 토큰은 무효화됩니다.
                    - 회원가입용 verificationToken은 사용할 수 없습니다.
                    - 탈퇴하거나 비활성화된 회원은 비밀번호를 재설정할 수 없습니다.
                    - 동일 이메일로 재가입하더라도 이전 회원의 resetToken은 사용할 수 없습니다.

                    ### 비밀번호 규칙 (`newPassword`)
                    - 10자 이상 72자 이하로 입력합니다.
                    - UTF-8 기준 최대 72바이트까지 입력할 수 있습니다.
                    - 영문, 숫자, 특수문자를 각각 1개 이상 포함해야 합니다.
                    - 금칙 비밀번호 및 기존 비밀번호와 동일한 값은 사용할 수 없습니다.

                    ### 재설정 완료
                    - 로그인 실패 횟수를 초기화하고 로그인 잠금을 해제합니다.
                    - 기존 로그인 세션은 유지합니다.
                    - 자동 로그인하거나 새로운 로그인 토큰을 발급하지 않습니다.
                    - 성공 시 HTTP 204를 반환하며 응답 본문은 없습니다.

                    ### 주의사항
                    - resetToken이 만료되거나 유효하지 않으면 이메일 인증을 다시 진행해야 합니다.
                    - 서버 오류로 재설정에 실패하고 토큰이 이미 소비된 경우에도 이메일 인증을 다시 진행해야 합니다.
                    """,
      requestBody =
          @RequestBody(
              required = true,
              description = "이메일 인증 후 받은 resetToken과 새 비밀번호를 전달합니다. 이메일이나 회원 식별자는 전달하지 않습니다.",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = PasswordResetRequest.class),
                      examples = {
                        @ExampleObject(
                            name = "비밀번호 재설정 요청",
                            value =
                                """
                                                    {
                                                      "resetToken": "example-reset-token",
                                                      "newPassword": "NewPassword123!"
                                                    }
                                                    """)
                      })))
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "비밀번호 재설정 성공 (응답 본문 없음)", content = @Content),
    @ApiResponse(
        responseCode = "400",
        description = "요청값, 비밀번호 정책 또는 재설정 토큰 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "요청 본문 누락 또는 JSON 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"요청값이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "재설정 토큰 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호 재설정 토큰은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "새 비밀번호 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"새 비밀번호는 필수입니다.\"}"),
                  @ExampleObject(
                      name = "비밀번호 길이 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호는 10자 이상 72자 이하로 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "비밀번호 UTF-8 바이트 초과",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호는 UTF-8 기준 72바이트 이하로 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "비밀번호 문자 조합 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호는 영문, 숫자, 특수문자를 각각 1개 이상 포함해야 합니다.\"}"),
                  @ExampleObject(
                      name = "재설정 토큰 만료 또는 무효",
                      value =
                          "{\"success\":false,\"code\":\"EMAIL_VERIFICATION_TOKEN_INVALID\",\"message\":\"이메일 인증 정보가 유효하지 않습니다.\"}"),
                  @ExampleObject(
                      name = "기존 비밀번호와 동일",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"기존 비밀번호와 다른 비밀번호를 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "비밀번호 금칙어",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"쉽게 추측되거나 유출된 비밀번호입니다. 다른 비밀번호를 입력해 주세요.\"}")
                })),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}")))
  })
  ResponseEntity<Void> resetPassword(PasswordResetRequest request);

  /**
   * Refresh Token을 검증하고 새로운 인증 토큰을 발급한다.
   *
   * <p>유효한 Refresh Token으로 요청하면 새로운 Access Token과 Refresh Token을 발급한다. 기존 Refresh Token은 즉시 무효화되며,
   * 로그인 세션 ID는 유지된다.
   *
   * <p>클라이언트는 갱신 응답으로 받은 새 Refresh Token을 저장하고 이후 토큰 갱신 요청에 사용해야 한다.
   *
   * @param request 기존 Refresh Token이 포함된 토큰 갱신 요청
   * @return 새 Access Token, 새 Refresh Token 및 Access Token 유효 시간
   */
  @Operation(
      summary = "토큰 갱신",
      description =
          """
          유효한 Refresh Token을 확인하고 새 Access Token과 Refresh Token을 발급합니다.

          - `refreshToken`: 현재 유효한 Refresh Token을 필수로 전달합니다. Access Token은 필요하지 않습니다.
          - 기존 Refresh Token은 즉시 무효화되며 로그인 세션 ID는 유지됩니다.
          - 새로 발급된 Refresh Token으로 이후 갱신을 요청해야 합니다.
          - 유효하지 않거나 이미 사용된 Refresh Token 또는 비활성화된 회원의 토큰은 `401 REFRESH_TOKEN_INVALID`를 반환합니다.
          - `expiresIn`: Access Token 유효 시간(초)이며 서버 설정에 따라 달라집니다.
          """)
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "토큰 갱신 및 Refresh Token 회전 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": true,
                              "data": {
                                "accessToken": "eyJ...",
                                "refreshToken": "new-refresh-token",
                                "expiresIn": 3600
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "400",
        description = "Refresh Token 누락",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "요청 본문 누락 또는 JSON 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"요청값이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "Refresh Token 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"Refresh Token은 필수입니다.\"}")
                })),
    @ApiResponse(
        responseCode = "401",
        description = "Refresh Token이 유효하지 않거나 이미 사용된 경우",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"REFRESH_TOKEN_INVALID\",\"message\":\"Refresh Token이 유효하지 않습니다.\"}"))),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}")))
  })
  ResponseEntity<CommonResponse<TokenRefreshResponse>> refresh(TokenRefreshRequest request);
}
