package com.todayit.member.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 닉네임 중복 확인 응답이다.
 *
 * @param available 사용 가능 여부
 */
@Schema(description = "닉네임 중복 확인 응답입니다.")
public record NicknameAvailabilityResponse(
    @Schema(
            description =
                """
                닉네임 사용 가능 여부입니다.

                - `true`: 사용 가능
                - `false`: 이미 사용 중
                """,
            example = "true",
            requiredMode = Schema.RequiredMode.REQUIRED)
        boolean available) {}
