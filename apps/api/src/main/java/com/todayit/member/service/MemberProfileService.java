package com.todayit.member.service;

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
import com.todayit.region.exception.RegionErrorCode;
import com.todayit.region.exception.RegionException;
import com.todayit.region.repository.RegionRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 회원 프로필 변경과 약관 동의 검증을 처리한다. */
@Service
public class MemberProfileService {

  private static final Logger LOG = LoggerFactory.getLogger(MemberProfileService.class);

  private static final String PROFILE_IMAGE_AGREEMENT_CODE = "PROFILE_IMAGE";
  private static final String PREFERENCE_AGREEMENT_CODE = "PREFERENCE";
  private static final Set<PreferredRegionCode> ALLOWED_PREFERRED_REGIONS =
      Set.of(
          // 서울특별시
          new PreferredRegionCode("11", "440"),
          new PreferredRegionCode("11", "200"),
          new PreferredRegionCode("11", "680"),
          new PreferredRegionCode("11", "710"),
          new PreferredRegionCode("11", "110"),
          new PreferredRegionCode("11", "170"),
          new PreferredRegionCode("11", "560"),
          new PreferredRegionCode("11", "140"),
          new PreferredRegionCode("11", "650"),
          new PreferredRegionCode("11", "215"),

          // 경기도
          new PreferredRegionCode("41", "115"),
          new PreferredRegionCode("41", "135"),
          new PreferredRegionCode("41", "285"),
          new PreferredRegionCode("41", "480"),
          new PreferredRegionCode("41", "820"),

          // 인천광역시
          new PreferredRegionCode("28", "185"),

          // 부산광역시
          new PreferredRegionCode("26", "500"),
          new PreferredRegionCode("26", "350"),
          new PreferredRegionCode("26", "230"),

          // 강원특별자치도
          new PreferredRegionCode("51", "150"),
          new PreferredRegionCode("51", "210"),
          new PreferredRegionCode("51", "110"),

          // 제주특별자치도
          new PreferredRegionCode("50", "110"),
          new PreferredRegionCode("50", "130"),

          // 기타 지역
          new PreferredRegionCode("47", "130"),
          new PreferredRegionCode("52", "111"),
          new PreferredRegionCode("12", "130"),
          new PreferredRegionCode("30", "140"),
          new PreferredRegionCode("27", "110"),
          new PreferredRegionCode("44", "131"));

  private final MemberRepository memberRepository;
  private final MemberAgreementRepository memberAgreementRepository;
  private final SignupService signupService;
  private final RegionRepository regionRepository;
  private final MemberRoleRepository memberRoleRepository;
  private final EmailVerificationService emailVerificationService;
  private final LoginAttemptService loginAttemptService;
  private final SignupProofService signupProofService;
  private final CourseQueryService courseQueryService;

  /**
   * 회원 프로필 변경 및 탈퇴 처리에 필요한 저장소와 서비스를 주입받는다.
   *
   * @param memberRepository 회원 Repository
   * @param memberAgreementRepository 회원 약관 동의 Repository
   * @param signupService 닉네임 검증 서비스
   * @param regionRepository 기존 지역 Repository
   * @param memberRoleRepository 회원 권한 Repository
   * @param emailVerificationService 이메일 인증 서비스
   * @param loginAttemptService 로그인 실패 횟수 관리 서비스
   * @param signupProofService 가입 인증 세대 관리 서비스
   * @param courseQueryService 코스 테마 검증 서비스
   */
  public MemberProfileService(
      MemberRepository memberRepository,
      MemberAgreementRepository memberAgreementRepository,
      SignupService signupService,
      RegionRepository regionRepository,
      MemberRoleRepository memberRoleRepository,
      EmailVerificationService emailVerificationService,
      LoginAttemptService loginAttemptService,
      SignupProofService signupProofService,
      CourseQueryService courseQueryService) {

    this.memberRepository = memberRepository;
    this.memberAgreementRepository = memberAgreementRepository;
    this.signupService = signupService;
    this.regionRepository = regionRepository;
    this.memberRoleRepository = memberRoleRepository;
    this.emailVerificationService = emailVerificationService;
    this.loginAttemptService = loginAttemptService;
    this.signupProofService = signupProofService;
    this.courseQueryService = courseQueryService;
  }

