package com.todayit.member.service;

import com.todayit.common.exception.BusinessException;
import com.todayit.member.exception.LoginFailedException;
import com.todayit.member.exception.LoginLockedException;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.service.command.LoginCommand;
import com.todayit.member.service.model.LoginResult;
import com.todayit.member.util.EmailNormalizer;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 동일 이메일의 동시 로그인 요청을 제한한다. */
@Service
public class LoginRequestService {

  private static final Logger LOG = LoggerFactory.getLogger(LoginRequestService.class);

  private static final String KEY_PREFIX = "auth:login:in-progress:";
  private static final Duration REQUEST_TTL = Duration.ofMinutes(5);

  /**
   * 현재 요청이 소유한 로그인 처리 상태만 삭제한다.
   *
   * <p>기존 요청의 선점 상태가 만료된 이후 다른 요청이 선점한 경우 새로운 요청의 상태를 삭제하지 않는다.
   */
  private static final RedisScript<Long> RELEASE_SCRIPT =
      RedisScript.of(
          """
                    if redis.call('GET', KEYS[1]) == ARGV[1] then
                      return redis.call('DEL', KEYS[1])
                    end

                    return 0
                    """,
          Long.class);

  private final StringRedisTemplate redisTemplate;
  private final LoginFacade loginFacade;

  /**
   * 동시 로그인 요청 제한 및 로그인 처리에 필요한 객체를 주입받는다.
   *
   * @param redisTemplate 문자열 기반 Redis 접근 객체
   * @param loginFacade 로그인 인증 및 토큰 발급 Facade
   */
  public LoginRequestService(StringRedisTemplate redisTemplate, LoginFacade loginFacade) {
    this.redisTemplate = redisTemplate;
    this.loginFacade = loginFacade;
  }

  /**
   * 동일 이메일의 동시 로그인 요청을 제한한 뒤 로그인 토큰을 발급한다.
   *
   * <p>DB 트랜잭션 진입 전에 로그인 처리 상태를 선점하여 동일 계정의 요청이 회원 행 잠금을 기다리며 DB 연결을 점유하는 상황을 완화한다.
   *
   * <p>로그인 트랜잭션 종료 후 선점 상태를 해제하며, 서버 비정상 종료 등으로 해제하지 못한 상태는 TTL에 따라 만료된다.
   *
   * @param command 로그인할 이메일과 비밀번호
   * @return 회원 정보와 Access Token·Refresh Token
   * @throws LoginFailedException 이메일 또는 비밀번호가 올바르지 않은 경우
   * @throws LoginLockedException 로그인 실패 횟수가 5회 이상인 경우
   * @throws BusinessException 동일 이메일의 로그인 요청이 진행 중이거나 인증 이후 회원이 비활성화된 경우
   * @throws IllegalStateException 로그인 요청 선점 결과를 확인할 수 없거나 회원 권한 정보가 없는 경우
   * @throws IllegalTransactionStateException 이미 DB 트랜잭션이 시작된 상태에서 호출한 경우
   */
  @Transactional(propagation = Propagation.NEVER)
  public LoginResult login(LoginCommand command) {
    String email = EmailNormalizer.normalize(command.email());
    String key = KEY_PREFIX + email;
    String requestId = UUID.randomUUID().toString();

    Boolean acquired = redisTemplate.opsForValue().setIfAbsent(key, requestId, REQUEST_TTL);

    if (acquired == null) {
      LOG.error("로그인 요청 선점 결과를 확인할 수 없습니다.");
      throw new IllegalStateException("로그인 요청 처리 상태를 확인할 수 없습니다.");
    }

    if (!acquired) {
      LOG.debug("동시 로그인 요청 거부: code={}", MemberErrorCode.LOGIN_IN_PROGRESS.code());
      throw new BusinessException(MemberErrorCode.LOGIN_IN_PROGRESS);
    }

    try {
      return loginFacade.login(command);
    } finally {
      release(key, requestId);
    }
  }

  private void release(String key, String requestId) {
    try {
      Long released = redisTemplate.execute(RELEASE_SCRIPT, List.of(key), requestId);

      if (released == null) {
        LOG.warn("로그인 요청 처리 상태 해제 결과를 확인할 수 없습니다.");
      }

    } catch (RuntimeException exception) {
      // 선점 해제 실패가 이미 완료된 로그인 결과에 영향을 주지 않도록 한다.
      // 해제하지 못한 상태는 TTL에 따라 만료된다.
      LOG.error(
          "로그인 요청 처리 상태 해제 실패: error={}, cause={}",
          exception.getClass().getSimpleName(),
          NestedExceptionUtils.getMostSpecificCause(exception).getClass().getSimpleName());
    }
  }
}
