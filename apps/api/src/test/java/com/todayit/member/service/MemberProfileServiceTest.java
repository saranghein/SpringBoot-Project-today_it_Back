package com.todayit.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.todayit.common.auth.service.LoginAttemptService;
import com.todayit.common.exception.BusinessException;
import com.todayit.common.exception.InvalidRequestException;
import com.todayit.course.service.CourseQueryService;
import com.todayit.member.entity.Member;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.entity.PreferredRegionCode;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.repository.MemberAgreementRepository;
import com.todayit.member.repository.MemberRepository;
import com.todayit.member.repository.MemberRoleRepository;
import com.todayit.member.service.command.MemberProfileCommand;
import com.todayit.member.service.model.MemberProfileDetailsResult;
import com.todayit.member.service.model.MemberProfileResult;
import com.todayit.region.entity.Region;
import com.todayit.region.exception.RegionException;
import com.todayit.region.repository.RegionRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

/** 회원 프로필 이미지 변경과 회원 상태 검증을 테스트한다. */
@ExtendWith(MockitoExtension.class)
class MemberProfileServiceTest {

  private static final String PROFILE_IMAGE_URL = "https://example.com/profile.png";

  @Mock private MemberRepository memberRepository;
  @Mock private MemberAgreementRepository memberAgreementRepository;
  @Mock private SignupService signupService;
  @Mock private RegionRepository regionRepository;
  @Mock private MemberRoleRepository memberRoleRepository;
  @Mock private EmailVerificationService emailVerificationService;
  @Mock private LoginAttemptService loginAttemptService;
  @Mock private SignupProofService signupProofService;
  @Mock private CourseQueryService courseQueryService;

  private MemberProfileService service;

  @BeforeEach
  void setUp() {
    service =
        new MemberProfileService(
            memberRepository,
            memberAgreementRepository,
            signupService,
            regionRepository,
            memberRoleRepository,
            emailVerificationService,
            loginAttemptService,
            signupProofService,
            courseQueryService);
  }

