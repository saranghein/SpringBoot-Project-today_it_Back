package com.todayit.member.service.command;

import com.todayit.common.exception.InvalidRequestException;
import com.todayit.member.entity.PreferredRegionCode;
import java.util.HashSet;
import java.util.List;

/**
 * 회원 프로필 변경에 필요한 정보이다.
 *
 * @param nickname 변경할 닉네임
 * @param preferredRegions 변경할 선호 지역
 * @param preferredThemes 변경할 선호 테마 이름 목록
 */
public record MemberProfileCommand(
    String nickname, List<PreferredRegionCode> preferredRegions, List<String> preferredThemes) {

  /**
   * 프로필 수정 요청의 입력값을 검증한다.
   *
   * @throws InvalidRequestException 유효하지 않은 수정 요청인 경우
   */
  public MemberProfileCommand {
    if (nickname == null && preferredRegions == null && preferredThemes == null) {
      throw new InvalidRequestException("수정할 회원정보가 없습니다.");
    }

    if (preferredRegions != null) {
      if (preferredRegions.size() > 1) {
        throw new InvalidRequestException("선호 지역은 1개만 선택할 수 있습니다.");
      }

      for (PreferredRegionCode region : preferredRegions) {
        if (region == null
            || region.sidoCode() == null
            || region.sigunguCode() == null
            || !region.sidoCode().matches("[0-9]{2}")
            || !region.sigunguCode().matches("[0-9]{3}")) {
          throw new InvalidRequestException("선호 지역 코드가 올바르지 않습니다.");
        }
      }
    }

    if (preferredThemes != null) {
      if (preferredThemes.size() > 2) {
        throw new InvalidRequestException("선호 테마는 최대 2개까지 선택할 수 있습니다.");
      }

      if (preferredThemes.stream()
          .anyMatch(
              theme ->
                  theme == null || theme.isBlank() || theme.length() > 20 || theme.contains(","))) {
        throw new InvalidRequestException("선호 테마 목록이 올바르지 않습니다.");
      }

      if (new HashSet<>(preferredThemes).size() != preferredThemes.size()) {
        throw new InvalidRequestException("선호 테마를 중복 선택할 수 없습니다.");
      }
    }

    preferredRegions = preferredRegions == null ? null : List.copyOf(preferredRegions);

    preferredThemes = preferredThemes == null ? null : List.copyOf(preferredThemes);
  }
}