  /**
   * 활성 회원의 프로필 이미지 URL과 수정 시각을 변경한다.
   *
   * <p>파일 업로드 중 탈퇴한 회원의 프로필이 변경되지 않도록 UPDATE에서도 활성 상태를 확인한다.
   *
   * @param memberId 변경할 회원 식별자
   * @param profileImage 업로드가 완료된 이미지 URL
   * @return 변경된 회원 프로필 이미지 정보
   * @throws BusinessException 회원이 없거나 비활성 상태인 경우
   */
  @Transactional
  public MemberProfileResult changeProfileImage(String memberId, String profileImage) {

    Member member = findActiveMemberForUpdate(memberId);
    LocalDateTime now = LocalDateTime.now();

    int updated = memberRepository.updateProfileImage(memberId, profileImage, now);

    if (updated != 1) {
      LOG.warn("프로필 이미지 변경 거부: memberId={}, updatedRows={}", memberId, updated);
      throw new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND);
    }

    LOG.info("프로필 이미지 변경 저장: memberId={}", memberId);
    return new MemberProfileResult(member.getId(), profileImage, now);
  }

  /**
   * 회원의 닉네임, 선호 지역, 선호 테마를 수정한다.
   *
   * <p>요청에서 생략한 필드는 유지하며, 닉네임 변경 정책, 선호 지역 및 약관 동의 여부를 확인한 후 변경한다.
   *
   * <p>선호 테마는 기존 코스 콘셉트와 동일한 테마 목록을 기준으로 검증한다.
   *
   * @param memberId 변경할 회원 식별자
   * @param command 회원 프로필 변경 정보
   * @return 변경된 회원 프로필 정보
   * @throws BusinessException 회원이 없거나 닉네임 변경 정책을 위반하거나 선호정보 약관에 동의하지 않은 경우
   * @throws InvalidRequestException 수정 항목이 없거나 입력값 또는 선호 테마가 올바르지 않은 경우
   * @throws RegionException 선택할 수 없거나 존재하지 않는 지역인 경우
   */
  @Transactional
  public MemberProfileDetailsResult updateProfile(String memberId, MemberProfileCommand command) {

    Member member = findActiveMemberForUpdate(memberId);
    LocalDateTime now = LocalDateTime.now();

    // 1. 닉네임 검증
    String normalizedNickname =
        command.nickname() == null ? null : validateNicknameChange(member, command.nickname(), now);

    // 2. 선호 지역 검증
    List<PreferredRegionCode> regions = command.preferredRegions();

    Region selectedRegion =
        regions == null || regions.isEmpty() ? null : resolvePreferredRegion(regions.get(0));

    // 3. 선호 테마
    List<String> themes = command.preferredThemes();

    // 4. 선호정보 약관 동의 확인
    boolean settingPreference =
        (regions != null && !regions.isEmpty()) || (themes != null && !themes.isEmpty());

    if (settingPreference
        && !memberAgreementRepository.existsAgreedActiveAgreement(
            memberId, PREFERENCE_AGREEMENT_CODE)) {
      LOG.debug("선호 정보 변경 거부: code={}", MemberErrorCode.PREFERENCE_CONSENT_REQUIRED.code());
      throw new BusinessException(MemberErrorCode.PREFERENCE_CONSENT_REQUIRED);
    }

    // 기존 코스와 동일한 테마 목록을 기준으로 검증한다.
    if (themes != null && !themes.isEmpty()) {
      courseQueryService.validateThemes(themes);
    }

    // 변경 전 값 보관
    Region currentRegion = member.getPreferredRegion();
    List<String> currentThemes = member.getPreferredThemes();

    boolean changed = false;

    // 5. 닉네임 변경
    if (normalizedNickname != null) {
      try {
        memberRepository.updateNickname(memberId, normalizedNickname, now);
      } catch (DataIntegrityViolationException exception) {
        Throwable cause = exception;

        while (cause != null) {
          if (cause instanceof ConstraintViolationException constraint
              && "uk_member_nickname_normalized".equalsIgnoreCase(constraint.getConstraintName())) {
            throw new BusinessException(MemberErrorCode.NICKNAME_ALREADY_EXISTS);
          }

          cause = cause.getCause();
        }

        throw exception;
      }

      changed = true;
    }

    // 6. 선호 지역 변경
    if (regions != null) {
      Integer currentId = currentRegion == null ? null : currentRegion.getRegionId();

      Integer selectedId = selectedRegion == null ? null : selectedRegion.getRegionId();

      if (!Objects.equals(currentId, selectedId)) {
        memberRepository.updatePreferredRegion(memberId, selectedRegion, now);
        changed = true;
      }
    }

    // 7. 선호 테마 변경
    if (themes != null && !currentThemes.equals(themes)) {
      memberRepository.updatePreferredThemes(memberId, String.join(",", themes), now);

      changed = true;
    }

    // 8. 응답 생성
    // Repository 직접 UPDATE 이후 기존 Member 객체에는 이전 값이
    // 남아 있을 수 있으므로 검증된 요청값으로 응답을 구성한다.
    List<PreferredRegionCode> resultRegions =
        regions != null
            ? regions
            : currentRegion == null
                ? List.of()
                : List.of(
                    new PreferredRegionCode(
                        currentRegion.getSidoCode(), currentRegion.getSigunguCode()));

    LOG.info("회원 프로필 수정 처리: memberId={}, changed={}", memberId, changed);
    return new MemberProfileDetailsResult(
        member.getId(),
        member.getEmail(),
        normalizedNickname == null ? member.getNickname() : normalizedNickname,
        member.getRegisteredProfileImage(),
        resultRegions,
        themes == null ? currentThemes : themes,
        changed ? now : member.getUpdatedAt());
  }

  /**
   * 로그인한 회원 본인의 프로필 정보를 조회한다.
   *
   * @param memberId 인증된 회원 식별자
   * @return 회원 프로필 조회 결과
   * @throws BusinessException 회원이 없거나 비활성 상태인 경우
   */
  @Transactional(readOnly = true)
  public MemberProfileDetailsResult findProfile(String memberId) {
    Member member = findActiveMember(memberId);
    return toDetailsResult(member);
  }

  /**
   * 현재 적용 중인 프로필 이미지 약관에 대한 회원의 저장된 동의 여부를 확인한다.
   *
   * @param memberId 회원 식별자
   * @throws BusinessException 약관에 동의하지 않은 경우
   */
  @Transactional(readOnly = true)
  public void validateProfileImageConsent(String memberId) {
    requireProfileImageConsent(
        memberAgreementRepository.existsAgreedActiveAgreement(
            memberId, PROFILE_IMAGE_AGREEMENT_CODE));
  }

  /**
   * 회원가입 요청에 프로필 이미지 수집 동의가 포함되어 있는지 확인한다.
   *
   * <p>회원 생성 전에는 저장된 약관 동의가 없으므로 요청값을 검증한다. 현재 적용 중인 약관과의 일치 여부는 회원가입 서비스에서 검증하고 실제 이미지 등록 시 저장된 동의
   * 여부를 다시 확인한다.
   *
   * @param agreements 약관 코드별 동의 여부
   * @throws BusinessException 프로필 이미지 약관에 동의하지 않은 경우
   */
  public void validateSignupProfileImageConsent(Map<String, Boolean> agreements) {
    requireProfileImageConsent(
        agreements != null && Boolean.TRUE.equals(agreements.get(PROFILE_IMAGE_AGREEMENT_CODE)));
  }

  /**
   * 프로필 이미지 등록에 필요한 명시적인 동의를 확인한다.
   *
   * @param agreed 프로필 이미지 약관 동의 여부
   * @throws BusinessException 약관에 동의하지 않은 경우
   */
  private void requireProfileImageConsent(boolean agreed) {
    if (!agreed) {
      LOG.debug("프로필 이미지 등록 거부: code={}", MemberErrorCode.PROFILE_IMAGE_CONSENT_REQUIRED.code());
      throw new BusinessException(MemberErrorCode.PROFILE_IMAGE_CONSENT_REQUIRED);
    }
  }

  /**
   * 회원이 존재하고 활성 상태인지 확인한다.
   *
   * <p>외부 파일 작업 이후의 잠금 조회에서 최신 회원 상태를 읽을 수 있도록 엔티티를 적재하지 않고 존재 여부만 확인한다.
   *
   * @param memberId 회원 식별자
   * @throws BusinessException 회원이 없거나 비활성 상태인 경우
   */
  @Transactional(readOnly = true)
  public void validateActiveMember(String memberId) {
    if (!memberRepository.existsByIdAndActiveTrue(memberId)) {
      throw new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND);
    }
  }

  private Member findActiveMember(String memberId) {
    return memberRepository
        .findById(memberId)
        .filter(Member::isActive)
        .orElseThrow(() -> new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND));
  }

  /**
   * 회원 행을 잠그고 활성 상태인 회원을 조회한다.
   *
   * @param memberId 회원 식별자
   * @return 활성 회원 정보
   * @throws BusinessException 회원이 없거나 비활성 상태인 경우
   */
  Member findActiveMemberForUpdate(String memberId) {
    return memberRepository
        .findByIdForUpdate(memberId)
        .filter(Member::isActive)
        .orElseThrow(() -> new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND));
  }

  /**
   * 선호 지역 코드에 해당하는 지역을 조회한다.
   *
   * @param requested 요청된 선호 지역 코드
   * @return 조회된 지역
   * @throws RegionException 선택 불가능하거나 존재하지 않는 지역인 경우
   */
  private Region resolvePreferredRegion(PreferredRegionCode requested) {
    if (!ALLOWED_PREFERRED_REGIONS.contains(requested)) {
      throw new RegionException(RegionErrorCode.INVALID_PATH);
    }

    List<Region> regions =
        regionRepository.findBySidoCodeAndSigunguCodeIn(
            requested.sidoCode(), List.of(requested.sigunguCode()));

    if (regions.size() != 1) {
      throw new RegionException(RegionErrorCode.INVALID_PATH);
    }

    return regions.getFirst();
  }

  private String validateNicknameChange(Member member, String nickname, LocalDateTime now) {

    if (nickname.isBlank()) {
      throw new InvalidRequestException("닉네임은 필수입니다.");
    }

    String normalizedNickname = nickname.strip();

    // 동일한 닉네임이면 변경할 필요 없음
    if (member.getNickname().equalsIgnoreCase(normalizedNickname)) {
      return null;
    }

    LocalDateTime lastUpdatedAt = member.getNicknameUpdatedAt();

    // 최초 변경은 허용, 이후 변경은 90일 제한
    if (lastUpdatedAt != null && now.isBefore(lastUpdatedAt.plusDays(90))) {
      LOG.debug("닉네임 변경 거부: code={}", MemberErrorCode.NICKNAME_CHANGE_TOO_SOON.code());
      throw new BusinessException(MemberErrorCode.NICKNAME_CHANGE_TOO_SOON);
    }

    // 기존 회원가입과 동일한 형식·금칙어·중복 검증
    if (!signupService.isNicknameAvailable(normalizedNickname)) {
      throw new BusinessException(MemberErrorCode.NICKNAME_ALREADY_EXISTS);
    }

    return normalizedNickname;
  }

  private MemberProfileDetailsResult toDetailsResult(Member member) {
    Region region = member.getPreferredRegion();

    List<PreferredRegionCode> regions =
        region == null
            ? List.of()
            : List.of(new PreferredRegionCode(region.getSidoCode(), region.getSigunguCode()));

    return new MemberProfileDetailsResult(
        member.getId(),
        member.getEmail(),
        member.getNickname(),
        member.getRegisteredProfileImage(),
        regions,
        member.getPreferredThemes(),
        member.getUpdatedAt());
  }

  /**
   * 활성 회원의 프로필 이미지를 기본 이미지로 복원한다.
   *
   * <p>이미 기본 이미지이면 수정 시각을 유지한다. 실제 초기화 시 UPDATE에서도 활성 상태를 확인한다.
   *
   * @param memberId 회원 식별자
   * @return 초기화된 프로필 이미지 정보
   * @throws BusinessException 회원이 없거나 비활성 상태인 경우
   */
  @Transactional
  public MemberProfileResult resetProfileImage(String memberId) {
    Member member = findActiveMemberForUpdate(memberId);
    LocalDateTime updatedAt = member.getUpdatedAt();

    if (member.getRegisteredProfileImage() != null) {
      updatedAt = LocalDateTime.now();
      int updated = memberRepository.resetProfileImage(memberId, updatedAt);

      if (updated != 1) {
        LOG.warn("프로필 이미지 초기화 거부: memberId={}, updatedRows={}", memberId, updated);
        throw new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND);
      }
      LOG.info("프로필 이미지 초기화 저장: memberId={}", memberId);
    }

    return new MemberProfileResult(member.getId(), null, updatedAt);
  }

  /**
   * 회원을 탈퇴 상태로 변경하고 개인정보 및 이용 권한을 제거한다.
   *
   * <p>기존 서비스 데이터의 참조 관계를 유지하기 위해 회원 행은 보존한다.
   *
   * <p>LOCAL 회원의 이메일 인증정보와 로그인 실패 기록을 제거하고, 모든 가입 방식에서 기존 회원가입 인증정보를 무효화한다.
   *
   * @param memberId 탈퇴할 회원 식별자
   * @throws BusinessException 회원이 없거나 이미 비활성 상태인 경우
   */
  @Transactional
  public void withdraw(String memberId) {

    Member member = findActiveMemberForUpdate(memberId);

    String email = member.getEmail();
    MemberProvider provider = member.getProvider();

    // 개인정보 파기 전에 기존 가입 식별자를 확보한다.
    String signupIdentifier = provider == MemberProvider.LOCAL ? email : member.getProviderUserId();

    LocalDateTime now = LocalDateTime.now();

    int updated = memberRepository.deactivate(memberId, now);

    if (updated != 1) {
      throw new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND);
    }

    // 약관 동의 이력은 유지하고 서비스 이용 권한만 제거한다.
    memberRoleRepository.deleteByMemberId(memberId);

    // 탈퇴 이전에 발급된 모든 가입 인증정보를 무효화한다.
    if (signupIdentifier != null && !signupIdentifier.isBlank()) {
      signupProofService.revoke(provider, signupIdentifier);
    }

    if (provider == MemberProvider.LOCAL && email != null) {
      emailVerificationService.clearPasswordReset(email, memberId);
      emailVerificationService.clearSignupVerification(email);
      loginAttemptService.resetFailures(email);
    }
    LOG.info("회원 탈퇴 정보 저장: memberId={}, provider={}", memberId, provider);
  }

  /**
   * 실제 탈퇴가 완료된 회원인지 확인한다.
   *
   * @param memberId 회원 식별자
   * @return 탈퇴 완료 여부
   */
  @Transactional(readOnly = true)
  public boolean isWithdrawn(String memberId) {
    return memberRepository.existsByIdAndWithdrawnAtIsNotNull(memberId);
  }

  /**
   * 프로필 파일 정리가 필요한 탈퇴 회원을 조회한다.
   *
   * @param afterId 직전에 조회한 마지막 회원 식별자
   * @return 정리 대상 회원 식별자 목록
   */
  @Transactional(readOnly = true)
  public List<String> findWithdrawnMembersWithProfileFiles(String afterId) {
    return memberRepository.findWithdrawnMemberIdsWithProfileFiles(afterId);
  }
}
