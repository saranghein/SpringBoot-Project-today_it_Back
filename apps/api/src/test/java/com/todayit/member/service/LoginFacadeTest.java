package com.todayit.member.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.todayit.common.auth.jwt.JwtTokenProvider;
import com.todayit.common.auth.token.RefreshTokenResult;
import com.todayit.common.auth.token.RefreshTokenService;
import com.todayit.common.exception.BusinessException;
import com.todayit.member.entity.Member;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.service.command.LoginCommand;
import com.todayit.member.service.model.LoginResult;
import com.todayit.member.service.model.MemberLoginResult;
import io.jsonwebtoken.JwtException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@ExtendWith(MockitoExtension.class)
class LoginFacadeTest {

  @Mock private MemberLoginService memberLoginService;

  @Mock private JwtTokenProvider jwtTokenProvider;

  @Mock private RefreshTokenService refreshTokenService;

  private LoginFacade loginFacade;

  @BeforeEach
  void setUp() {
    loginFacade = new LoginFacade(memberLoginService, jwtTokenProvider, refreshTokenService);
  }

  @Test
  @DisplayName("회원 인증에 성공하면 권한 목록을 포함한 Access Token과 Refresh Token을 발급한다")
  void issuesTokensAfterSuccessfulLogin() {
    // given
    String email = "test@test.com";
    String password = "password";
    String memberId = "member-1";
    String nickname = "테스트";
    List<String> roles = List.of("DEV", "USER");
    String accessToken = "access-token";
    String refreshToken = "refresh-token";
    String sessionId = "session-1";
    long expiresIn = 1800L;

    LoginCommand command = new LoginCommand(email, password);

    MemberLoginResult memberLoginResult = new MemberLoginResult(memberId, nickname, false, roles);

    RefreshTokenResult refreshTokenResult = new RefreshTokenResult(refreshToken, sessionId);

    when(memberLoginService.login(command)).thenReturn(memberLoginResult);
    when(refreshTokenService.create(memberId)).thenReturn(refreshTokenResult);
    when(jwtTokenProvider.createAccessToken(memberId, roles, sessionId)).thenReturn(accessToken);
    when(jwtTokenProvider.getAccessTokenExpirationSeconds()).thenReturn(expiresIn);

    // when
    LoginResult result = loginFacade.login(command);

    // then
    assertEquals(memberId, result.member().memberId());
    assertEquals(nickname, result.member().nickname());
    assertEquals(false, result.member().coupleConnected());
    assertEquals(roles, result.member().roles());

    assertEquals(accessToken, result.accessToken());
    assertEquals(refreshToken, result.refreshToken());
    assertEquals(expiresIn, result.expiresIn());

    verify(memberLoginService).login(command);
    verify(memberLoginService).validateActiveMemberForTokenIssuance(memberId);
    verify(refreshTokenService).create(memberId);
    verify(jwtTokenProvider).createAccessToken(memberId, roles, sessionId);
    verify(jwtTokenProvider).getAccessTokenExpirationSeconds();
  }

  @Test
  @DisplayName("탈퇴한 회원에게는 새로운 로그인 세션을 발급하지 않는다")
  void rejectsTokenIssuanceForInactiveMember() {
    // given
    String memberId = "member-1";

    MemberLoginResult result = new MemberLoginResult(memberId, "테스트", false, List.of("USER"));

    doThrow(new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND))
        .when(memberLoginService)
        .validateActiveMemberForTokenIssuance(memberId);

    // when
    BusinessException exception =
        assertThrows(BusinessException.class, () -> loginFacade.issueTokens(result));

    // then
    assertEquals(MemberErrorCode.MEMBER_NOT_FOUND, exception.getErrorCode());

