package com.todayit.member.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.todayit.common.auth.jwt.JwtTokenProvider;
import com.todayit.common.auth.token.RefreshTokenResult;
import com.todayit.common.auth.token.RefreshTokenService;
import com.todayit.common.auth.token.RefreshTokenSession;
import com.todayit.common.exception.BusinessException;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.repository.MemberRepository;
import com.todayit.member.service.model.TokenRefreshResult;
import io.jsonwebtoken.JwtException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Refresh Token 회전 및 Access Token 갱신 처리를 검증한다.
 *
 * <p>Refresh Token으로 회원과 로그인 세션을 조회하고 회원 활성 상태 및 권한을 확인한 뒤, Access Token 생성과 Refresh Token 회전 순서를
 * 테스트한다.
 */
@ExtendWith(MockitoExtension.class)
class TokenRefreshServiceTest {

  @Mock private RefreshTokenService refreshTokenService;

  @Mock private JwtTokenProvider jwtTokenProvider;

  @Mock private MemberRepository memberRepository;

  private TokenRefreshService tokenRefreshService;

  @BeforeEach
  void setUp() {
    tokenRefreshService =
        new TokenRefreshService(refreshTokenService, jwtTokenProvider, memberRepository);
  }

  @Test
  @DisplayName("유효한 Refresh Token이면 두 토큰을 갱신하고 기존 세션을 유지한다")
  void refreshesAccessTokenWithRotatedRefreshToken() {

    // given
    String oldRefreshToken = "old-refresh-token";
    String newRefreshToken = "new-refresh-token";
    String memberId = "member-1";
    String sessionId = "session-1";
    String newAccessToken = "new-access-token";

    List<String> roles = List.of("USER");
    long expiresIn = 1800L;

    // 기존 Refresh Token으로 회원 및 로그인 세션 조회
    RefreshTokenSession session = new RefreshTokenSession(memberId, sessionId);
    when(refreshTokenService.findSession(oldRefreshToken)).thenReturn(Optional.of(session));

    // 회원 존재 여부 및 활성 상태 확인
    when(memberRepository.findActiveStatusForUpdate(memberId)).thenReturn(Optional.of(true));

    // 회원 권한 조회
    when(memberRepository.findRoleNamesByMemberId(memberId)).thenReturn(roles);

    // 기존 세션 ID로 새로운 Access Token 생성
    when(jwtTokenProvider.createAccessToken(memberId, roles, sessionId)).thenReturn(newAccessToken);

    when(jwtTokenProvider.getAccessTokenExpirationSeconds()).thenReturn(expiresIn);

    // 세션 ID는 유지하고 Refresh Token만 변경
    when(refreshTokenService.rotate(oldRefreshToken, session))
        .thenReturn(Optional.of(new RefreshTokenResult(newRefreshToken, sessionId)));

    // when
    TokenRefreshResult result = tokenRefreshService.refresh(oldRefreshToken);

    // then
    assertEquals(newAccessToken, result.accessToken());
    assertEquals(newRefreshToken, result.refreshToken());
    assertNotEquals(oldRefreshToken, result.refreshToken());
    assertEquals(expiresIn, result.expiresIn());

    // Access Token 생성과 유효 시간 확인이 완료된 뒤 Refresh Token을 회전한다.
    InOrder order = inOrder(jwtTokenProvider, refreshTokenService);
    order.verify(jwtTokenProvider).createAccessToken(memberId, roles, sessionId);
    order.verify(jwtTokenProvider).getAccessTokenExpirationSeconds();
    order.verify(refreshTokenService).rotate(oldRefreshToken, session);
  }

  @Test
  @DisplayName("존재하지 않는 Refresh Token이면 갱신을 거부한다")
  void rejectsInvalidRefreshToken() {

    // given
    String refreshToken = "invalid-refresh-token";

    // Redis에 Refresh Token 정보가 없는 경우
    when(refreshTokenService.findSession(refreshToken)).thenReturn(Optional.empty());

    // when
    BusinessException exception =
        assertThrows(BusinessException.class, () -> tokenRefreshService.refresh(refreshToken));

    // then
    assertEquals(MemberErrorCode.REFRESH_TOKEN_INVALID, exception.getErrorCode());

    // 회원 조회 이후 처리는 실행하지 않음
    verifyNoInteractions(memberRepository, jwtTokenProvider);
  }

  @Test
  @DisplayName("비활성화된 회원은 토큰을 갱신할 수 없다")
  void rejectsInactiveMember() {

    // given
    String refreshToken = "refresh-token";
    String memberId = "member-1";

    when(refreshTokenService.findSession(refreshToken))
        .thenReturn(Optional.of(new RefreshTokenSession(memberId, "session-1")));

    when(memberRepository.findActiveStatusForUpdate(memberId)).thenReturn(Optional.of(false));

    // when
    BusinessException exception =
        assertThrows(BusinessException.class, () -> tokenRefreshService.refresh(refreshToken));

    // then
    assertEquals(MemberErrorCode.REFRESH_TOKEN_INVALID, exception.getErrorCode());

    // 비활성 회원의 Refresh Token은 회전하지 않음
    verify(refreshTokenService, never()).rotate(anyString(), any(RefreshTokenSession.class));

    verifyNoInteractions(jwtTokenProvider);
  }

