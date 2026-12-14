package com.todayit.member.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.todayit.common.auth.service.LoginAttemptService;
import com.todayit.common.exception.BusinessException;
import com.todayit.member.entity.Member;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.LoginFailedException;
import com.todayit.member.exception.LoginLockedException;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.repository.MemberRepository;
import com.todayit.member.service.command.LoginCommand;
import com.todayit.member.service.model.MemberLoginResult;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class MemberLoginServiceTest {

  @Mock private MemberRepository memberRepository;

  @Mock private PasswordEncoder passwordEncoder;

  @Mock private LoginAttemptService loginAttemptService;

  @Mock private Member member;

  private MemberLoginService memberLoginService;

  @BeforeEach
  void setUp() {
    memberLoginService =
        new MemberLoginService(memberRepository, passwordEncoder, loginAttemptService);
  }

  @Test
  @DisplayName("LOCAL 활성 회원의 비밀번호가 일치하면 로그인에 성공한다")
  void logsInWhenLocalActiveMemberPasswordMatches() {
    // given
    String email = "test@test.com";
    String password = "password1234";
    String encodedPassword = "encoded-password";
    String memberId = "member-1";
    String nickname = "테스트";
    List<String> roles = List.of("DEV", "USER");
    LoginCommand command = new LoginCommand(email, password);

    when(memberRepository.findByEmailAndProviderForUpdate(email, MemberProvider.LOCAL))
        .thenReturn(Optional.of(member));
    when(member.isActive()).thenReturn(true);
    when(loginAttemptService.isLocked(email)).thenReturn(false);
    when(member.getPassword()).thenReturn(encodedPassword);
    when(passwordEncoder.matches(password, encodedPassword)).thenReturn(true);
    when(member.getId()).thenReturn(memberId);
    when(member.getNickname()).thenReturn(nickname);
    when(memberRepository.findRoleNamesByMemberId(memberId)).thenReturn(roles);

    // when
    MemberLoginResult result = memberLoginService.login(command);

    // then
    assertEquals(memberId, result.memberId());
    assertEquals(nickname, result.nickname());
    assertEquals(false, result.coupleConnected());
    assertEquals(roles, result.roles());

    verify(loginAttemptService).resetFailures(email);
    verify(loginAttemptService, never()).recordFailure(email);
  }

  @Test
  @DisplayName("로그인 실패 횟수 초과로 잠긴 LOCAL 활성 회원은 로그인을 차단한다")
  void throwsLoginLockedExceptionWhenAccountIsLocked() {
    // given
    String email = "test@test.com";
    String password = "password1234";
    LoginCommand command = new LoginCommand(email, password);

    when(memberRepository.findByEmailAndProviderForUpdate(email, MemberProvider.LOCAL))
        .thenReturn(Optional.of(member));
    when(member.isActive()).thenReturn(true);
    when(loginAttemptService.isLocked(email)).thenReturn(true);

    // when
    LoginLockedException exception =
        assertThrows(LoginLockedException.class, () -> memberLoginService.login(command));

    // then
    assertEquals("로그인 시도 횟수를 초과했습니다. 비밀번호를 변경해주세요.", exception.getMessage());

    verify(passwordEncoder, never()).matches(anyString(), anyString());
    verify(loginAttemptService, never()).recordFailure(email);
    verify(loginAttemptService, never()).resetFailures(email);
  }

  @Test
  @DisplayName("가입되지 않은 LOCAL 이메일은 실패 횟수를 증가시키지 않고 로그인에 실패한다")
  void throwsLoginFailedExceptionWhenLocalMemberDoesNotExist() {
    // given
    String email = "test@test.com";
    String password = "password1234";
    LoginCommand command = new LoginCommand(email, password);

    when(memberRepository.findByEmailAndProviderForUpdate(email, MemberProvider.LOCAL))
        .thenReturn(Optional.empty());

    // when
    LoginFailedException exception =
        assertThrows(LoginFailedException.class, () -> memberLoginService.login(command));

    // then
    assertEquals("이메일 또는 비밀번호가 올바르지 않습니다.", exception.getMessage());

    verify(loginAttemptService, never()).isLocked(email);
    verify(loginAttemptService, never()).recordFailure(email);
    verify(loginAttemptService, never()).resetFailures(email);
    verify(passwordEncoder).matches(eq(password), anyString());
  }

  @Test
  @DisplayName("탈퇴한 LOCAL 회원은 실패 횟수를 증가시키지 않고 로그인에 실패한다")
  void throwsLoginFailedExceptionWhenMemberIsInactive() {
    // given
    String email = "test@test.com";
    String password = "password1234";
    LoginCommand command = new LoginCommand(email, password);

    when(memberRepository.findByEmailAndProviderForUpdate(email, MemberProvider.LOCAL))
        .thenReturn(Optional.of(member));
    when(member.isActive()).thenReturn(false);

    // when
    LoginFailedException exception =
        assertThrows(LoginFailedException.class, () -> memberLoginService.login(command));

    // then
    assertEquals("이메일 또는 비밀번호가 올바르지 않습니다.", exception.getMessage());

    verify(loginAttemptService, never()).isLocked(email);
    verify(loginAttemptService, never()).recordFailure(email);
    verify(loginAttemptService, never()).resetFailures(email);
    verify(passwordEncoder).matches(eq(password), anyString());
  }

  @Test
  @DisplayName("LOCAL 활성 회원의 비밀번호가 틀리면 실패 횟수를 증가시킨다")
  void recordsFailureWhenPasswordDoesNotMatch() {
    // given
    String email = "test@test.com";
    String password = "wrong-password";
    String encodedPassword = "encoded-password";
    LoginCommand command = new LoginCommand(email, password);

    when(memberRepository.findByEmailAndProviderForUpdate(email, MemberProvider.LOCAL))
        .thenReturn(Optional.of(member));
    when(member.isActive()).thenReturn(true);
    when(loginAttemptService.isLocked(email)).thenReturn(false);
    when(member.getPassword()).thenReturn(encodedPassword);
    when(passwordEncoder.matches(password, encodedPassword)).thenReturn(false);
    when(loginAttemptService.recordFailure(email)).thenReturn(3L);

    // when
    LoginFailedException exception =
        assertThrows(LoginFailedException.class, () -> memberLoginService.login(command));

    // then
    assertEquals("이메일 또는 비밀번호가 올바르지 않습니다.", exception.getMessage());
    assertEquals(3L, exception.getDetails().get("failureCount"));

    verify(loginAttemptService).recordFailure(email);
    verify(loginAttemptService, never()).resetFailures(email);
  }

  @Test
  @DisplayName("LOCAL 활성 회원의 5번째 비밀번호 실패 시 계정을 잠근다")
  void throwsLoginLockedExceptionOnFifthPasswordFailure() {
    // given
    String email = "test@test.com";
    String password = "wrong-password";
    String encodedPassword = "encoded-password";
    LoginCommand command = new LoginCommand(email, password);

    when(memberRepository.findByEmailAndProviderForUpdate(email, MemberProvider.LOCAL))
        .thenReturn(Optional.of(member));
    when(member.isActive()).thenReturn(true);
    when(loginAttemptService.isLocked(email)).thenReturn(false);
    when(member.getPassword()).thenReturn(encodedPassword);
    when(passwordEncoder.matches(password, encodedPassword)).thenReturn(false);
    when(loginAttemptService.recordFailure(email)).thenReturn(5L);

    // when
    LoginLockedException exception =
        assertThrows(LoginLockedException.class, () -> memberLoginService.login(command));

    // then
    assertEquals("로그인 시도 횟수를 초과했습니다. 비밀번호를 변경해주세요.", exception.getMessage());

    verify(loginAttemptService).recordFailure(email);
    verify(loginAttemptService, never()).resetFailures(email);
  }

  @Test
  @DisplayName("회원에게 권한이 없으면 로그인 처리 중 예외가 발생한다")
  void throwsExceptionWhenMemberHasNoRole() {
    // given
    String email = "test@test.com";
    String password = "password1234";
    String encodedPassword = "encoded-password";
    String memberId = "member-1";
    LoginCommand command = new LoginCommand(email, password);

    when(memberRepository.findByEmailAndProviderForUpdate(email, MemberProvider.LOCAL))
        .thenReturn(Optional.of(member));
    when(member.isActive()).thenReturn(true);
    when(loginAttemptService.isLocked(email)).thenReturn(false);
    when(member.getPassword()).thenReturn(encodedPassword);
    when(passwordEncoder.matches(password, encodedPassword)).thenReturn(true);
    when(member.getId()).thenReturn(memberId);
    when(memberRepository.findRoleNamesByMemberId(memberId)).thenReturn(List.of());

    // when
    IllegalStateException exception =
        assertThrows(IllegalStateException.class, () -> memberLoginService.login(command));

    // then
    assertEquals("회원 권한 정보가 없습니다.", exception.getMessage());

    verify(loginAttemptService, never()).resetFailures(email);
  }

  @Test
  @DisplayName("활성 회원은 로그인 토큰 발급 전 검증에 성공한다")
  void validatesActiveMemberForTokenIssuance() {
    // given
    String memberId = "member-1";

    when(memberRepository.findActiveStatusForUpdate(memberId)).thenReturn(Optional.of(true));

    // when & then
    assertDoesNotThrow(() -> memberLoginService.validateActiveMemberForTokenIssuance(memberId));
  }

  @Test
  @DisplayName("비활성 회원은 로그인 토큰을 발급할 수 없다")
  void rejectsInactiveMemberForTokenIssuance() {
    // given
    String memberId = "member-1";

    when(memberRepository.findActiveStatusForUpdate(memberId)).thenReturn(Optional.of(false));

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () -> memberLoginService.validateActiveMemberForTokenIssuance(memberId));

    // then
    assertEquals(MemberErrorCode.MEMBER_NOT_FOUND, exception.getErrorCode());
  }

  @Test
  @DisplayName("존재하지 않는 회원은 로그인 토큰을 발급할 수 없다")
  void rejectsMissingMemberForTokenIssuance() {
    // given
    String memberId = "missing-member";

    when(memberRepository.findActiveStatusForUpdate(memberId)).thenReturn(Optional.empty());

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () -> memberLoginService.validateActiveMemberForTokenIssuance(memberId));

    // then
    assertEquals(MemberErrorCode.MEMBER_NOT_FOUND, exception.getErrorCode());
  }
}
