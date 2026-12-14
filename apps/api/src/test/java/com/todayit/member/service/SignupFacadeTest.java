package com.todayit.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.todayit.common.exception.BusinessException;
import com.todayit.common.file.entity.FileRelatedType;
import com.todayit.common.file.exception.FileErrorCode;
import com.todayit.common.file.exception.FileException;
import com.todayit.common.file.exception.FileStorageException;
import com.todayit.common.file.service.FileValidationService;
import com.todayit.member.client.external.GoogleIdentity;
import com.todayit.member.client.external.KakaoIdentity;
import com.todayit.member.entity.Member;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.service.command.SignupCommand;
import com.todayit.member.service.model.LoginResult;
import com.todayit.member.service.model.MemberLoginResult;
import com.todayit.member.service.model.MemberProfileResult;
import com.todayit.member.service.model.SignupResult;
import com.todayit.member.service.model.SignupResult.ProfileImageStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.multipart.MultipartFile;

@ExtendWith(MockitoExtension.class)
class SignupFacadeTest {

  @Mock private SignupService signupService;
  @Mock private GoogleSignupTokenService googleSignupTokenService;
  @Mock private KakaoSignupTokenService kakaoSignupTokenService;
  @Mock private MemberProfileFacade memberProfileFacade;
  @Mock private MemberProfileService memberProfileService;
  @Mock private FileValidationService fileValidationService;
  @Mock private LoginFacade loginFacade;

  private SignupFacade signupFacade;

  private static final Map<String, Boolean> AGREEMENTS =
      Map.of(
          "TOS", true,
          "ACCOUNT_PRIVACY", true);

  @BeforeEach
  void setUp() {
    signupFacade =
        new SignupFacade(
            signupService,
            googleSignupTokenService,
            kakaoSignupTokenService,
            memberProfileFacade,
            memberProfileService,
            fileValidationService,
            loginFacade);
  }

  @Test
  @DisplayName("GOOGLE 회원가입은 DB 저장 이후 가입 토큰을 무효화한다")
  void signsUpGoogleMember() {
    // given
    String token = "google-signup-token";

    SignupCommand command =
        new SignupCommand(MemberProvider.GOOGLE, null, null, null, token, "구글회원", AGREEMENTS);

    GoogleIdentity identity = new GoogleIdentity("google-123", "google@test.com", true);

    Member member = Member.createGoogle("google-123", "구글회원");

    when(googleSignupTokenService.getVerifiedIdentity(token)).thenReturn(identity);

    when(signupService.createGoogleMember(command, identity)).thenReturn(member);

    LoginResult login = stubLogin(member);

    // when
    SignupResult result = signupFacade.signup(command, List.of());

    // then
    assertThat(result.member()).isSameAs(member);
    assertThat(result.loginResult()).isEqualTo(login);

    // 토큰 검증 → 회원 생성 → 토큰 삭제 순서 확인
    InOrder inOrder = inOrder(googleSignupTokenService, signupService);

    inOrder.verify(googleSignupTokenService).getVerifiedIdentity(token);

    inOrder.verify(signupService).createGoogleMember(command, identity);

    inOrder.verify(googleSignupTokenService).invalidate(token);
  }

  @Test
  @DisplayName("GOOGLE 회원가입 DB 저장 실패 시 가입 토큰을 삭제하지 않는다")
  void preservesTokenWhenGoogleSignupFails() {
    // given
    String token = "google-signup-token";

    SignupCommand command =
        new SignupCommand(MemberProvider.GOOGLE, null, null, null, token, "구글회원", AGREEMENTS);

    GoogleIdentity identity = new GoogleIdentity("google-123", "google@test.com", true);

    when(googleSignupTokenService.getVerifiedIdentity(token)).thenReturn(identity);

    when(signupService.createGoogleMember(command, identity))
        .thenThrow(new IllegalStateException("DB 저장 실패"));

    // when & then
    assertThatThrownBy(() -> signupFacade.signup(command, List.of()))
        .isInstanceOf(IllegalStateException.class);

    // 가입 실패 시 재시도할 수 있도록 토큰 유지
    verify(googleSignupTokenService, never()).invalidate(token);
  }