  @Test
  @DisplayName("유효한 권한이 없는 회원은 토큰 갱신을 거부한다")
  void rejectsMemberWithoutRoles() {

    // given
    String refreshToken = "refresh-token";
    String memberId = "member-1";

    when(refreshTokenService.findSession(refreshToken))
        .thenReturn(Optional.of(new RefreshTokenSession(memberId, "session-1")));

    when(memberRepository.findActiveStatusForUpdate(memberId)).thenReturn(Optional.of(true));

    // 회원에게 유효한 권한이 없는 경우
    when(memberRepository.findRoleNamesByMemberId(memberId)).thenReturn(List.of());

    // when & then
    assertThrows(IllegalStateException.class, () -> tokenRefreshService.refresh(refreshToken));

    // 권한 검증에 실패했으므로 Refresh Token을 교체하지 않음
    verify(refreshTokenService, never()).rotate(anyString(), any(RefreshTokenSession.class));

    verifyNoInteractions(jwtTokenProvider);
  }

  @Test
  @DisplayName("Access Token 생성에 실패하면 기존 Refresh Token을 회전하지 않는다")
  void preservesRefreshTokenWhenAccessTokenCreationFails() {
    // given
    String refreshToken = "refresh-token";
    String memberId = "member-1";
    String sessionId = "session-1";
    List<String> roles = List.of("USER");
    JwtException failure = new JwtException("Access Token 생성 실패");

    when(refreshTokenService.findSession(refreshToken))
        .thenReturn(Optional.of(new RefreshTokenSession(memberId, sessionId)));
    when(memberRepository.findActiveStatusForUpdate(memberId)).thenReturn(Optional.of(true));
    when(memberRepository.findRoleNamesByMemberId(memberId)).thenReturn(roles);
    when(jwtTokenProvider.createAccessToken(memberId, roles, sessionId)).thenThrow(failure);

    // when
    JwtException exception =
        assertThrows(JwtException.class, () -> tokenRefreshService.refresh(refreshToken));

    // then
    assertSame(failure, exception);
    verify(refreshTokenService, never()).rotate(anyString(), any(RefreshTokenSession.class));
  }

  @Test
  @DisplayName("Access Token 유효 시간 확인에 실패하면 기존 Refresh Token을 회전하지 않는다")
  void preservesRefreshTokenWhenExpirationLookupFails() {
    // given
    String refreshToken = "refresh-token";
    String memberId = "member-1";
    String sessionId = "session-1";
    List<String> roles = List.of("USER");
    IllegalStateException failure = new IllegalStateException("Access Token 유효 시간 확인 실패");

    when(refreshTokenService.findSession(refreshToken))
        .thenReturn(Optional.of(new RefreshTokenSession(memberId, sessionId)));
    when(memberRepository.findActiveStatusForUpdate(memberId)).thenReturn(Optional.of(true));
    when(memberRepository.findRoleNamesByMemberId(memberId)).thenReturn(roles);
    when(jwtTokenProvider.createAccessToken(memberId, roles, sessionId))
        .thenReturn("new-access-token");
    when(jwtTokenProvider.getAccessTokenExpirationSeconds()).thenThrow(failure);

    // when
    IllegalStateException exception =
        assertThrows(IllegalStateException.class, () -> tokenRefreshService.refresh(refreshToken));

    // then
    assertSame(failure, exception);
    verify(refreshTokenService, never()).rotate(anyString(), any(RefreshTokenSession.class));
  }

  @Test
  @DisplayName("동시 갱신으로 기존 토큰이 무효화되면 재발급을 거부한다")
  void rejectsConcurrentTokenRotation() {

    // given
    String oldRefreshToken = "old-refresh-token";
    String memberId = "member-1";
    String sessionId = "session-1";
    List<String> roles = List.of("USER");

    RefreshTokenSession session = new RefreshTokenSession(memberId, sessionId);
    when(refreshTokenService.findSession(oldRefreshToken)).thenReturn(Optional.of(session));

    when(memberRepository.findActiveStatusForUpdate(memberId)).thenReturn(Optional.of(true));

    when(memberRepository.findRoleNamesByMemberId(memberId)).thenReturn(roles);

    when(jwtTokenProvider.createAccessToken(memberId, roles, sessionId))
        .thenReturn("new-access-token");

    // 다른 요청에서 이미 토큰을 회전한 상황
    when(refreshTokenService.rotate(oldRefreshToken, session)).thenReturn(Optional.empty());

    // when
    BusinessException exception =
        assertThrows(BusinessException.class, () -> tokenRefreshService.refresh(oldRefreshToken));

    // then
    assertEquals(MemberErrorCode.REFRESH_TOKEN_INVALID, exception.getErrorCode());

    // Access Token을 생성했더라도 회전 실패 시 토큰을 반환하지 않는다.
    InOrder order = inOrder(jwtTokenProvider, refreshTokenService);
    order.verify(jwtTokenProvider).createAccessToken(memberId, roles, sessionId);
    order.verify(jwtTokenProvider).getAccessTokenExpirationSeconds();
    order.verify(refreshTokenService).rotate(oldRefreshToken, session);
  }

  @Test
  @DisplayName("존재하지 않는 회원은 토큰을 갱신할 수 없다")
  void rejectsMissingMember() {
    // given
    String refreshToken = "refresh-token";
    String memberId = "missing-member";
    when(refreshTokenService.findSession(refreshToken))
        .thenReturn(Optional.of(new RefreshTokenSession(memberId, "session-1")));
    when(memberRepository.findActiveStatusForUpdate(memberId)).thenReturn(Optional.empty());

    // when
    BusinessException exception =
        assertThrows(BusinessException.class, () -> tokenRefreshService.refresh(refreshToken));

    // then
    assertEquals(MemberErrorCode.REFRESH_TOKEN_INVALID, exception.getErrorCode());
    verify(refreshTokenService, never()).rotate(anyString(), any(RefreshTokenSession.class));
    verifyNoInteractions(jwtTokenProvider);
  }
}
