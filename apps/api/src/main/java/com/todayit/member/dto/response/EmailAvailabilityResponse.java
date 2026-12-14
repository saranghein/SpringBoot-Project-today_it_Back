package com.todayit.member.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 이메일 중복 확인 응답이다.
 *
 * @param email 확인한 이메일
 * @param available 사용 가능 여부
 */
@Schema(description = "이메일 중복 확인 응답입니다.")
public record EmailAvailabilityResponse(
    @Schema(
            description = "중복 확인한 이메일입니다.",
            example = "user@example.com",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String email,
    @Schema(
            description =
                """
                LOCAL 회원가입에 사용할 수 있는 이메일인지 나타냅니다.

                - `true`: 사용 가능
                - `false`: 이미 사용 중
                """,
            example = "true",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean available) {}
