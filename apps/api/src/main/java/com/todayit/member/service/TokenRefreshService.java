package com.todayit.member.service;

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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Refresh Token으로 Access Token을 갱신한다. */
@Service
public class TokenRefreshService {

  private static final Logger LOG = LoggerFactory.getLogger(TokenRefreshService.class);

  private final RefreshTokenService refreshTokenService;
  private final JwtTokenProvider jwtTokenProvider;
  private final MemberRepository memberRepository;

  /**
   * 토큰 갱신에 필요한 서비스를 받는다.
   *
   * @param refreshTokenService Refresh Token 검증 및 회전 Service
   * @param jwtTokenProvider Access Token 발급기
   * @param memberRepository 회원 Repository
   */
  public TokenRefreshService(
      RefreshTokenService refreshTokenService,
      JwtTokenProvider jwtTokenProvider,
      MemberRepository memberRepository) {
    this.refreshTokenService = refreshTokenService;
    this.jwtTokenProvider = jwtTokenProvider;
    this.memberRepository = memberRepository;
  }

  /**
   * 유효한 Refresh Token을 새로운 Access Token과 Refresh Token으로 갱신한다.
   *
   * <p>회원 행을 잠근 상태에서 활성 여부와 권한을 확인하고 토큰을 회전하여 회원 탈퇴와 동시에 진행되는 경우에도 인증 정보의 일관성을 유지한다.
   *
   * <p>기존 세션 ID로 Access Token을 먼저 생성하고, 성공한 경우에만 Refresh Token을 회전한다. 회전 실패 시 생성한 Access Token을
   * 반환하지 않는다.
   *
   * @param refreshToken 클라이언트가 전달한 기존 Refresh Token
   * @return 새 Access Token, 새 Refresh Token 및 Access Token 유효 시간
   * @throws BusinessException Refresh Token이 유효하지 않거나 회원이 비활성 상태인 경우
   * @throws IllegalStateException 회원에게 유효한 권한이 없는 경우
   * @throws JwtException Access Token 생성에 실패한 경우
   */
  @Transactional
  public TokenRefreshResult refresh(String refreshToken) {
    // Refresh Token으로 로그인한 회원 및 세션 식별자 조회
    RefreshTokenSession session =
        refreshTokenService
            .findSession(refreshToken)
            .orElseThrow(
                () -> {
                  LOG.debug("토큰 갱신 거부: reason=invalidRefreshToken");
                  return new BusinessException(MemberErrorCode.REFRESH_TOKEN_INVALID);
                });

    String memberId = session.memberId();

    // 회원 탈퇴와 동일한 회원 행을 잠그고 최신 활성 상태를 확인한다.
    boolean active = memberRepository.findActiveStatusForUpdate(memberId).orElse(false);

    if (!active) {
      LOG.debug("토큰 갱신 거부: reason=inactiveOrMissingMember");
      throw new BusinessException(MemberErrorCode.REFRESH_TOKEN_INVALID);
    }

    // 회원에게 부여된 권한 목록 조회
    List<String> roles = memberRepository.findRoleNamesByMemberId(memberId);

    if (roles.isEmpty()) {
      LOG.error("토큰 갱신에 필요한 회원 권한이 없습니다. memberId={}", memberId);
      throw new IllegalStateException("회원 권한 정보가 없습니다.");
    }

    // JWT 생성에 실패해도 기존 Refresh Token을 사용할 수 있도록 먼저 생성한다.
    String accessToken = jwtTokenProvider.createAccessToken(memberId, roles, session.sessionId());

    long expiresIn = jwtTokenProvider.getAccessTokenExpirationSeconds();

    // 기존 토큰을 다시 검증하고 새 Refresh Token으로 원자적으로 교체한다.
    RefreshTokenResult rotatedToken =
        refreshTokenService
            .rotate(refreshToken, session)
            .orElseThrow(
                () -> {
                  LOG.debug("토큰 갱신 거부: reason=rotationRejected");
                  return new BusinessException(MemberErrorCode.REFRESH_TOKEN_INVALID);
                });

    return new TokenRefreshResult(accessToken, rotatedToken.token(), expiresIn);
  }
}