  @Test
  @DisplayName("가입 성공 후 Redis 정리가 실패해도 회원가입 결과는 유지한다")
  void returnsMemberWhenTokenCleanupFails() {
    // given
    String token = "google-signup-token";

    SignupCommand command =
        new SignupCommand(MemberProvider.GOOGLE, null, null, null, token, "구글회원", AGREEMENTS);

    GoogleIdentity identity = new GoogleIdentity("google-123", "google@test.com", true);

    Member member = Member.createGoogle("google-123", "구글회원");

    when(googleSignupTokenService.getVerifiedIdentity(token)).thenReturn(identity);

    when(signupService.createGoogleMember(command, identity)).thenReturn(member);

    doThrow(new DataAccessResourceFailureException("Redis 연결 실패"))
        .when(googleSignupTokenService)
        .invalidate(token);

    LoginResult login = stubLogin(member);

    // when
    SignupResult result = signupFacade.signup(command, List.of());

    // then
    assertThat(result.member()).isSameAs(member);
    assertThat(result.loginResult()).isEqualTo(login);
  }

  @Test
  @DisplayName("KAKAO 회원가입은 DB 저장 후 가입 토큰을 무효화한다")
  void signsUpKakaoMember() {
    // given
    String token = "kakao-signup-token";

    SignupCommand command =
        new SignupCommand(MemberProvider.KAKAO, null, null, null, token, "카카오회원", AGREEMENTS);

    KakaoIdentity identity = new KakaoIdentity("123456789", null, false);

    Member member = Member.createKakao("123456789", "카카오회원");

    when(kakaoSignupTokenService.getVerifiedIdentity(token)).thenReturn(identity);

    when(signupService.createKakaoMember(command, identity)).thenReturn(member);

    LoginResult login = stubLogin(member);

    // when
    SignupResult result = signupFacade.signup(command, List.of());

    // then
    assertThat(result.member()).isSameAs(member);
    assertThat(result.loginResult()).isEqualTo(login);

    InOrder inOrder = inOrder(kakaoSignupTokenService, signupService);

    inOrder.verify(kakaoSignupTokenService).getVerifiedIdentity(token);

    inOrder.verify(signupService).createKakaoMember(command, identity);

    inOrder.verify(kakaoSignupTokenService).invalidate(token);
  }

  @Test
  @DisplayName("KAKAO 회원가입 실패 시 임시 토큰을 삭제하지 않는다")
  void preservesKakaoTokenWhenSignupFails() {
    // given
    String token = "kakao-signup-token";

    SignupCommand command =
        new SignupCommand(MemberProvider.KAKAO, null, null, null, token, "카카오회원", AGREEMENTS);

    KakaoIdentity identity = new KakaoIdentity("123456789", null, false);

    when(kakaoSignupTokenService.getVerifiedIdentity(token)).thenReturn(identity);

    when(signupService.createKakaoMember(command, identity))
        .thenThrow(new IllegalStateException("DB 저장 실패"));

    // when & then
    assertThatThrownBy(() -> signupFacade.signup(command, List.of()))
        .isInstanceOf(IllegalStateException.class);

    verify(kakaoSignupTokenService, never()).invalidate(token);
  }

  @ParameterizedTest
  @EnumSource(MemberProvider.class)
  @DisplayName("모든 가입 방식에서 프로필 이미지와 로그인 토큰을 발급한다")
  void signsUpWithProfileImageAndLogin(MemberProvider provider) {
    // given
    SignupCommand command = signupCommand(provider);
    Member member = stubMemberCreation(command);
    MultipartFile file = profileImage();
    LoginResult login = stubLogin(member);
    String imageUrl = "https://example.com/profile.png";

    when(memberProfileFacade.uploadProfileImage(member.getId(), file))
        .thenReturn(new MemberProfileResult(member.getId(), imageUrl, LocalDateTime.now()));

    // when
    SignupResult result = signupFacade.signup(command, List.of(file));

    // then
    assertThat(result.member()).isSameAs(member);
    assertThat(result.profileImage()).isEqualTo(imageUrl);
    assertThat(result.profileImageStatus()).isEqualTo(ProfileImageStatus.UPLOADED);
    assertThat(result.loginResult()).isEqualTo(login);
    verify(memberProfileService).validateSignupProfileImageConsent(command.agreements());
    verify(fileValidationService).validate(FileRelatedType.MEMBER_PROFILE, List.of(file));
  }

