package com.todayit.member.dto.response;

import com.todayit.member.entity.EmailVerificationPurpose;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 이메일 인증번호 발급 응답이다.
 *
 * @param email 인증할 이메일
 * @param purpose 이메일 인증 목적
 * @param expiresIn 인증번호 유효 시간(초)
 * @param resendAvailableIn 재발급 가능까지 남은 시간(초)
 */
@Schema(description = "이메일 인증번호 발급 성공 응답입니다.")
public record EmailVerificationResponse(
    @Schema(
            description = "인증번호 발급을 요청한 이메일입니다.",
            example = "user@example.com",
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
        EmailVerificationPurpose purpose,
    @Schema(
            description = "인증번호 유효 시간(초)입니다.",
            example = "1800",
            requiredMode = Schema.RequiredMode.REQUIRED)
        long expiresIn,
    @Schema(
            description = "일반 재발송까지 남은 대기 시간(초)입니다.",
            example = "60",
            requiredMode = Schema.RequiredMode.REQUIRED)
        long resendAvailableIn) {}
