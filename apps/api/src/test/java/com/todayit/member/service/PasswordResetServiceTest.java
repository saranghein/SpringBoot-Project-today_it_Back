package com.todayit.member.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.todayit.common.auth.service.LoginAttemptService;
import com.todayit.common.exception.InvalidRequestException;
import com.todayit.member.entity.BlocklistMatchType;
import com.todayit.member.entity.EmailVerificationPurpose;
import com.todayit.member.entity.Member;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.EmailVerificationCodeExpiredException;
import com.todayit.member.exception.InvalidEmailVerificationTokenException;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.repository.MemberRepository;
import com.todayit.member.repository.PasswordBlocklistRepository;
import com.todayit.member.service.model.EmailVerificationConfirmResult;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class PasswordResetServiceTest {

  private static final String EMAIL = "test@test.com";
  private static final String RESET_TOKEN = "reset-token";
  private static final String PREVIOUS_MEMBER_ID = "previous-member";
  private static final String NEW_PASSWORD = "NewPassword123!";

  @Mock private MemberRepository memberRepository;
  @Mock private PasswordBlocklistRepository passwordBlocklistRepository;
  @Mock private EmailVerificationService emailVerificationService;
  @Mock private PasswordEncoder passwordEncoder;
  @Mock private LoginAttemptService loginAttemptService;

  private PasswordResetService passwordResetService;

  @BeforeEach
  void setUp() {
    passwordResetService =
        new PasswordResetService(
            memberRepository,
            passwordBlocklistRepository,
            emailVerificationService,
            passwordEncoder,
            loginAttemptService);
  }

  @Test
  @DisplayName("인증된 LOCAL 회원의 비밀번호를 변경하고 로그인 잠금을 해제한다")
  void resetsPasswordAndUnlocksLogin() {
    // given
    Member member = Member.createLocal(EMAIL, "old-password-hash", "테스트");

    when(emailVerificationService.findPasswordResetMemberId(RESET_TOKEN))
        .thenReturn(member.getId());

    when(memberRepository.findByIdForUpdate(member.getId())).thenReturn(Optional.of(member));

    when(passwordEncoder.encode(NEW_PASSWORD)).thenReturn("new-password-hash");

    when(memberRepository.updatePassword(
            eq(member.getId()), eq("new-password-hash"), any(LocalDateTime.class)))
        .thenReturn(1);

    // when
    passwordResetService.resetPassword(RESET_TOKEN, NEW_PASSWORD);

    // then
    verify(emailVerificationService).consumePasswordResetToken(member.getId(), RESET_TOKEN);

    verify(memberRepository)
        .updatePassword(eq(member.getId()), eq("new-password-hash"), any(LocalDateTime.class));

    verify(loginAttemptService).resetFailures(EMAIL);
  }

  @Test
  @DisplayName("기존 비밀번호와 동일하면 변경하지 않는다")
  void rejectsSamePassword() {
    // given
    Member member = Member.createLocal(EMAIL, "old-password-hash", "테스트");

    when(emailVerificationService.findPasswordResetMemberId(RESET_TOKEN))
        .thenReturn(member.getId());

    when(memberRepository.findByIdForUpdate(member.getId())).thenReturn(Optional.of(member));

    when(passwordEncoder.matches(NEW_PASSWORD, member.getPassword())).thenReturn(true);

    // when
    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () -> passwordResetService.resetPassword(RESET_TOKEN, NEW_PASSWORD));

    // then
    assertEquals("기존 비밀번호와 다른 비밀번호를 입력해 주세요.", exception.getMessage());

    verify(emailVerificationService, never())
        .consumePasswordResetToken(member.getId(), RESET_TOKEN);

    verify(loginAttemptService, never()).resetFailures(EMAIL);
  }

  @Test
  @DisplayName("만료되거나 유효하지 않은 토큰은 거부한다")
  void rejectsInvalidResetToken() {
    // given
    when(emailVerificationService.findPasswordResetMemberId(RESET_TOKEN))
        .thenThrow(new InvalidEmailVerificationTokenException());

    // when
    InvalidEmailVerificationTokenException exception =
        assertThrows(
            InvalidEmailVerificationTokenException.class,
            () -> passwordResetService.resetPassword(RESET_TOKEN, NEW_PASSWORD));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_TOKEN_INVALID, exception.getErrorCode());

    verify(loginAttemptService, never()).resetFailures(EMAIL);
  }

  @Test
  @DisplayName("이전 회원 ID가 존재하지 않으면 비밀번호를 재설정할 수 없다")
  void rejectsMissingResetMember() {
    // given
    when(emailVerificationService.findPasswordResetMemberId(RESET_TOKEN))
        .thenReturn(PREVIOUS_MEMBER_ID);

    when(memberRepository.findByIdForUpdate(PREVIOUS_MEMBER_ID)).thenReturn(Optional.empty());

    // when
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> passwordResetService.resetPassword(RESET_TOKEN, NEW_PASSWORD));

    // then
    verify(emailVerificationService, never())
        .consumePasswordResetToken(PREVIOUS_MEMBER_ID, RESET_TOKEN);
  }

  @Test
  @DisplayName("금칙 비밀번호는 변경하지 않는다")
  void rejectsBlockedPassword() {
    // given
    when(passwordBlocklistRepository.existsByWordAndMatchTypeAndEnabledTrue(
            NEW_PASSWORD, BlocklistMatchType.EXACT))
        .thenReturn(true);

    // when
    assertThrows(
        InvalidRequestException.class,
        () -> passwordResetService.resetPassword(RESET_TOKEN, NEW_PASSWORD));

    // then
    verify(emailVerificationService, never()).findPasswordResetMemberId(RESET_TOKEN);
  }

  @Test
  @DisplayName("활성 LOCAL 회원에게만 인증번호를 발송한다")
  void sendsVerificationForActiveLocalMember() {
    // given
    Member member = Member.createLocal(EMAIL, "password-hash", "테스트");

    when(memberRepository.findByEmailAndProvider(EMAIL, MemberProvider.LOCAL))
        .thenReturn(Optional.of(member));

    // when
    passwordResetService.requestVerificationCode(EMAIL);

    // then
    verify(emailVerificationService)
        .issueCode(EMAIL, EmailVerificationPurpose.PASSWORD_RESET, member.getId());
  }

  @Test
  @DisplayName("재설정 대상이 아니면 인증번호 없이 발송 제한만 처리한다")
  void skipsVerificationForUnknownMember() {
    // given
    when(memberRepository.findByEmailAndProvider(EMAIL, MemberProvider.LOCAL))
        .thenReturn(Optional.empty());

    // when
    passwordResetService.requestVerificationCode(EMAIL);

    // then
    verify(emailVerificationService).recordSkippedPasswordResetRequest(EMAIL);

    verify(emailVerificationService, never())
        .issueCode(eq(EMAIL), eq(EmailVerificationPurpose.PASSWORD_RESET), any());
  }

  @Test
  @DisplayName("비밀번호 재설정 인증번호 확인은 현재 활성 LOCAL 회원의 식별자를 전달한다")
  void confirmsCodeForActiveLocalMember() {
    // given
    Member member = Member.createLocal(EMAIL, "password-hash", "테스트");

    when(memberRepository.findByEmailAndProvider(EMAIL, MemberProvider.LOCAL))
        .thenReturn(Optional.of(member));
    when(emailVerificationService.confirmCode(
            EMAIL, EmailVerificationPurpose.PASSWORD_RESET, "123456", member.getId()))
        .thenReturn(EmailVerificationConfirmResult.verified(RESET_TOKEN));

    // when
    EmailVerificationConfirmResult result =
        passwordResetService.confirmVerificationCode(EMAIL, "123456");

    // then
    assertTrue(result.verified());
    assertEquals(RESET_TOKEN, result.verificationToken());
  }

  @Test
  @DisplayName("비밀번호 재설정 대상 회원이 없으면 인증번호 확인을 거부한다")
  void rejectsVerificationForUnknownMember() {
    // given
    when(memberRepository.findByEmailAndProvider(EMAIL, MemberProvider.LOCAL))
        .thenReturn(Optional.empty());

    // when & then
    assertThrows(
        EmailVerificationCodeExpiredException.class,
        () -> passwordResetService.confirmVerificationCode(EMAIL, "123456"));

    verify(emailVerificationService, never()).confirmCode(any(), any(), any(), any());
  }

  @Test
  @DisplayName("비밀번호 정책을 위반하면 토큰을 소비하거나 비밀번호를 변경하지 않는다")
  void rejectsPasswordPolicyViolation() {
    // given
    String invalidPassword = "short";

    // when
    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () -> passwordResetService.resetPassword(RESET_TOKEN, invalidPassword));

    // then
    assertEquals("비밀번호는 10자 이상 72자 이하로 입력해 주세요.", exception.getMessage());

    verifyNoInteractions(
        memberRepository,
        passwordBlocklistRepository,
        emailVerificationService,
        passwordEncoder,
        loginAttemptService);
  }
}