    verifyNoInteractions(refreshTokenService, jwtTokenProvider);
  }

  @Test
  @DisplayName("존재하지 않는 회원에게는 로그인 세션을 발급하지 않는다")
  void rejectsTokenIssuanceForMissingMember() {
    // given
    String memberId = "missing-member";

    MemberLoginResult result = new MemberLoginResult(memberId, "테스트", false, List.of("USER"));

    doThrow(new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND))
        .when(memberLoginService)
        .validateActiveMemberForTokenIssuance(memberId);

    // when
    BusinessException exception =
        assertThrows(BusinessException.class, () -> loginFacade.issueTokens(result));

    // then
    assertEquals(MemberErrorCode.MEMBER_NOT_FOUND, exception.getErrorCode());

    verifyNoInteractions(refreshTokenService, jwtTokenProvider);
  }

  @Test
  @DisplayName("JWT 생성에 실패하면 새로 발급한 Redis 세션만 삭제한다")
  void cleansUpSessionWhenAccessTokenCreationFails() {
    // given
    MemberLoginResult member = new MemberLoginResult("member-1", "테스트", false, List.of("USER"));
    RefreshTokenResult refreshToken = new RefreshTokenResult("refresh-token", "session-1");
    JwtException failure = new JwtException("JWT 생성 실패");

    when(refreshTokenService.create(member.memberId())).thenReturn(refreshToken);
    when(jwtTokenProvider.createAccessToken(
            member.memberId(), member.roles(), refreshToken.sessionId()))
        .thenThrow(failure);

    // when
    JwtException exception =
        assertThrows(JwtException.class, () -> loginFacade.issueTokens(member));

    // then
    assertSame(failure, exception);
    verify(refreshTokenService).delete(refreshToken.token(), member.memberId());
    verify(refreshTokenService, never()).deleteAll(member.memberId());
  }

  @Test
  @DisplayName("토큰 발급 트랜잭션이 롤백되면 새로 발급한 세션만 삭제한다")
  void cleansUpSessionWhenTokenTransactionRollsBack() {
    // given
    MemberLoginResult member = new MemberLoginResult("member-1", "테스트", false, List.of("USER"));
    RefreshTokenResult refreshToken = new RefreshTokenResult("refresh-token", "session-1");

    when(refreshTokenService.create(member.memberId())).thenReturn(refreshToken);
    when(jwtTokenProvider.createAccessToken(
            member.memberId(), member.roles(), refreshToken.sessionId()))
        .thenReturn("access-token");

    TransactionSynchronizationManager.initSynchronization();

    try {
      // when
      loginFacade.issueTokens(member);
      for (TransactionSynchronization synchronization :
          TransactionSynchronizationManager.getSynchronizations()) {
        synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
      }

      // then
      verify(refreshTokenService).delete(refreshToken.token(), member.memberId());
      verify(refreshTokenService, never()).deleteAll(member.memberId());
    } finally {
      TransactionSynchronizationManager.clearSynchronization();
    }
  }

  @Test
  @DisplayName("토큰 발급 트랜잭션이 커밋되면 로그인 세션을 유지한다")
  void preservesSessionWhenTokenTransactionCommits() {
    // given
    MemberLoginResult member = new MemberLoginResult("member-1", "테스트", false, List.of("USER"));
    RefreshTokenResult refreshToken = new RefreshTokenResult("refresh-token", "session-1");

    when(refreshTokenService.create(member.memberId())).thenReturn(refreshToken);
    when(jwtTokenProvider.createAccessToken(
            member.memberId(), member.roles(), refreshToken.sessionId()))
        .thenReturn("access-token");

    TransactionSynchronizationManager.initSynchronization();

    try {
      // when
      loginFacade.issueTokens(member);
      for (TransactionSynchronization synchronization :
          TransactionSynchronizationManager.getSynchronizations()) {
        synchronization.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
      }

      // then
      verify(refreshTokenService, never()).delete(refreshToken.token(), member.memberId());
    } finally {
      TransactionSynchronizationManager.clearSynchronization();
    }
  }

  @Test
  @DisplayName("가입한 회원의 활성 상태를 잠근 다음 권한을 조회하고 토큰을 발급한다")
  void issuesTokensForMemberAfterActiveCheck() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "테스트");
    MemberLoginResult loginMember =
        new MemberLoginResult(member.getId(), member.getNickname(), false, List.of("USER"));
    RefreshTokenResult refreshToken = new RefreshTokenResult("refresh-token", "session-1");

    when(memberLoginService.createLoginResult(member)).thenReturn(loginMember);
    when(refreshTokenService.create(member.getId())).thenReturn(refreshToken);
    when(jwtTokenProvider.createAccessToken(
            member.getId(), loginMember.roles(), refreshToken.sessionId()))
        .thenReturn("access-token");

    // when
    LoginResult result = loginFacade.issueTokensForMember(member);

    // then
    assertEquals("access-token", result.accessToken());
    InOrder order = inOrder(memberLoginService, refreshTokenService);
    order.verify(memberLoginService).validateActiveMemberForTokenIssuance(member.getId());
    order.verify(memberLoginService).createLoginResult(member);
    order.verify(refreshTokenService).create(member.getId());
  }

  @Test
  @DisplayName("회원 권한을 확인할 수 없으면 로그인 세션을 생성하지 않는다")
  void rejectsTokenIssuanceForMemberWithoutRoles() {
    // given
    Member member = Member.createLocal("test@example.com", "encoded-password", "테스트");
    IllegalStateException failure = new IllegalStateException("회원 권한 정보가 없습니다.");

    when(memberLoginService.createLoginResult(member)).thenThrow(failure);

    // when
    IllegalStateException exception =
        assertThrows(IllegalStateException.class, () -> loginFacade.issueTokensForMember(member));

    // then
    assertSame(failure, exception);
    InOrder order = inOrder(memberLoginService);
    order.verify(memberLoginService).validateActiveMemberForTokenIssuance(member.getId());
    order.verify(memberLoginService).createLoginResult(member);
    verifyNoInteractions(refreshTokenService, jwtTokenProvider);
  }
}
