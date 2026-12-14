package com.todayit.member.service;

import com.todayit.common.auth.jwt.JwtTokenProvider;
import com.todayit.common.auth.token.RefreshTokenResult;
import com.todayit.common.auth.token.RefreshTokenService;
import com.todayit.common.exception.BusinessException;
import com.todayit.member.entity.Member;
import com.todayit.member.exception.LoginFailedException;
import com.todayit.member.exception.LoginLockedException;
import com.todayit.member.service.command.LoginCommand;
import com.todayit.member.service.model.LoginResult;
import com.todayit.member.service.model.MemberLoginResult;
import io.jsonwebtoken.JwtException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 회원 인증과 Access Token 발급을 연결한다. */
@Service
public class LoginFacade {
  private static final Logger LOG = LoggerFactory.getLogger(LoginFacade.class);

  private final MemberLoginService memberLoginService;
  private final JwtTokenProvider jwtTokenProvider;
  private final RefreshTokenService refreshTokenService;

  /**
   * 회원 인증과 토큰 발급에 필요한 서비스를 주입받는다.
   *
   * @param memberLoginService 회원 로그인 인증 서비스
   * @param jwtTokenProvider Access Token 발급기
   * @param refreshTokenService 로그인 세션 관리 서비스
   */
  public LoginFacade(
      MemberLoginService memberLoginService,
      JwtTokenProvider jwtTokenProvider,
      RefreshTokenService refreshTokenService) {
    this.memberLoginService = memberLoginService;
    this.jwtTokenProvider = jwtTokenProvider;
    this.refreshTokenService = refreshTokenService;
  }

  /**
   * LOCAL 회원의 이메일과 비밀번호를 검증하고 로그인 토큰을 발급한다.
   *
   * <p>회원 인증과 토큰 발급 전 활성 상태 확인을 동일한 DB 트랜잭션에서 처리한다. 회원 행 잠금을 토큰 발급까지 유지하여 이미 탈퇴한 회원의 세션 발급을 방지한다.
   *
   * @param command 로그인할 이메일과 비밀번호
   * @return 회원 정보와 Access Token·Refresh Token
   * @throws LoginFailedException 이메일 또는 비밀번호가 올바르지 않은 경우
   * @throws LoginLockedException 로그인 실패 횟수가 5회 이상인 경우
   * @throws BusinessException 인증 이후 회원이 탈퇴 상태로 변경된 경우
   * @throws IllegalStateException 인증된 회원에게 유효한 권한이 없는 경우
   * @throws DataAccessException 회원 정보 조회, 로그인 실패 횟수 관리 또는 Redis 세션 생성에 실패한 경우
   * @throws JwtException Access Token 생성에 실패한 경우
   */
  @Transactional
  public LoginResult login(LoginCommand command) {
    MemberLoginResult member = memberLoginService.login(command);

    return issueTokens(member);
  }

  /**
   * 인증된 회원의 활성 상태를 잠근 상태에서 다시 확인하고 로그인 토큰을 발급한다.
   *
   * @param member 인증이 완료된 회원 정보
   * @return 발급된 토큰과 회원 정보
   * @throws BusinessException 회원이 없거나 비활성화된 경우
   * @throws DataAccessException Redis 세션 생성 또는 회원 상태 조회에 실패한 경우
   * @throws JwtException Access Token 생성에 실패한 경우
   */
  @Transactional
  public LoginResult issueTokens(MemberLoginResult member) {
    // 탈퇴 처리와 동일한 회원 행을 잠그고 최신 활성 상태를 확인한다.
    memberLoginService.validateActiveMemberForTokenIssuance(member.memberId());
    return issueTokensAfterValidation(member);
  }

