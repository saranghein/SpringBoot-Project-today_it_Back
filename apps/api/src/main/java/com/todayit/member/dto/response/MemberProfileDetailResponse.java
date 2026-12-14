package com.todayit.member.dto.response;

import com.todayit.member.entity.PreferredRegionCode;
import com.todayit.member.service.model.MemberProfileDetailsResult;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 로그인한 회원 본인의 프로필 상세 조회 응답이다.
 *
 * @param memberId 회원 식별자
 * @param email 회원 이메일, 소셜 회원은 null
 * @param nickname 닉네임
 * @param profileImage 프로필 이미지 URL, 기본 이미지 상태라면 null
 * @param preferredRegions 선호 지역 목록
 * @param preferredThemes 선호 테마 이름 목록
 * @param updatedAt 회원정보 최종 수정 시각
 */
@Schema(description = "회원 프로필 상세 조회 응답입니다.")
public record MemberProfileDetailResponse(
    @Schema(
            description = "회원 식별자입니다.",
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
                등록된 프로필 이미지 URL입니다.

                - 등록한 이미지가 없거나 기본 이미지 상태이면 `null`을 반환합니다.
                """,
            example = "https://example.com/profile.png",
            nullable = true,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String profileImage,
    @ArraySchema(
            arraySchema =
                @Schema(
                    description =
                        """
                        회원의 선호 지역 목록입니다.

                        - 지정된 지역 중 최대 1개를 반환합니다.
                        - 설정하지 않았으면 빈 배열(`[]`)을 반환합니다.
                        - 각 지역은 `sidoCode`(2자리), `sigunguCode`(3자리) 문자열로 구성합니다.
                        """,
                    example = "[{\"sidoCode\":\"11\",\"sigunguCode\":\"440\"}]",
                    requiredMode = Schema.RequiredMode.REQUIRED),
            maxItems = 1,
            schema = @Schema(implementation = PreferredRegionCode.class))
        List<PreferredRegionCode> preferredRegions,
    @ArraySchema(
            arraySchema =
                @Schema(
                    description =
                        """
                        회원의 선호 테마 이름 목록입니다.

                        - 코스 콘셉트와 동일한 이름을 사용하며 최대 2개를 선택한 순서대로 반환합니다.
                        - 설정하지 않았으면 빈 배열(`[]`)을 반환합니다.
                        - 허용 콘셉트: `조용함`, `로맨틱`, `아늑함`, `감성적`, `활기참`, `이색적`, `여유로움`, `고급스러움`, `레트로`, `자연친화적`
                        """,
                    example = "[\"조용함\",\"로맨틱\"]",
                    requiredMode = Schema.RequiredMode.REQUIRED),
            maxItems = 2,
            uniqueItems = true,
            schema =
                @Schema(
                    type = "string",
                    allowableValues = {
                      "조용함", "로맨틱", "아늑함", "감성적", "활기참", "이색적", "여유로움", "고급스러움", "레트로", "자연친화적"
                    }))
        List<String> preferredThemes,
    @Schema(
            description =
                """
                회원정보 최종 수정 일시입니다.

                - 시간대 오프셋이 없는 ISO 8601 날짜·시간 문자열입니다.
                - 소수 초가 포함될 수 있습니다.
                - 수정 이력이 없으면 `null`을 반환할 수 있습니다.
                """,
            example = "2026-11-11T07:00:00",
            nullable = true,
            requiredMode = Schema.RequiredMode.REQUIRED)
        LocalDateTime updatedAt) {

  /** 선호 지역과 테마 목록을 불변으로 보관한다. */
  public MemberProfileDetailResponse {
    preferredRegions = List.copyOf(preferredRegions);
    preferredThemes = List.copyOf(preferredThemes);
  }

  /**
   * 서비스 조회 결과를 API 응답으로 변환한다.
   *
   * @param result 회원 프로필 조회 결과
   * @return 회원 프로필 상세 조회 응답
   */
  public static MemberProfileDetailResponse from(MemberProfileDetailsResult result) {
    return new MemberProfileDetailResponse(
        result.memberId(),
        result.email(),
        result.nickname(),
        result.profileImage(),
        result.preferredRegions(),
        result.preferredThemes(),
        result.updatedAt());
  }
}
