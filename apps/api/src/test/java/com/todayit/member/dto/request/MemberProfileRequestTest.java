package com.todayit.member.dto.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.todayit.common.exception.InvalidRequestException;
import com.todayit.member.entity.PreferredRegionCode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MemberProfileRequestTest {

  @Test
  @DisplayName("프로필 수정 요청은 선호 지역과 테마 목록을 방어적으로 복사한다")
  void copiesPreferences() {
    // given
    PreferredRegionCode region = new PreferredRegionCode("11", "440");
    List<PreferredRegionCode> regions = new ArrayList<>(List.of(region));
    List<String> themes = new ArrayList<>(List.of("조용함"));

    // when
    MemberProfileRequest request = new MemberProfileRequest(null, regions, themes);
    regions.clear();
    themes.add("로맨틱");

    // then
    assertThat(request.preferredRegions()).containsExactly(region);
    assertThat(request.preferredThemes()).containsExactly("조용함");
    assertThatThrownBy(() -> request.preferredRegions().clear())
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> request.preferredThemes().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  @DisplayName("프로필 수정 요청의 null 요소는 기존 Command 검증에서 거부한다")
  void preservesValidationForNullElements() {
    // given
    List<String> themes = new ArrayList<>();
    themes.add(null);
    MemberProfileRequest request = new MemberProfileRequest(null, null, themes);

    // when & then
    assertThatThrownBy(request::toCommand)
        .isInstanceOf(InvalidRequestException.class)
        .hasMessage("선호 테마 목록이 올바르지 않습니다.");
  }

  @Test
  @DisplayName("생략한 목록과 빈 배열을 구분한다")
  void preservesNullAndEmptyLists() {
    // given: 선호 지역은 생략하고 선호 테마는 빈 배열로 전달한다.
    // when
    MemberProfileRequest request = new MemberProfileRequest(null, null, List.of());

    // then
    assertThat(request.preferredRegions()).isNull();
    assertThat(request.preferredThemes()).isEmpty();
  }
}