  /**
   * 인증 또는 회원가입이 완료된 회원의 권한을 잠금 상태에서 조회하고 토큰을 발급한다.
   *
   * @param member 인증 또는 회원가입이 완료된 회원
   * @return 로그인 토큰과 회원 정보
   * @throws BusinessException 회원이 존재하지 않거나 비활성 상태인 경우
   * @throws IllegalStateException 회원에게 유효한 권한이 없는 경우
   * @throws DataAccessException 회원 권한 조회 또는 Redis 세션 생성에 실패한 경우
   * @throws JwtException Access Token 생성에 실패한 경우
   */
  @Transactional
  public LoginResult issueTokensForMember(Member member) {
    memberLoginService.validateActiveMemberForTokenIssuance(member.getId());
    return issueTokensAfterValidation(memberLoginService.createLoginResult(member));
  }

  /**
   * 활성 상태 검증이 완료된 회원에게 로그인 세션과 토큰을 발급한다.
   *
   * <p>호출자의 트랜잭션에서 회원 행 잠금이 유지되어야 한다. Refresh Token 생성 이후 토큰 발급 또는 트랜잭션 완료에 실패하면 해당 요청에서 생성한 세션만
   * 정리한다.
   *
   * @param member 인증 및 활성 상태 검증이 완료된 회원 정보
   * @return 발급된 토큰과 회원 정보
   * @throws DataAccessException Redis 세션 생성에 실패한 경우
   * @throws JwtException Access Token 생성에 실패한 경우
   */
  private LoginResult issueTokensAfterValidation(MemberLoginResult member) {
    RefreshTokenResult refreshToken = refreshTokenService.create(member.memberId());

    try {
      String accessToken =
          jwtTokenProvider.createAccessToken(
              member.memberId(), member.roles(), refreshToken.sessionId());

      long expiresIn = jwtTokenProvider.getAccessTokenExpirationSeconds();

      LoginResult result = new LoginResult(member, accessToken, refreshToken.token(), expiresIn);

      // 메서드 반환 후 트랜잭션이 롤백되더라도 발급한 세션만 정리한다.
      if (TransactionSynchronizationManager.isSynchronizationActive()) {
        TransactionSynchronizationManager.registerSynchronization(
            new LoginSessionCleanupService(refreshToken, member.memberId()));
      }

      return result;
    } catch (RuntimeException exception) {
      // Refresh Token 생성 이후의 실패는 새 세션만 정리하고 원래 예외를 전파한다.
      cleanupIssuedSession(refreshToken, member.memberId());
      throw exception;
    }
  }

  /**
   * 발급을 완료하지 못한 로그인 세션을 정리한다.
   *
   * <p>다른 기기의 정상 세션은 유지한다. Redis 정리 실패는 원래 발급 실패를 가리지 않도록 기록한다.
   *
   * @param refreshToken 이번 요청에서 생성한 Refresh Token 및 세션 정보
   * @param memberId 세션 소유 회원 식별자
   */
  private void cleanupIssuedSession(RefreshTokenResult refreshToken, String memberId) {
    try {
      refreshTokenService.delete(refreshToken.token(), memberId);
    } catch (RuntimeException exception) {
      LOG.error(
          "로그인 세션 보상 삭제 실패: memberId={}, error={}, cause={}",
          memberId,
          exception.getClass().getSimpleName(),
          NestedExceptionUtils.getMostSpecificCause(exception).getClass().getSimpleName());
    }
  }

  /** 로그인 토큰 발급 트랜잭션이 커밋되지 않은 경우 생성한 세션을 정리한다. */
  private final class LoginSessionCleanupService implements TransactionSynchronization {

    private final RefreshTokenResult refreshToken;
    private final String memberId;

    /**
     * 정리할 세션과 소유 회원 정보를 보관한다.
     *
     * @param refreshToken 이번 요청에서 생성한 Refresh Token 및 세션 정보
     * @param memberId 세션 소유 회원 식별자
     */
    private LoginSessionCleanupService(RefreshTokenResult refreshToken, String memberId) {
      this.refreshToken = refreshToken;
      this.memberId = memberId;
    }

    /**
     * 롤백되거나 커밋 결과를 확인할 수 없는 경우 세션을 정리한다.
     *
     * @param status 트랜잭션 완료 상태
     */
    @Override
    public void afterCompletion(int status) {
      if (status != STATUS_COMMITTED) {
        cleanupIssuedSession(refreshToken, memberId);
      }
    }
  }
}