  @ParameterizedTest
  @EnumSource(MemberProvider.class)
  @DisplayName("모든 가입 방식에서 이미지가 없어도 로그인 토큰을 발급한다")
  void signsUpWithoutProfileImage(MemberProvider provider) {
    // given
    SignupCommand command = signupCommand(provider);
    Member member = stubMemberCreation(command);
    LoginResult login = stubLogin(member);

    // when
    SignupResult result = signupFacade.signup(command, List.of());

    // then
    assertThat(result.member()).isSameAs(member);
    assertThat(result.profileImage()).isNull();
    assertThat(result.profileImageStatus()).isEqualTo(ProfileImageStatus.NOT_REQUESTED);
    assertThat(result.loginResult()).isEqualTo(login);
    verifyNoInteractions(memberProfileFacade, memberProfileService, fileValidationService);
  }

  @Test
  @DisplayName("프로필 이미지 약관에 동의하지 않으면 회원 생성 전에 거부한다")
  void rejectsImageBeforeSignupWithoutConsent() {
    // given
    SignupCommand command =
        new SignupCommand(
            "test@example.com", "verification-token", "Password123!", "테스트", AGREEMENTS);

    doThrow(new BusinessException(MemberErrorCode.PROFILE_IMAGE_CONSENT_REQUIRED))
        .when(memberProfileService)
        .validateSignupProfileImageConsent(command.agreements());

    // when
    assertThatThrownBy(() -> signupFacade.signup(command, List.of(profileImage())))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(MemberErrorCode.PROFILE_IMAGE_CONSENT_REQUIRED));

