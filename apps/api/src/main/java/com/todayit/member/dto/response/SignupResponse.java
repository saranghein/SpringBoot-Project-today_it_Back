package com.todayit.member.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.todayit.member.entity.Member;
import com.todayit.member.service.model.LoginResult;
import com.todayit.member.service.model.SignupResult;
import com.todayit.member.service.model.SignupResult.ProfileImageStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/**
 * 회원가입 성공 및 이미지 등록과 자동 로그인 처리 결과를 전달하는 응답이다.
 *
 * @param memberId 회원 식별자
 * @param email 회원 이메일
 * @param nickname 회원 닉네임
 * @param coupleConnected 커플 연결 여부
 * @param createdAt 회원 생성 시각
 * @param profileImage 등록한 프로필 이미지 URL. 미첨부 또는 등록 성공 미확인 시 null
 * @param profileImageStatus 이미지 등록 결과
 * @param accessToken 자동 로그인 Access Token. 발급 실패 시 null
 * @param refreshToken 자동 로그인 Refresh Token. 발급 실패 시 null
 * @param expiresIn Access Token 유효 시간(초). 발급 실패 시 null
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
@Schema(description = "회원가입 및 후속 처리 결과 응답입니다.")
public record SignupResponse(
    @Schema(
            description = "생성된 회원 식별자입니다.",
            example = "123e4567-e89b-12d3-a456-426614174000",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String memberId,
    @Schema(
            description =
                """
                LOCAL 회원 이메일입니다.

                - GOOGLE·KAKAO 회원은 `null`을 반환합니다.
                """,
            example = "user@example.com",
            nullable = true,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String email,
    @Schema(
            description = "회원 닉네임입니다.",
            example = "오늘이",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String nickname,
    @Schema(
            description =
                """
                커플 연결 여부입니다.

                - 회원가입 직후에는 `false`를 반환합니다.
                """,
            example = "false",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean coupleConnected,
    @Schema(
            description =
                """
                회원 생성 일시입니다.

                - 시간대 오프셋이 없는 ISO 8601 날짜·시간 문자열입니다.
                - 소수 초가 포함될 수 있습니다.
                """,
            example = "2026-10-11T09:00:00",
            requiredMode = Schema.RequiredMode.REQUIRED)
        LocalDateTime createdAt,
    @Schema(
            description =
                """
                등록한 프로필 이미지 URL입니다.

                - `profileImageStatus`가 `UPLOADED`이면 등록된 URL을 반환합니다.
                - 미첨부 또는 등록 성공 미확인 시 `null`을 반환합니다.
                """,
            example = "https://example.com/profile.png",
            nullable = true,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String profileImage,
    @Schema(
            description =
                """
                프로필 이미지 등록 결과입니다.

                - `NOT_REQUESTED`: 이미지 미첨부
                - `UPLOADED`: 이미지 등록 완료
                - `FAILED`: 이미지 등록 성공 미확인. 로그인 후 조회하여 필요하면 다시 등록합니다.
                """,
            example = "UPLOADED",
            requiredMode = Schema.RequiredMode.REQUIRED)
        ProfileImageStatus profileImageStatus,
    @Schema(
            description =
                """
                자동 로그인 및 API 인증에 사용할 Access Token입니다.

                - 자동 로그인 실패 시 `null`을 반환합니다.
                """,
            example = "eyJ...",
            nullable = true,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String accessToken,
    @Schema(
            description =
                """
                토큰 갱신 및 로그아웃에 사용할 Refresh Token입니다.

                - 자동 로그인 실패 시 `null`을 반환합니다.
                """,
            example = "example-refresh-token",
            nullable = true,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String refreshToken,
    @Schema(
            description =
                """
                Access Token 유효 시간(초)입니다.

                - 서버의 JWT 설정값에 따라 달라집니다.
                - 자동 로그인 실패 시 `null`을 반환합니다.
                """,
            example = "3600",
            nullable = true,
            requiredMode = Schema.RequiredMode.REQUIRED)
        Long expiresIn) {

  /**
   * 회원가입 및 후속 처리 결과를 회원가입 응답으로 변환한다.
   *
   * <p>이미지 미첨부와 등록 실패를 구분하고, 자동 로그인 실패 시 토큰 관련 필드를 모두 null로 반환한다.
   *
   * @param result 회원가입 처리 결과
   * @return 회원가입 응답
   */
  public static SignupResponse from(SignupResult result) {
    Member member = result.member();
    LoginResult loginResult = result.loginResult();

    return new SignupResponse(
        member.getId(),
        member.getEmail(),
        member.getNickname(),
        false,
        member.getCreatedAt(),
        result.profileImage(),
        result.profileImageStatus(),
        loginResult != null ? loginResult.accessToken() : null,
        loginResult != null ? loginResult.refreshToken() : null,
        loginResult != null ? loginResult.expiresIn() : null);
  }
}
