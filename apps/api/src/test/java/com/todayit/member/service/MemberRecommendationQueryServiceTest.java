package com.todayit.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.todayit.common.exception.BusinessException;
import com.todayit.course.service.model.CourseRecommendationProfile;
import com.todayit.member.entity.Member;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.repository.MemberAgreementRepository;
import com.todayit.member.repository.MemberRepository;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class MemberRecommendationQueryServiceTest {
  @Mock private MemberRepository members;
  @Mock private MemberAgreementRepository agreements;
  @Mock private Member member;
  @InjectMocks private MemberRecommendationQueryService service;

  @Test
  @DisplayName("개인화에 동의하지 않은 회원의 선호 지역을 조회하지 않는다")
  void doesNotReadPreferencesWithoutConsent() {
    // given
    when(members.findById("member")).thenReturn(Optional.of(member));
    when(member.isActive()).thenReturn(true);
    when(agreements.existsAgreedActiveAgreement("member", "PREFERENCE")).thenReturn(false);

    // when
    CourseRecommendationProfile profile = service.getRecommendationProfile("member");

    // then
    assertThat(profile.personalizedConsent()).isFalse();
    assertThat(profile.sidoCode()).isNull();
    assertThat(profile.sigunguCode()).isNull();
    verify(member, never()).getPreferredRegion();
  }

  @Test
  @DisplayName("비활성 회원의 추천 프로필 조회를 거부한다")
  void rejectsInactiveMembers() {
    // given
    when(members.findById("member")).thenReturn(Optional.of(member));
    when(member.isActive()).thenReturn(false);

    // when
    BusinessException exception =
        assertThrows(BusinessException.class, () -> service.getRecommendationProfile("member"));

    // then
    assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND);
    verify(agreements, never()).existsAgreedActiveAgreement("member", "PREFERENCE");
  }
}
