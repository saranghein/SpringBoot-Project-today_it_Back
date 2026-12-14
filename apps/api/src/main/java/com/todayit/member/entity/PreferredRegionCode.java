package com.todayit.member.entity;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 회원의 선호 지역을 구성하는 행정 지역 코드이다.
 *
 * @param sidoCode 시도 코드 2자리
 * @param sigunguCode 시군구 코드 3자리
 */
@Schema(description = "회원의 선호 지역 코드입니다.")
public record PreferredRegionCode(
    @Schema(
            description =
                """
                시·도 법정동 코드입니다.

                - 2자리 숫자 문자열입니다.
                """,
            example = "11",
            pattern = "^[0-9]{2}$",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String sidoCode,
    @Schema(
            description =
                """
                시·군·구 법정동 코드입니다.

                - 3자리 숫자 문자열입니다.
                """,
            example = "440",
            pattern = "^[0-9]{3}$",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String sigunguCode) {}