    // then
    verifyNoInteractions(signupService, fileValidationService, memberProfileFacade, loginFacade);
  }

  @Test
  @DisplayName("잘못된 프로필 이미지가 첨부되면 회원 생성 전에 거부한다")
  void rejectsInvalidImageBeforeSignup() {
    // given
    SignupCommand command = signupCommand(MemberProvider.LOCAL);
    List<MultipartFile> files = List.of(profileImage());

    when(fileValidationService.validate(FileRelatedType.MEMBER_PROFILE, files))
        .thenThrow(new FileException(FileErrorCode.CONTENT_MISMATCH));

    // when
    assertThatThrownBy(() -> signupFacade.signup(command, files))
        .isInstanceOfSatisfying(
            FileException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(FileErrorCode.CONTENT_MISMATCH));

    // then
    verifyNoInteractions(signupService, memberProfileFacade, loginFacade);
  }

  @Test
  @DisplayName("회원 저장에 실패하면 이미지 등록과 자동 로그인을 실행하지 않는다")
  void skipsPostSignupOperationsWhenMemberCreationFails() {
    // given
    SignupCommand command = signupCommand(MemberProvider.LOCAL);

    when(signupService.createLocalMember(command))
        .thenThrow(new BusinessException(MemberErrorCode.EMAIL_ALREADY_EXISTS));

    // when
    assertThatThrownBy(() -> signupFacade.signup(command, List.of(profileImage())))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(MemberErrorCode.EMAIL_ALREADY_EXISTS));

    // then
    verifyNoInteractions(memberProfileFacade, loginFacade);
  }

  @ParameterizedTest
  @EnumSource(
      value = FileErrorCode.class,
      names = {"INVALID_NAME", "CONTENT_MISMATCH", "READ_FAILED", "STORAGE_FAILED"})
  @ExtendWith(OutputCaptureExtension.class)
  @DisplayName("가입 후 이미지 등록 실패 원인을 기록하고 로그인 토큰을 발급한다")
  void preservesSignupWhenImageUploadFails(FileErrorCode errorCode, CapturedOutput output) {
    // given
    SignupCommand command = signupCommand(MemberProvider.LOCAL);
    Member member = stubMemberCreation(command);
    MultipartFile file = profileImage();
    LoginResult login = stubLogin(member);

    FileException failure =
        errorCode == FileErrorCode.STORAGE_FAILED
            ? new FileStorageException()
            : new FileException(errorCode);
    when(memberProfileFacade.uploadProfileImage(member.getId(), file)).thenThrow(failure);

    // when
    SignupResult result = signupFacade.signup(command, List.of(file));

    // then
    assertThat(result.member()).isSameAs(member);
    assertThat(result.profileImage()).isNull();
    assertThat(result.profileImageStatus()).isEqualTo(ProfileImageStatus.FAILED);
    assertThat(result.loginResult()).isEqualTo(login);
    assertThat(output.getAll()).contains("code=" + errorCode.code());
  }

  @Test
  @DisplayName("자동 로그인에 실패해도 등록한 이미지와 회원가입 결과를 유지한다")
  void preservesImageWhenTokenIssuanceFails() {
    // given
    SignupCommand command = signupCommand(MemberProvider.GOOGLE);
    Member member = stubMemberCreation(command);
    MultipartFile file = profileImage();
    String imageUrl = "https://example.com/profile.png";

    when(memberProfileFacade.uploadProfileImage(member.getId(), file))
        .thenReturn(new MemberProfileResult(member.getId(), imageUrl, LocalDateTime.now()));
    when(loginFacade.issueTokensForMember(member))
        .thenThrow(new DataAccessResourceFailureException("로그인 세션 생성에 실패했습니다."));

    // when
    SignupResult result = signupFacade.signup(command, List.of(file));

    // then
    assertThat(result.member()).isSameAs(member);
    assertThat(result.profileImage()).isEqualTo(imageUrl);
    assertThat(result.profileImageStatus()).isEqualTo(ProfileImageStatus.UPLOADED);
    assertThat(result.loginResult()).isNull();
  }

  @Test
  @DisplayName("이미지와 자동 로그인에 모두 실패해도 회원가입 결과를 유지한다")
  void preservesSignupWhenBothFollowUpOperationsFail() {
    // given
    SignupCommand command = signupCommand(MemberProvider.KAKAO);
    Member member = stubMemberCreation(command);
    MultipartFile file = profileImage();

    when(memberProfileFacade.uploadProfileImage(member.getId(), file))
        .thenThrow(new DataAccessResourceFailureException("파일 메타데이터 저장 실패"));
    when(loginFacade.issueTokensForMember(member))
        .thenThrow(new DataAccessResourceFailureException("Redis 연결 실패"));

    // when
    SignupResult result = signupFacade.signup(command, List.of(file));

    // then
    assertThat(result.member()).isSameAs(member);
    assertThat(result.profileImage()).isNull();
    assertThat(result.profileImageStatus()).isEqualTo(ProfileImageStatus.FAILED);
    assertThat(result.loginResult()).isNull();
  }

  @Test
  @DisplayName("탈퇴로 토큰 발급이 거부된 경우 장애에 의한 부분 성공으로 처리하지 않는다")
  void doesNotHideInactiveMemberError() {
    // given
    SignupCommand command = signupCommand(MemberProvider.LOCAL);
    Member member = stubMemberCreation(command);

    when(loginFacade.issueTokensForMember(member))
        .thenThrow(new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND));

    // when
    assertThatThrownBy(() -> signupFacade.signup(command, List.of()))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));

    // then
    verifyNoInteractions(memberProfileFacade);
  }

  @Test
  @DisplayName("이미지 등록 중 잘못된 데이터 접근 오류를 부분 성공으로 처리하지 않는다")
  void doesNotHideUnexpectedImageDataAccessError() {
    // given
    SignupCommand command = signupCommand(MemberProvider.LOCAL);
    Member member = stubMemberCreation(command);
    MultipartFile file = profileImage();
    InvalidDataAccessResourceUsageException failure =
        new InvalidDataAccessResourceUsageException("잘못된 SQL");

    when(memberProfileFacade.uploadProfileImage(member.getId(), file)).thenThrow(failure);

    // when & then
    assertThatThrownBy(() -> signupFacade.signup(command, List.of(file))).isSameAs(failure);
    verifyNoInteractions(loginFacade);
  }

  @Test
  @DisplayName("자동 로그인 중 잘못된 트랜잭션 사용 오류를 부분 성공으로 처리하지 않는다")
  void doesNotHideInvalidTokenTransactionState() {
    // given
    SignupCommand command = signupCommand(MemberProvider.LOCAL);
    Member member = stubMemberCreation(command);
    IllegalTransactionStateException failure = new IllegalTransactionStateException("잘못된 트랜잭션 상태");

    when(loginFacade.issueTokensForMember(member)).thenThrow(failure);

    // when & then
    assertThatThrownBy(() -> signupFacade.signup(command, List.of())).isSameAs(failure);
  }

  @Test
  @DisplayName("자동 로그인 트랜잭션 완료를 확인하지 못해도 회원가입 결과를 유지한다")
  void preservesSignupWhenLoginTransactionFails() {
    // given
    SignupCommand command = signupCommand(MemberProvider.LOCAL);
    Member member = stubMemberCreation(command);

    when(loginFacade.issueTokensForMember(member))
        .thenThrow(new TransactionSystemException("트랜잭션 완료 실패"));

    // when
    SignupResult result = signupFacade.signup(command, List.of());

    // then
    assertThat(result.member()).isSameAs(member);
    assertThat(result.profileImageStatus()).isEqualTo(ProfileImageStatus.NOT_REQUESTED);
    assertThat(result.loginResult()).isNull();
  }

  @ParameterizedTest
  @EnumSource(MemberProvider.class)
  @ExtendWith(OutputCaptureExtension.class)
  @DisplayName("자동 로그인 중 Redis 명령 실행에 실패해도 생성한 회원을 유지하고 원인 유형만 기록한다")
  void preservesSignupWhenRedisCommandFails(MemberProvider provider, CapturedOutput output) {
    // given
    SignupCommand command = signupCommand(provider);
    Member member = stubMemberCreation(command);

    when(loginFacade.issueTokensForMember(member))
        .thenThrow(
            new RedisSystemException(
                "test-sensitive-redis-command",
                new IllegalStateException("test-sensitive-redis-cause")));

    // when
    SignupResult result = signupFacade.signup(command, List.of());

    // then
    assertThat(result.member()).isSameAs(member);
    assertThat(result.profileImageStatus()).isEqualTo(ProfileImageStatus.NOT_REQUESTED);
    assertThat(result.loginResult()).isNull();
    assertThat(output.getAll())
        .contains("error=RedisSystemException", "cause=IllegalStateException")
        .doesNotContain("test-sensitive-redis-command", "test-sensitive-redis-cause");
  }

  private SignupCommand signupCommand(MemberProvider provider) {
    Map<String, Boolean> agreements =
        Map.of("TOS", true, "ACCOUNT_PRIVACY", true, "PROFILE_IMAGE", true);

    if (provider == MemberProvider.LOCAL) {
      return new SignupCommand(
          "test@example.com", "verification-token", "Password123!", "테스트", agreements);
    }

    return new SignupCommand(provider, null, null, null, "signup-token", "테스트", agreements);
  }

  private Member stubMemberCreation(SignupCommand command) {
    return switch (command.provider()) {
      case LOCAL -> {
        Member member = Member.createLocal(command.email(), "encoded-password", command.nickname());
        when(signupService.createLocalMember(command)).thenReturn(member);
        yield member;
      }
      case GOOGLE -> {
        GoogleIdentity identity = new GoogleIdentity("google-id", null, false);
        Member member = Member.createGoogle(identity.providerUserId(), command.nickname());
        when(googleSignupTokenService.getVerifiedIdentity(command.signupToken()))
            .thenReturn(identity);
        when(signupService.createGoogleMember(command, identity)).thenReturn(member);
        yield member;
      }
      case KAKAO -> {
        KakaoIdentity identity = new KakaoIdentity("123456789", null, false);
        Member member = Member.createKakao(identity.providerUserId(), command.nickname());
        when(kakaoSignupTokenService.getVerifiedIdentity(command.signupToken()))
            .thenReturn(identity);
        when(signupService.createKakaoMember(command, identity)).thenReturn(member);
        yield member;
      }
    };
  }

  private MultipartFile profileImage() {
    return new MockMultipartFile("file", "profile.png", "image/png", new byte[] {1});
  }

  private MemberLoginResult loginMember(Member member) {
    return new MemberLoginResult(member.getId(), member.getNickname(), false, List.of("USER"));
  }

  private LoginResult stubLogin(Member member) {
    MemberLoginResult loginMember = loginMember(member);
    LoginResult login = new LoginResult(loginMember, "access-token", "refresh-token", 3600L);

    when(loginFacade.issueTokensForMember(member)).thenReturn(login);

    return login;
  }
}