  @Test
  @DisplayName("활성 회원의 프로필 이미지와 수정 시각을 변경한다")
  void changesProfileImageForActiveMember() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "테스트회원");
    String memberId = member.getId();

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));
    when(memberRepository.updateProfileImage(
            eq(memberId), eq(PROFILE_IMAGE_URL), any(LocalDateTime.class)))
        .thenReturn(1);

    LocalDateTime before = LocalDateTime.now();

    // when
    MemberProfileResult result = service.changeProfileImage(memberId, PROFILE_IMAGE_URL);

    LocalDateTime after = LocalDateTime.now();

    // then
    assertThat(result.memberId()).isEqualTo(memberId);
    assertThat(result.profileImage()).isEqualTo(PROFILE_IMAGE_URL);
    assertThat(result.updatedAt()).isBetween(before, after);

    verify(memberRepository)
        .updateProfileImage(eq(memberId), eq(PROFILE_IMAGE_URL), any(LocalDateTime.class));
    verify(memberRepository).findByIdForUpdate(memberId);
  }

  @Test
  @DisplayName("활성 회원으로 조회했더라도 이미지 UPDATE가 실패하면 회원 상태 오류를 반환한다")
  void rejectsProfileImageUpdateWhenMemberIsNoLongerActive() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "테스트회원");
    String memberId = member.getId();

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));
    when(memberRepository.updateProfileImage(
            eq(memberId), eq(PROFILE_IMAGE_URL), any(LocalDateTime.class)))
        .thenReturn(0);

    // when & then
    assertThatThrownBy(() -> service.changeProfileImage(memberId, PROFILE_IMAGE_URL))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));
  }

  @Test
  @DisplayName("존재하지 않는 회원의 프로필 이미지 변경을 거부한다")
  void rejectsNonexistentMember() {
    // given
    String memberId = "unknown-member";

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.empty());

    // when & then
    assertThatThrownBy(() -> service.changeProfileImage(memberId, PROFILE_IMAGE_URL))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));
  }

  @Test
  @DisplayName("비활성 회원은 프로필 이미지를 변경할 수 없다")
  void rejectsInactiveMember() {
    // given
    Member member = org.mockito.Mockito.mock(Member.class);
    String memberId = "inactive-member";

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));
    when(member.isActive()).thenReturn(false);

    // when & then
    assertThatThrownBy(() -> service.changeProfileImage(memberId, PROFILE_IMAGE_URL))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));

    verify(memberRepository, never())
        .updateProfileImage(anyString(), anyString(), any(LocalDateTime.class));
  }

  @Test
  @DisplayName("프로필 이미지 약관에 동의한 회원은 검증을 통과한다")
  void acceptsProfileImageConsent() {
    // given
    String memberId = "member-123";

    when(memberAgreementRepository.existsAgreedActiveAgreement(memberId, "PROFILE_IMAGE"))
        .thenReturn(true);

    // when & then
    assertThatCode(() -> service.validateProfileImageConsent(memberId)).doesNotThrowAnyException();
  }

  @Test
  @DisplayName("프로필 이미지 약관에 동의하지 않은 회원은 등록할 수 없다")
  void rejectsMissingProfileImageConsent() {
    // given
    String memberId = "member-123";

    when(memberAgreementRepository.existsAgreedActiveAgreement(memberId, "PROFILE_IMAGE"))
        .thenReturn(false);

    // when & then
    assertThatThrownBy(() -> service.validateProfileImageConsent(memberId))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(MemberErrorCode.PROFILE_IMAGE_CONSENT_REQUIRED));
  }

  @Test
  @DisplayName("회원가입 요청에 프로필 이미지 약관 동의가 있으면 검증을 통과한다")
  void acceptsSignupProfileImageConsent() {
    // given
    Map<String, Boolean> agreements = Map.of("PROFILE_IMAGE", true);

    // when & Then
    assertThatCode(() -> service.validateSignupProfileImageConsent(agreements))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("회원가입 요청에서 프로필 이미지 약관을 거부하거나 생략하면 등록할 수 없다")
  void rejectsMissingSignupProfileImageConsent() {
    // given
    List<Map<String, Boolean>> agreements =
        List.of(Map.of("PROFILE_IMAGE", false), Map.of("TOS", true));

    // when & Then
    for (Map<String, Boolean> agreement : agreements) {
      assertThatThrownBy(() -> service.validateSignupProfileImageConsent(agreement))
          .isInstanceOfSatisfying(
              BusinessException.class,
              exception ->
                  assertThat(exception.getErrorCode())
                      .isEqualTo(MemberErrorCode.PROFILE_IMAGE_CONSENT_REQUIRED));
    }
  }

  @Test
  @DisplayName("닉네임 변경 후 90일이 지나지 않으면 변경을 거부한다")
  void rejectsNicknameChangeBeforeNinetyDays() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "기존닉네임");

    String memberId = member.getId();

    LocalDateTime changedAt = LocalDateTime.now().minusDays(30);

    ReflectionTestUtils.setField(member, "nicknameUpdatedAt", changedAt);

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));

    // when & then
    MemberProfileCommand command = new MemberProfileCommand("새닉네임", null, null);

    assertThatThrownBy(() -> service.updateProfile(memberId, command))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(MemberErrorCode.NICKNAME_CHANGE_TOO_SOON));

    assertThat(member.getNickname()).isEqualTo("기존닉네임");
    assertThat(member.getNicknameUpdatedAt()).isEqualTo(changedAt);
  }

  @Test
  @DisplayName("회원의 닉네임과 선호 지역 및 테마를 함께 수정한다")
  void updatesMemberProfile() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "기존닉네임");

    String memberId = member.getId();

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));
    when(signupService.isNicknameAvailable("새닉네임")).thenReturn(true);
    when(memberAgreementRepository.existsAgreedActiveAgreement(memberId, "PREFERENCE"))
        .thenReturn(true);

    Region region = mock(Region.class);

    when(region.getRegionId()).thenReturn(1);

    when(regionRepository.findBySidoCodeAndSigunguCodeIn("11", List.of("110")))
        .thenReturn(List.of(region));

    MemberProfileCommand command =
        new MemberProfileCommand(
            "새닉네임", List.of(new PreferredRegionCode("11", "110")), List.of("조용함", "로맨틱"));

    // when
    MemberProfileDetailsResult result = service.updateProfile(memberId, command);

    // then
    assertThat(result.memberId()).isEqualTo(memberId);
    assertThat(result.nickname()).isEqualTo("새닉네임");
    assertThat(result.preferredRegions()).containsExactly(new PreferredRegionCode("11", "110"));
    assertThat(result.preferredThemes()).containsExactly("조용함", "로맨틱");
    assertThat(result.updatedAt()).isNotNull();

    verify(memberRepository).updateNickname(eq(memberId), eq("새닉네임"), any(LocalDateTime.class));

    verify(memberRepository)
        .updatePreferredRegion(eq(memberId), eq(region), any(LocalDateTime.class));

    verify(memberRepository)
        .updatePreferredThemes(eq(memberId), eq("조용함,로맨틱"), any(LocalDateTime.class));

    verify(courseQueryService).validateThemes(List.of("조용함", "로맨틱"));

    verify(regionRepository).findBySidoCodeAndSigunguCodeIn("11", List.of("110"));
    verify(regionRepository, never()).findById(any());
  }

  @Test
  @DisplayName("선호 지역과 테마 선택을 해제한다")
  void clearsMemberPreferences() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "기존닉네임");

    LocalDateTime now = LocalDateTime.now();

    Region region = mock(Region.class);
    when(region.getRegionId()).thenReturn(1);

    ReflectionTestUtils.setField(member, "preferredRegion", region);
    ReflectionTestUtils.setField(member, "preferredThemeNames", new String[] {"조용함"});

    when(memberRepository.findByIdForUpdate(member.getId())).thenReturn(Optional.of(member));

    MemberProfileCommand command = new MemberProfileCommand(null, List.of(), List.of());

    // when
    MemberProfileDetailsResult result = service.updateProfile(member.getId(), command);

    // then
    assertThat(result.preferredRegions()).isEmpty();
    assertThat(result.preferredThemes()).isEmpty();

    verify(memberRepository)
        .updatePreferredRegion(eq(member.getId()), eq(null), any(LocalDateTime.class));

    verify(memberRepository)
        .updatePreferredThemes(eq(member.getId()), eq(""), any(LocalDateTime.class));

    verify(courseQueryService, never()).validateThemes(any());
  }

  @Test
  @DisplayName("허용 목록에 없는 지역은 선호 지역으로 저장할 수 없다")
  void rejectsNonSelectablePreferredRegion() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "기존닉네임");

    String memberId = member.getId();

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));

    MemberProfileCommand command =
        new MemberProfileCommand(null, List.of(new PreferredRegionCode("11", "350")), null);

    // when & then
    assertThatThrownBy(() -> service.updateProfile(memberId, command))
        .isInstanceOf(RegionException.class);

    assertThat(member.getPreferredRegion()).isNull();

    verify(regionRepository, never()).findBySidoCodeAndSigunguCodeIn("11", List.of("350"));
  }

  @Test
  @DisplayName("허용된 선호 지역이 DB에 존재하지 않으면 저장을 거부한다")
  void rejectsMissingPreferredRegion() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "기존닉네임");
    String memberId = member.getId();
    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));
    when(regionRepository.findBySidoCodeAndSigunguCodeIn("11", List.of("110")))
        .thenReturn(List.of());

    MemberProfileCommand command =
        new MemberProfileCommand(null, List.of(new PreferredRegionCode("11", "110")), null);

    // when & then
    assertThatThrownBy(() -> service.updateProfile(memberId, command))
        .isInstanceOf(RegionException.class);
    verify(memberRepository, never())
        .updatePreferredRegion(eq(memberId), any(), any(LocalDateTime.class));
  }

  @Test
  @DisplayName("선호정보 약관에 동의하지 않으면 선호 테마 저장을 거부한다")
  void rejectsPreferenceWithoutConsent() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "기존닉네임");

    String memberId = member.getId();

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));

    MemberProfileCommand command = new MemberProfileCommand(null, null, List.of("조용함"));

    // when & then
    assertThatThrownBy(() -> service.updateProfile(memberId, command))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(MemberErrorCode.PREFERENCE_CONSENT_REQUIRED));

    assertThat(member.getPreferredThemes()).isEmpty();

    verify(memberAgreementRepository).existsAgreedActiveAgreement(memberId, "PREFERENCE");

    verify(courseQueryService, never()).validateThemes(any());

    verify(memberRepository, never())
        .updatePreferredThemes(anyString(), anyString(), any(LocalDateTime.class));
  }

  @Test
  @DisplayName("닉네임만 변경하면 선호정보 약관 동의를 검사하지 않는다")
  void changesNicknameWithoutPreferenceConsent() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "기존닉네임");

    String memberId = member.getId();

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));

    when(signupService.isNicknameAvailable("새닉네임")).thenReturn(true);

    MemberProfileCommand command = new MemberProfileCommand("새닉네임", null, null);

    // when
    MemberProfileDetailsResult result = service.updateProfile(memberId, command);

    // then
    assertThat(result.nickname()).isEqualTo("새닉네임");

    verify(memberRepository).updateNickname(eq(memberId), eq("새닉네임"), any(LocalDateTime.class));

    verify(memberAgreementRepository, never()).existsAgreedActiveAgreement(memberId, "PREFERENCE");

    verify(courseQueryService, never()).validateThemes(any());
  }

  @Test
  @DisplayName("프로필 이미지를 삭제하면 기본 이미지로 복원한다")
  void resetsProfileImage() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "테스트회원");

    ReflectionTestUtils.setField(member, "profileImage", PROFILE_IMAGE_URL);

    when(memberRepository.findByIdForUpdate(member.getId())).thenReturn(Optional.of(member));
    when(memberRepository.resetProfileImage(eq(member.getId()), any(LocalDateTime.class)))
        .thenReturn(1);

    // when
    MemberProfileResult result = service.resetProfileImage(member.getId());

    // then
    assertThat(result.profileImage()).isNull();
    verify(memberRepository).resetProfileImage(eq(member.getId()), any(LocalDateTime.class));
    assertThat(result.updatedAt()).isNotNull();
  }

  @Test
  @DisplayName("프로필 이미지 초기화 시 활성 회원 UPDATE가 실패하면 회원 상태 오류를 반환한다")
  void rejectsResetWhenMemberIsNoLongerActive() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "테스트회원");
    ReflectionTestUtils.setField(member, "profileImage", PROFILE_IMAGE_URL);
    when(memberRepository.findByIdForUpdate(member.getId())).thenReturn(Optional.of(member));
    when(memberRepository.resetProfileImage(eq(member.getId()), any(LocalDateTime.class)))
        .thenReturn(0);

    // when & then
    assertThatThrownBy(() -> service.resetProfileImage(member.getId()))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));
  }

  @Test
  @DisplayName("회원 존재 검증은 엔티티를 적재하지 않는다")
  void validatesActiveMemberWithoutLoadingEntity() {
    // given
    String memberId = "member-1";
    when(memberRepository.existsByIdAndActiveTrue(memberId)).thenReturn(true);

    // when & then
    assertThatCode(() -> service.validateActiveMember(memberId)).doesNotThrowAnyException();
    verify(memberRepository, never()).findById(memberId);
  }

  @Test
  @DisplayName("존재하지 않거나 비활성 회원의 이미지 작업을 거부한다")
  void rejectsMissingOrInactiveMemberBeforeImageOperation() {
    // given
    String memberId = "member-1";
    when(memberRepository.existsByIdAndActiveTrue(memberId)).thenReturn(false);

    // when & then
    assertThatThrownBy(() -> service.validateActiveMember(memberId))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));
    verify(memberRepository, never()).findById(memberId);
  }

  @Test
  @DisplayName("이미 기본 이미지인 경우 수정 시각을 변경하지 않는다")
  void keepsUpdatedAtWhenProfileImageAlreadyDefault() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "테스트회원");

    when(memberRepository.findByIdForUpdate(member.getId())).thenReturn(Optional.of(member));

    LocalDateTime previousUpdatedAt = member.getUpdatedAt();

    // when
    MemberProfileResult result = service.resetProfileImage(member.getId());

    // then
    assertThat(result.profileImage()).isNull();
    assertThat(result.updatedAt()).isEqualTo(previousUpdatedAt);

    verify(memberRepository, never())
        .resetProfileImage(eq(member.getId()), any(LocalDateTime.class));
  }

  @Test
  @DisplayName("닉네임 저장 시 DB 중복 오류가 발생하면 409 오류 코드로 변환한다")
  void convertsNicknameUniqueViolation() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "기존닉네임");

    when(memberRepository.findByIdForUpdate(member.getId())).thenReturn(Optional.of(member));

    when(signupService.isNicknameAvailable("새닉네임")).thenReturn(true);

    ConstraintViolationException constraint = mock(ConstraintViolationException.class);

    when(constraint.getConstraintName()).thenReturn("uk_member_nickname_normalized");

    when(memberRepository.updateNickname(eq(member.getId()), eq("새닉네임"), any(LocalDateTime.class)))
        .thenThrow(new DataIntegrityViolationException("닉네임 중복", constraint));

    MemberProfileCommand command = new MemberProfileCommand("새닉네임", null, null);

    // when & then
    assertThatThrownBy(() -> service.updateProfile(member.getId(), command))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(MemberErrorCode.NICKNAME_ALREADY_EXISTS));
  }

  @Test
  @DisplayName("활성 LOCAL 회원을 탈퇴 처리하고 권한과 인증정보를 제거한다")
  void withdrawsActiveMember() {
    // given
    String email = "user@test.com";
    Member member = Member.createLocal(email, "encoded-password", "테스트");

    String memberId = member.getId();

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));

    when(memberRepository.deactivate(eq(memberId), any(LocalDateTime.class))).thenReturn(1);

    // when
    service.withdraw(memberId);

    // then
    verify(memberRepository).deactivate(eq(memberId), any(LocalDateTime.class));

    verify(memberRoleRepository).deleteByMemberId(memberId);
    verify(emailVerificationService).clearPasswordReset(email, memberId);
    verify(emailVerificationService).clearSignupVerification(email);
    verify(signupProofService).revoke(MemberProvider.LOCAL, email);
    verify(loginAttemptService).resetFailures(email);
  }

  @Test
  @DisplayName("이미 비활성 상태인 회원은 탈퇴할 수 없다")
  void rejectsAlreadyWithdrawnMember() {
    // given
    String memberId = "member-1";

    Member member = mock(Member.class);
    when(member.isActive()).thenReturn(false);

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));

    // when & then
    assertThatThrownBy(() -> service.withdraw(memberId))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));

    verify(memberRepository, never()).deactivate(anyString(), any(LocalDateTime.class));

    verify(memberRoleRepository, never()).deleteByMemberId(anyString());
  }

  @Test
  @DisplayName("소셜 회원 탈퇴 시 권한을 제거하고 LOCAL 인증정보는 정리하지 않는다")
  void withdrawsSocialMember() {
    // given
    Member member = Member.createGoogle("google-user-1", "테스트");

    String memberId = member.getId();

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));

    when(memberRepository.deactivate(eq(memberId), any(LocalDateTime.class))).thenReturn(1);

    // when
    service.withdraw(memberId);

    // then
    verify(memberRepository).deactivate(eq(memberId), any(LocalDateTime.class));

    verify(memberRoleRepository).deleteByMemberId(memberId);

    verify(emailVerificationService, never()).clearPasswordReset(anyString(), anyString());

    verify(loginAttemptService, never()).resetFailures(anyString());
    verify(signupProofService).revoke(MemberProvider.GOOGLE, "google-user-1");
  }

  @Test
  @DisplayName("회원 탈퇴 UPDATE에 실패하면 권한과 인증정보를 제거하지 않는다")
  void rejectsFailedWithdrawalUpdate() {
    // given
    Member member = Member.createLocal("user@test.com", "encoded-password", "테스트");

    String memberId = member.getId();

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));

    when(memberRepository.deactivate(eq(memberId), any(LocalDateTime.class))).thenReturn(0);

    // when & then
    assertThatThrownBy(() -> service.withdraw(memberId))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));

    verify(memberRoleRepository, never()).deleteByMemberId(anyString());

    verify(emailVerificationService, never()).clearPasswordReset(anyString(), anyString());

    verify(loginAttemptService, never()).resetFailures(anyString());
    verify(signupProofService, never()).revoke(any(), anyString());
  }

  @Test
  @DisplayName("Kakao 탈퇴 시 해당 계정의 가입 인증을 무효화한다")
  void revokesKakaoSignupProof() {
    // given
    Member member = Member.createKakao("123456789", "테스트");
    String memberId = member.getId();
    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));
    when(memberRepository.deactivate(eq(memberId), any(LocalDateTime.class))).thenReturn(1);

    // when
    service.withdraw(memberId);

    // then
    verify(signupProofService).revoke(MemberProvider.KAKAO, "123456789");
    verify(emailVerificationService, never()).clearSignupVerification(anyString());
  }

  @Test
  @DisplayName("탈퇴 여부는 기존 활성 상태와 별개로 확인한다")
  void checksWithdrawnStatus() {
    // given
    when(memberRepository.existsByIdAndWithdrawnAtIsNotNull("member-1")).thenReturn(true);
    // when & then
    assertThat(service.isWithdrawn("member-1")).isTrue();
    assertThat(service.isWithdrawn("member-2")).isFalse();
  }

  @Test
  @DisplayName("탈퇴 회원의 잔존 프로필 파일 정리 대상 조회를 위임한다")
  void findsWithdrawnMembersWithProfileFiles() {
    // given
    when(memberRepository.findWithdrawnMemberIdsWithProfileFiles("member-1"))
        .thenReturn(List.of("member-2"));
    // when & then
    assertThat(service.findWithdrawnMembersWithProfileFiles("member-1"))
        .containsExactly("member-2");
  }

  @Test
  @DisplayName("코스 테마에 등록되지 않은 선호 테마는 저장할 수 없다")
  void rejectsUnknownPreferredTheme() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "테스트회원");

    String memberId = member.getId();
    List<String> themes = List.of("없는테마");

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));

    when(memberAgreementRepository.existsAgreedActiveAgreement(memberId, "PREFERENCE"))
        .thenReturn(true);

    doThrow(new InvalidRequestException("지원하지 않는 코스 콘셉트입니다."))
        .when(courseQueryService)
        .validateThemes(themes);

    MemberProfileCommand command = new MemberProfileCommand(null, null, themes);

    // when & then
    assertThatThrownBy(() -> service.updateProfile(memberId, command))
        .isInstanceOf(InvalidRequestException.class)
        .hasMessage("지원하지 않는 코스 콘셉트입니다.");

    verify(memberRepository, never())
        .updatePreferredThemes(anyString(), anyString(), any(LocalDateTime.class));
  }

  @Test
  @DisplayName("기존 선호 테마와 동일하면 수정 시각을 변경하지 않는다")
  void keepsUnchangedPreferredThemes() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "테스트회원");

    String memberId = member.getId();
    List<String> themes = List.of("조용함", "로맨틱");

    ReflectionTestUtils.setField(member, "preferredThemeNames", new String[] {"조용함", "로맨틱"});

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));

    when(memberAgreementRepository.existsAgreedActiveAgreement(memberId, "PREFERENCE"))
        .thenReturn(true);

    MemberProfileCommand command = new MemberProfileCommand(null, null, themes);

    // when
    MemberProfileDetailsResult result = service.updateProfile(memberId, command);

    // then
    assertThat(result.preferredThemes()).containsExactlyElementsOf(themes);
    assertThat(result.updatedAt()).isEqualTo(member.getUpdatedAt());

    verify(courseQueryService).validateThemes(themes);

    verify(memberRepository, never())
        .updatePreferredThemes(anyString(), anyString(), any(LocalDateTime.class));
  }

  @Test
  @DisplayName("선호 테마를 생략하면 기존 선호 테마를 유지한다")
  void keepsPreferredThemesWhenOmitted() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "기존닉네임");

    String memberId = member.getId();

    ReflectionTestUtils.setField(member, "preferredThemeNames", new String[] {"조용함", "로맨틱"});

    when(memberRepository.findByIdForUpdate(memberId)).thenReturn(Optional.of(member));

    when(signupService.isNicknameAvailable("새닉네임")).thenReturn(true);

    MemberProfileCommand command = new MemberProfileCommand("새닉네임", null, null);

    // when
    MemberProfileDetailsResult result = service.updateProfile(memberId, command);

    // then
    assertThat(result.preferredThemes()).containsExactly("조용함", "로맨틱");

    verify(courseQueryService, never()).validateThemes(any());

    verify(memberRepository, never())
        .updatePreferredThemes(anyString(), anyString(), any(LocalDateTime.class));
  }
}
