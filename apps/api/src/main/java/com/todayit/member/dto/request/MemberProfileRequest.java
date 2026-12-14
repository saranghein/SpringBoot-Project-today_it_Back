package com.todayit.member.dto.request;

import com.todayit.common.exception.InvalidRequestException;
import com.todayit.member.entity.PreferredRegionCode;
import com.todayit.member.service.command.MemberProfileCommand;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 회원 프로필 수정 요청이다.
 *
 * @param nickname 변경할 닉네임
 * @param preferredRegions 변경할 선호 지역
 * @param preferredThemes 변경할 선호 테마 이름 목록
 */
@Schema(description = "회원 프로필 수정 요청입니다. 수정할 항목을 하나 이상 전달합니다.")
public record MemberProfileRequest(
    @Schema(
            description =
                """
                변경할 닉네임입니다.

                - 앞뒤 공백 제거 후 한글, 영문, 숫자 2~8자입니다.
                - 금칙어와 중복 닉네임은 사용할 수 없습니다.
                - 생략하거나 `null`이면 기존 닉네임을 유지합니다.
                - 최초 변경 이후 실제 변경은 마지막 변경일부터 90일이 지나야 가능합니다.
                """,
            example = "새닉네임",
            nullable = true,
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String nickname,
    @ArraySchema(
            arraySchema =
                @Schema(
                    description =
                        """
                        선호 지역 목록입니다.

                        - 지정된 30개 지역 중 최대 1개만 선택할 수 있습니다.
                        - 각 지역은 `sidoCode`(시도 2자리), `sigunguCode`(시군구 3자리) 문자열로 구성합니다.
                        - 생략하거나 `null`이면 기존 선택을 유지합니다.
                        - 빈 배열(`[]`)을 전달하면 선호 지역 선택을 해제합니다.
                        - 선호 지역을 저장하려면 `PREFERENCE` 약관 동의가 필요합니다.
                        """,
                    example = "[{\"sidoCode\":\"11\",\"sigunguCode\":\"440\"}]",
                    nullable = true,
                    requiredMode = Schema.RequiredMode.NOT_REQUIRED),
            maxItems = 1,
            schema = @Schema(implementation = PreferredRegionCode.class))
        List<PreferredRegionCode> preferredRegions,
    @ArraySchema(
            arraySchema =
                @Schema(
                    description =
                        """
                        선호 테마 이름 목록입니다.

                        - 코스 콘셉트와 동일한 이름을 사용하며 중복 없이 최대 2개까지 선택합니다.
                        - 생략하거나 `null`이면 기존 선택을 유지합니다.
                        - 빈 배열(`[]`)을 전달하면 모든 선호 테마 선택을 해제합니다.
                        - 선호 테마를 저장하려면 `PREFERENCE` 약관 동의가 필요합니다.
                        - 사용 가능 테마: `조용함`, `로맨틱`, `아늑함`, `감성적`, `활기참`, `이색적`, `여유로움`, `고급스러움`, `레트로`, `자연친화적`
                        """,
                    example = "[\"조용함\",\"로맨틱\"]",
                    nullable = true,
                    requiredMode = Schema.RequiredMode.NOT_REQUIRED),
            maxItems = 2,
            uniqueItems = true,
            schema =
                @Schema(
                    type = "string",
                    allowableValues = {
                      "조용함", "로맨틱", "아늑함", "감성적", "활기참", "이색적", "여유로움", "고급스러움", "레트로", "자연친화적"
                    }))
        List<String> preferredThemes) {

  /**
   * 선호 지역과 테마 목록을 방어적으로 복사한다.
   *
   * <p>생략한 목록과 잘못된 null 요소를 보존하여 기존 Command 검증에서 처리한다.
   *
   * @param nickname 변경할 닉네임
   * @param preferredRegions 변경할 선호 지역
   * @param preferredThemes 변경할 선호 테마 이름 목록
   */
  public MemberProfileRequest {
    if (preferredRegions != null) {
      preferredRegions = Collections.unmodifiableList(new ArrayList<>(preferredRegions));
    }
    if (preferredThemes != null) {
      preferredThemes = Collections.unmodifiableList(new ArrayList<>(preferredThemes));
    }
  }

  /**
   * 요청을 서비스 Command로 변환한다.
   *
   * @return 회원 프로필 수정 Command
   * @throws InvalidRequestException 수정할 항목이 없거나 선호 정보가 유효하지 않은 경우
   */
  public MemberProfileCommand toCommand() {
    return new MemberProfileCommand(nickname, preferredRegions, preferredThemes);
  }
}
