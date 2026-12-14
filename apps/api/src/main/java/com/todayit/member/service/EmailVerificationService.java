package com.todayit.member.service;

import com.todayit.common.exception.BusinessException;
import com.todayit.member.client.external.ResendEmailClient;
import com.todayit.member.entity.EmailVerificationPurpose;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.EmailVerificationCodeExpiredException;
import com.todayit.member.exception.EmailVerificationResendTooSoonException;
import com.todayit.member.exception.InvalidEmailVerificationCodeException;
import com.todayit.member.exception.InvalidEmailVerificationTokenException;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.service.model.EmailVerificationConfirmResult;
import com.todayit.member.util.EmailNormalizer;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

/** 이메일 인증번호와 목적별 인증 완료 토큰의 발급·검증·무효화를 관리한다. */
@Service
public class EmailVerificationService {

  private static final Logger LOG = LoggerFactory.getLogger(EmailVerificationService.class);

  // 실제 인증번호를 저장하는 Redis Key prefix
  private static final String CODE_KEY_PREFIX = "auth:email-verification:code:";
  // 인증번호 재발송 제한을 저장하는 Redis Key prefix
  private static final String RESEND_KEY_PREFIX = "auth:email-verification:resend:";
  // 인증번호 입력 실패 횟수를 저장하는 Redis Key prefix
  private static final String ATTEMPT_KEY_PREFIX = "auth:email-verification:attempt:";
  // 이메일 인증 완료 토큰을 저장하는 Redis Key prefix
  private static final String TOKEN_KEY_PREFIX = "auth:email-verification:token:";
  private static final String SEND_COUNT_KEY_PREFIX = "auth:email-verification:send-count:";
  private static final String SEND_BLOCK_KEY_PREFIX = "auth:email-verification:send-block:";
  // 회원별 최신 비밀번호 재설정 토큰을 가리키는 Redis Key prefix
  private static final String RESET_TOKEN_KEY_PREFIX = "auth:email-verification:reset-token:";
  // 기존 이메일 기반 재설정 토큰과 회원 ID 기반 토큰을 구분
  private static final String PASSWORD_RESET_MEMBER_PREFIX = "PASSWORD_RESET_MEMBER:";
  // 이메일 인증번호 발급 작업 중복 실행 방지
  private static final String PENDING_KEY_PREFIX = "auth:email-verification:pending:";
  // 이메일 제공자 호출 중 서버가 중단되더라도 발급 상태가 영구히 남지 않도록 제한
  private static final Duration PENDING_ISSUE_TTL = Duration.ofMinutes(2);

  /**
   * 인증메일 발송 제한을 원자적으로 검사한다.
   *
   * <p>KEYS[1]: 10분 발송 횟수 KEYS[2]: 30분 발송 차단 KEYS[3]: 1분 재발송 제한
   *
   * <p>ARGV[1]: 집계 시간(ms) ARGV[2]: 최대 발송 횟수 ARGV[3]: 차단 시간(ms) ARGV[4]: 재발송 제한 시간(ms) ARGV[5]: 1분
   * 제한 검사 여부(1: 검사, 0: 생략)
   *
   * <p>-1: 30분 제한, -2: 1분 제한 양수: 허용된 발송 횟수
   */
  private static final RedisScript<Long> SEND_LIMIT_SCRIPT =
      RedisScript.of(
          """
                  -- 30분 발송 제한을 가장 먼저 확인
                  if redis.call('EXISTS', KEYS[2]) == 1 then
                    return -1
                  end

                  -- 일반 재발송일 때만 1분 제한 확인
                  if ARGV[5] == '1'
                      and redis.call('EXISTS', KEYS[3]) == 1 then
                    return -2
                  end

                  -- 발송 시도 횟수 증가
                  local count = redis.call('INCR', KEYS[1])

                  -- 첫 시도에서만 10분 집계 시간 설정
                  if count == 1 then
                    redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[1]))
                  end

                  -- 5회 한도 도달 시 30분 제한 시작
                  if count >= tonumber(ARGV[2]) then
                    redis.call('SET', KEYS[2], '1', 'PX', tonumber(ARGV[3]))
                  end

                  -- 재발송 제한은 발급 요청 식별자와 분리하여 관리
                  redis.call('SET', KEYS[3], '1', 'PX', tonumber(ARGV[4]))

                  return count
                  """,
          Long.class);

  /**
   * 발송 성공 후 인증번호를 원자적으로 활성화한다.
   *
   * <p>1분 재발송 제한과 무관하게 발급 진행 중 요청 식별자를 검증한다.
   *
   * <p>KEYS[1]: 인증번호 Key KEYS[2]: 입력 실패 횟수 Key KEYS[3]: 발급 진행 중 Key
   *
   * <p>ARGV[1]: 새 인증번호 ARGV[2]: 인증번호 유효시간(ms) ARGV[3]: 발급 요청 식별자
   *
   * <p>반환값: 1(성공), 0(유효하지 않은 발급 요청)
   */
  private static final RedisScript<Long> ACTIVATE_SENT_CODE_SCRIPT =
      RedisScript.of(
          """
                  if redis.call('GET', KEYS[3]) ~= ARGV[3] then
                    return 0
                  end

                  redis.call('SET', KEYS[1], ARGV[1], 'PX', tonumber(ARGV[2]))
                  redis.call('DEL', KEYS[2], KEYS[3])

                  return 1
                  """,
          Long.class);

  /**
   * 이메일 발송 실패 시 해당 요청의 발급 상태와 재발송 제한을 정리한다.
   *
   * <p>KEYS[1]: 발급 진행 중 Key KEYS[2]: 재발송 제한 Key
   *
   * <p>ARGV[1]: 발급 요청 식별자
   *
   * <p>다른 요청의 발급 상태는 변경하지 않는다.
   */
  private static final RedisScript<Long> RELEASE_RESEND_SCRIPT =
      RedisScript.of(
          """
                  if redis.call('GET', KEYS[1]) ~= ARGV[1] then
                    return 0
                  end

                  redis.call('DEL', KEYS[1], KEYS[2])
                  return 1
                  """,
          Long.class);

  /**
   * 발급 처리 종료 시 현재 요청의 진행 상태만 해제한다.
   *
   * <p>KEYS[1]: 발급 진행 중 Key ARGV[1]: 발급 요청 식별자
   */
  private static final RedisScript<Long> RELEASE_PENDING_SCRIPT =
      RedisScript.of(
          """
                  if redis.call('GET', KEYS[1]) == ARGV[1] then
                    return redis.call('DEL', KEYS[1])
                  end

                  return 0
                  """,
          Long.class);

  /**
   * 인증번호 검증, 입력 실패 횟수 변경 및 자동 재발급 선점을 원자적으로 처리한다.
   *
   * <p>비밀번호 재설정에서는 발급 당시 회원 식별자를 검증하고, 인증번호 소비와 최신 재설정 토큰 발급을 함께 처리한다.
   *
   * <p>KEYS[1]: 인증번호 Key KEYS[2]: 입력 실패 횟수 Key KEYS[3]: 재발송 제한 Key KEYS[4]: 발급 진행 중 Key KEYS[5]:
   * 회원별 최신 재설정 토큰 Key (PASSWORD_RESET 전용) KEYS[6]: 새 재설정 토큰 정보 Key (PASSWORD_RESET 전용)
   *
   * <p>ARGV[1]: 제출한 인증번호 ARGV[2]: 최대 입력 실패 횟수 ARGV[3]: 가입 인증 세대 또는 재설정 대상 회원 식별자 접두사 ARGV[4]: 자동
   * 재발급 요청 식별자 ARGV[5]: 발급 진행 상태 유효시간(ms) ARGV[6]: 검증 요청에서 조회한 기존 인증번호 저장값 ARGV[7]: 토큰 정보 Key 접두사
   * (PASSWORD_RESET 전용) ARGV[8]: 재설정 토큰 저장값 (PASSWORD_RESET 전용) ARGV[9]: 토큰 유효시간(ms)
   * (PASSWORD_RESET 전용) ARGV[10]: 새 재설정 토큰 (PASSWORD_RESET 전용)
   *
   * <p>반환값: -1: 인증 성공 -2: 인증번호 없음, 만료, 교체 또는 인증 대상 불일치 -3: 기존 번호 무효화 및 자동 재발급 선점 성공 -4: 기존 번호 무효화,
   * 다른 발급 요청 진행 중 양수: 현재 입력 실패 횟수
   */
  private static final RedisScript<Long> VERIFY_CODE_SCRIPT =
      RedisScript.of(
          """
                          local currentCode = redis.call('GET', KEYS[1])

                          if not currentCode then
                            return -2
                          end

                          -- 인증번호 조회 이후 다른 요청이 새 번호로 교체한 경우 검증하지 않음
                          if currentCode ~= ARGV[6] then
                            return -2
                          end

                          -- 인증번호 발급 당시의 인증정보가 다르면 기존 번호와 실패 기록을 변경하지 않음
                          if ARGV[3] ~= ''
                              and string.sub(currentCode, 1, string.len(ARGV[3])) ~= ARGV[3] then
                            return -2
                          end

                          -- 올바른 인증번호는 한 번만 소비
                          if currentCode == ARGV[3] .. ARGV[1] then
                            -- 비밀번호 재설정은 인증번호 검증과 토큰 발급을 함께 처리
                            if #KEYS == 6 then
                              local previous = redis.call('GET', KEYS[5])

                              if previous then
                                redis.call('DEL', ARGV[7] .. previous)
                              end

                              redis.call('SET', KEYS[6], ARGV[8], 'PX', ARGV[9])
                              redis.call('SET', KEYS[5], ARGV[10], 'PX', ARGV[9])
                            end

                            redis.call('DEL', KEYS[1], KEYS[2], KEYS[3], KEYS[4])
                            return -1
                          end

                          local remainingTtl = redis.call('PTTL', KEYS[1])
                          local failureCount = redis.call('INCR', KEYS[2])

                          if failureCount == 1 then
                            redis.call('PEXPIRE', KEYS[2], remainingTtl)
                          end

                          if failureCount >= tonumber(ARGV[2]) then
                            -- 최대 실패 횟수에 도달한 인증번호는 즉시 무효화
                            redis.call('DEL', KEYS[1], KEYS[2])

                            -- 기존 번호 무효화와 자동 재발급 선점을 함께 처리
                            local reserved = redis.call(
                                'SET', KEYS[4], ARGV[4],
                                'NX', 'PX', tonumber(ARGV[5]))

                            if not reserved then
                              return -4
                            end

                            return -3
                          end

                          return failureCount
                          """,
          Long.class);

  /**
   * 비밀번호 재설정 토큰의 인증 목적과 최신 발급 여부를 검증하고 토큰을 원자적으로 소비한다.
   *
   * <p>KEYS[1]: 회원별 최신 재설정 토큰 Key KEYS[2]: 재설정 토큰 정보 Key
   *
   * <p>ARGV[1]: 사용자가 제출한 재설정 토큰 ARGV[2]: 예상 인증 목적과 회원 식별자
   *
   * <p>반환값: 1(소비 성공), 0(유효하지 않은 토큰)
   */
  private static final RedisScript<Long> CONSUME_RESET_TOKEN_SCRIPT =
      RedisScript.of(
          """
                  if redis.call('GET', KEYS[1]) ~= ARGV[1] then
                    return 0
                  end

                  if redis.call('GET', KEYS[2]) ~= ARGV[2] then
                    return 0
                  end

                  redis.call('DEL', KEYS[1], KEYS[2])
                  return 1
                  """,
          Long.class);

  /**
   * 탈퇴 회원의 비밀번호 재설정 인증정보를 원자적으로 제거한다.
   *
   * <p>이메일 발송 횟수와 재발송 제한은 탈퇴 및 재가입을 통한 우회를 방지하기 위해 유지한다.
   *
   * <p>KEYS[1]: 회원별 최신 재설정 토큰 Key KEYS[2]: 인증번호 Key KEYS[3]: 입력 실패 횟수 Key KEYS[4]: 발급 진행 중 Key
   *
   * <p>ARGV[1]: 인증 완료 토큰 Key 접두사
   *
   * <p>반환값: 1(정리 완료)
   */
  private static final RedisScript<Long> CLEAR_PASSWORD_RESET_SCRIPT =
      RedisScript.of(
          """
                  local resetToken = redis.call('GET', KEYS[1])

                  if resetToken then
                    redis.call('DEL', ARGV[1] .. resetToken)
                  end

                  redis.call('DEL', KEYS[1], KEYS[2], KEYS[3], KEYS[4])

                  return 1
                  """,
          Long.class);

  private final StringRedisTemplate redisTemplate;
  private final SecureRandom secureRandom = new SecureRandom();
  private final ResendEmailClient resendEmailClient;
  private final Duration codeTtl;
  private final Duration resendCooldown;
  private final long maxFailureCount;
  private final Duration verificationTokenTtl;
  private final Duration sendWindow;
  private final int maxSendCount;
  private final Duration sendBlockDuration;
  private final SignupProofService signupProofService;

  /**
   * 이메일 인증 상태 저장소, 이메일 발송 Client와 인증 정책 설정값을 받는다.
   *
   * @param redisTemplate 문자열 기반 Redis 접근 객체
   * @param resendEmailClient Resend 이메일 발송 Client
   * @param signupProofService 가입 인증 세대 관리 서비스
   * @param codeTtl 인증번호 유효 시간
   * @param resendCooldown 인증번호 재발송 대기 시간
   * @param maxFailureCount 인증번호 입력 최대 실패 횟수
   * @param verificationTokenTtl 이메일 인증 완료 토큰 유효 시간
   * @param sendWindow 이메일 발송 횟수 집계 시간
   * @param maxSendCount 집계 시간 내 최대 이메일 발송 횟수
   * @param sendBlockDuration 발송 한도 초과 시 차단 시간
   */
  public EmailVerificationService(
      StringRedisTemplate redisTemplate,
      ResendEmailClient resendEmailClient,
      SignupProofService signupProofService,
      @Value("${todayit.email.verification.code-ttl}") Duration codeTtl,
      @Value("${todayit.email.verification.resend-cooldown}") Duration resendCooldown,
      @Value("${todayit.email.verification.max-failure-count}") long maxFailureCount,
      @Value("${todayit.email.verification.verification-token-ttl}") Duration verificationTokenTtl,
      @Value("${todayit.email.verification.send-window}") Duration sendWindow,
      @Value("${todayit.email.verification.max-send-count}") int maxSendCount,
      @Value("${todayit.email.verification.send-block-duration}") Duration sendBlockDuration) {

    this.redisTemplate = redisTemplate;
    this.resendEmailClient = resendEmailClient;
    this.signupProofService = signupProofService;
    this.codeTtl = codeTtl;
    this.resendCooldown = resendCooldown;
    this.maxFailureCount = maxFailureCount;
    this.verificationTokenTtl = verificationTokenTtl;
    this.sendWindow = sendWindow;
    this.maxSendCount = maxSendCount;
    this.sendBlockDuration = sendBlockDuration;
  }

  /**
   * 회원가입에 필요한 이메일 인증번호를 생성하고 발송한다.
   *
   * @param email 인증할 이메일
   * @param purpose 이메일 인증 목적
   * @return 생성된 6자리 인증번호
   * @throws IllegalArgumentException 회원 식별자 없이 비밀번호 재설정을 요청한 경우
   * @throws EmailVerificationResendTooSoonException 발급 중이거나 재발송 대기 중인 경우
   * @throws BusinessException 발송 제한 초과, 이메일 발송 또는 인증번호 활성화 실패
   * @throws IllegalStateException Redis에서 인증번호 발급 상태를 확인할 수 없는 경우
   */
  public String issueCode(String email, EmailVerificationPurpose purpose) {
    return issueCode(email, purpose, null);
  }

  /**
   * 이메일 인증번호를 생성하고 발송한다.
   *
   * <p>비밀번호 재설정에서는 발급 당시 회원 식별자를 인증번호에 연결한다.
   *
   * <p>발송에 성공한 경우에만 기존 인증번호를 교체하며, 발송에 실패하면 기존 유효 인증번호를 유지한다.
   *
   * @param email 인증할 이메일
   * @param purpose 인증 목적
   * @param memberId 비밀번호 재설정 대상 회원 식별자, 회원가입은 null
   * @return 생성된 6자리 인증번호
   * @throws IllegalArgumentException 비밀번호 재설정 대상 회원 식별자가 없는 경우
   * @throws EmailVerificationResendTooSoonException 발급 중이거나 재발송 대기 중인 경우
   * @throws BusinessException 발송 제한 초과, 이메일 발송 또는 인증번호 활성화 실패
   * @throws IllegalStateException Redis에서 인증번호 발급 상태를 확인할 수 없는 경우
   */
  public String issueCode(String email, EmailVerificationPurpose purpose, String memberId) {

    String normalizedEmail = EmailNormalizer.normalize(email);
    String keySuffix = createKeySuffix(normalizedEmail, purpose);
    String codePrefix =
        purpose == EmailVerificationPurpose.SIGNUP
            ? signupProofService.acquire(MemberProvider.LOCAL, normalizedEmail) + ":"
            : createPasswordResetCodePrefix(memberId);

    // 동일 이메일·목적의 중복 발급 방지
    String requestId = reservePendingIssuance(keySuffix);

    try {
      recordEmailSendAttempt(normalizedEmail, keySuffix, true);

      String previousCode = redisTemplate.opsForValue().get(CODE_KEY_PREFIX + keySuffix);

      String verificationCode = generateVerificationCode(previousCode);

      // 이메일에는 기존과 동일한 6자리 번호만 전달한다.
      sendVerificationEmail(normalizedEmail, verificationCode, keySuffix, requestId);

      // 회원가입 인증 세대 또는 재설정 대상 회원 식별자를 인증번호와 함께 저장한다.
      activateSentCode(keySuffix, codePrefix + verificationCode, requestId);

      LOG.info("이메일 인증번호 발급 완료: purpose={}", purpose);
      return verificationCode;

    } finally {
      releasePendingIssuance(keySuffix, requestId);
    }
  }

  /**
   * 회원가입에 필요한 이메일 인증번호를 검증한다.
   *
   * @param email 인증할 이메일
   * @param purpose 인증 목적
   * @param verificationCode 사용자가 입력한 인증번호
   * @return 인증 완료 또는 자동 재발급 결과
   * @throws IllegalArgumentException 회원 식별자 없이 비밀번호 재설정 인증을 요청한 경우
   * @throws EmailVerificationCodeExpiredException 인증번호가 없거나 만료·교체되었거나 인증 대상이 다른 경우
   * @throws InvalidEmailVerificationCodeException 인증번호가 틀린 경우
   * @throws EmailVerificationResendTooSoonException 자동 재발급 요청이 중복된 경우
   * @throws BusinessException 발송 제한 초과, 이메일 발송 또는 인증번호 활성화 실패
   * @throws IllegalStateException Redis 인증번호 검증 결과를 확인할 수 없는 경우
   */
  public EmailVerificationConfirmResult confirmCode(
      String email, EmailVerificationPurpose purpose, String verificationCode) {

    return confirmCode(email, purpose, verificationCode, null);
  }

  /**
   * 입력한 인증번호를 검증한다.
   *
   * <p>비밀번호 재설정에서는 인증번호 발급 당시의 회원과 현재 재설정 대상 회원이 일치해야 한다.
   *
   * <p>인증 성공, 실패 횟수 증가, 최대 실패 횟수 도달 시 무효화 및 자동 재발급 선점을 하나의 Redis Lua 스크립트로 처리한다.
   *
   * <p>비밀번호 재설정 인증에 성공하면 인증번호 소비와 최신 재설정 토큰 발급을 동일한 Lua 스크립트에서 처리하여 탈퇴 시 인증정보 삭제와의 일관성을 유지한다.
   *
   * @param email 인증할 이메일
   * @param purpose 인증 목적
   * @param verificationCode 사용자가 입력한 인증번호
   * @param memberId 비밀번호 재설정 대상 회원 식별자, 회원가입은 null
   * @return 인증 완료 또는 자동 재발급 결과
   * @throws IllegalArgumentException 비밀번호 재설정 대상 회원 식별자가 없는 경우
   * @throws EmailVerificationCodeExpiredException 인증번호가 없거나 만료·교체되었거나 인증 대상이 다른 경우
   * @throws InvalidEmailVerificationCodeException 인증번호가 틀린 경우
   * @throws EmailVerificationResendTooSoonException 다른 인증번호 발급 요청이 진행 중인 경우
   * @throws BusinessException 발송 제한 초과, 이메일 발송 또는 인증번호 활성화 실패
   * @throws IllegalStateException Redis 인증번호 검증 결과를 확인할 수 없는 경우
   */
  public EmailVerificationConfirmResult confirmCode(
      String email, EmailVerificationPurpose purpose, String verificationCode, String memberId) {

    String normalizedEmail = EmailNormalizer.normalize(email);
    String keySuffix = createKeySuffix(normalizedEmail, purpose);
    String codePrefix;

    if (purpose == EmailVerificationPurpose.SIGNUP) {
      String generation = signupProofService.refresh(MemberProvider.LOCAL, normalizedEmail);

      if (generation == null) {
        LOG.debug("이메일 인증 거부: purpose={}, reason=expiredCode", purpose);
        throw new EmailVerificationCodeExpiredException();
      }

      codePrefix = generation + ":";

    } else {
      codePrefix = createPasswordResetCodePrefix(memberId);
    }

    String codeKey = CODE_KEY_PREFIX + keySuffix;
    String attemptKey = ATTEMPT_KEY_PREFIX + keySuffix;
    String resendKey = RESEND_KEY_PREFIX + keySuffix;
    String pendingKey = PENDING_KEY_PREFIX + keySuffix;

    String previousCode = redisTemplate.opsForValue().get(codeKey);
    String expectedCode = previousCode == null ? "" : previousCode;

    // 최대 실패 횟수 도달 시 Lua에서 사용할 자동 재발급 요청 식별자
    String requestId = UUID.randomUUID().toString();
    String pendingTtlMillis = String.valueOf(PENDING_ISSUE_TTL.toMillis());

    String resetToken = null;
    Long result;

    if (purpose == EmailVerificationPurpose.PASSWORD_RESET) {
      // 인증번호 소비와 재설정 토큰 발급을 동일한 Lua 스크립트에서 처리한다.
      resetToken = generateVerificationToken();

      result =
          redisTemplate.execute(
              VERIFY_CODE_SCRIPT,
              List.of(
                  codeKey,
                  attemptKey,
                  resendKey,
                  pendingKey,
                  RESET_TOKEN_KEY_PREFIX + memberId,
                  TOKEN_KEY_PREFIX + resetToken),
              verificationCode,
              String.valueOf(maxFailureCount),
              codePrefix,
              requestId,
              pendingTtlMillis,
              expectedCode,
              TOKEN_KEY_PREFIX,
              PASSWORD_RESET_MEMBER_PREFIX + memberId,
              String.valueOf(verificationTokenTtl.toMillis()),
              resetToken);

    } else {
      // 회원가입 인증번호 검증 및 자동 재발급 선점
      result =
          redisTemplate.execute(
              VERIFY_CODE_SCRIPT,
              List.of(codeKey, attemptKey, resendKey, pendingKey),
              verificationCode,
              String.valueOf(maxFailureCount),
              codePrefix,
              requestId,
              pendingTtlMillis,
              expectedCode);
    }

    if (result == null) {
      LOG.error("이메일 인증번호 검증 결과 확인 실패: purpose={}", purpose);
      throw new IllegalStateException("이메일 인증번호 검증 결과를 확인할 수 없습니다.");
    }

    if (result == -2L) {
      LOG.debug("이메일 인증 거부: purpose={}, reason=expiredOrReplacedCode", purpose);
      throw new EmailVerificationCodeExpiredException();
    }

    if (result == -1L) {
      String verificationToken =
          resetToken != null ? resetToken : completeSignupVerification(normalizedEmail, codePrefix);

      return EmailVerificationConfirmResult.verified(verificationToken);
    }

    if (result == -3L) {
      LOG.warn("이메일 인증 실패 횟수 초과로 자동 재발급 시도: purpose={}", purpose);
      return reissueAfterThreeFailures(
          normalizedEmail, keySuffix, previousCode, codePrefix, requestId);
    }

    if (result == -4L) {
      LOG.debug("이메일 인증 자동 재발급 거부: purpose={}, reason=issuanceInProgress", purpose);
      throw new EmailVerificationResendTooSoonException();
    }

    if (result <= 0L) {
      LOG.error("알 수 없는 이메일 인증 검증 결과: purpose={}, result={}", purpose, result);
      throw new IllegalStateException("알 수 없는 이메일 인증번호 검증 결과입니다.");
    }

    LOG.debug("이메일 인증 실패: purpose={}, failureCount={}", purpose, result);
    throw new InvalidEmailVerificationCodeException(result, maxFailureCount);
  }

  /**
   * 최대 실패 횟수에 도달한 인증번호를 자동 재발급한다.
   *
   * <p>검증 Lua 스크립트에서 기존 인증번호를 무효화하고 발급 진행 상태를 선점한 요청만 자동 재발급을 수행한다.
   *
   * <p>자동 재발급이 실패하더라도 기존 인증번호를 복구하지 않는다.
   *
   * @param email 인증 대상 이메일
   * @param keySuffix 인증 대상 Redis Key 접미사
   * @param previousCode 무효화된 이전 인증번호 저장값
   * @param codePrefix 회원가입 인증 세대 또는 비밀번호 재설정 회원 식별자 접두사
   * @param requestId 검증 Lua 스크립트에서 선점한 발급 요청 식별자
   * @return 자동 재발급 결과
   * @throws BusinessException 발송 제한 초과, 이메일 발송 또는 인증번호 활성화 실패
   * @throws IllegalStateException Redis 발송 제한 정보를 확인할 수 없는 경우
   */
  private EmailVerificationConfirmResult reissueAfterThreeFailures(
      String email, String keySuffix, String previousCode, String codePrefix, String requestId) {

    try {
      // 자동 재발급은 기존 1분 재발송 제한 검사 제외
      recordEmailSendAttempt(email, keySuffix, false);

      String verificationCode = generateVerificationCode(previousCode);

      sendVerificationEmail(email, verificationCode, keySuffix, requestId);

      // 기존 가입 인증 세대 또는 재설정 대상 회원 식별자를 유지한다.
      activateSentCode(keySuffix, codePrefix + verificationCode, requestId);

      LOG.info("이메일 인증번호 자동 재발급 완료");
      return EmailVerificationConfirmResult.reissued();

    } finally {
      releasePendingIssuance(keySuffix, requestId);
    }
  }

  /**
   * 이메일 인증 완료 토큰의 이메일, 인증 목적 및 발급 세대를 검증한다.
   *
   * @param email 검증할 이메일
   * @param purpose 인증 목적
   * @param verificationToken 이메일 인증 완료 토큰
   * @throws InvalidEmailVerificationTokenException 토큰이 없거나 인증정보가 일치하지 않는 경우
   */
  public void validateVerificationToken(
      String email, EmailVerificationPurpose purpose, String verificationToken) {

    if (purpose != EmailVerificationPurpose.SIGNUP) {
      throw new InvalidEmailVerificationTokenException();
    }

    String tokenKey = TOKEN_KEY_PREFIX + verificationToken;

    String storedVerification = redisTemplate.opsForValue().get(tokenKey);

    String generation = signupProofService.current(MemberProvider.LOCAL, email);

    if (generation == null) {
      throw new InvalidEmailVerificationTokenException();
    }

    String expectedVerification = generation + ":" + createKeySuffix(email, purpose);

    if (!expectedVerification.equals(storedVerification)) {
      throw new InvalidEmailVerificationTokenException();
    }
  }

  /**
   * 사용이 완료된 이메일 인증 토큰을 무효화한다.
   *
   * @param verificationToken 무효화할 이메일 인증 완료 토큰
   */
  public void invalidateVerificationToken(String verificationToken) {
    redisTemplate.delete(TOKEN_KEY_PREFIX + verificationToken);
  }

  /**
   * 이전 인증번호와 다른 6자리 인증번호를 생성한다.
   *
   * @param previousCode 기존 인증번호 저장값, 없으면 null
   * @return 새 인증번호
   */
  private String generateVerificationCode(String previousCode) {
    String verificationCode;

    do {
      verificationCode = String.format("%06d", secureRandom.nextInt(1_000_000));
    } while (previousCode != null && previousCode.endsWith(verificationCode));

    return verificationCode;
  }

  /**
   * 이메일 인증번호 발급 진행 상태를 선점한다.
   *
   * @param keySuffix 이메일과 인증 목적을 결합한 Redis Key 접미사
   * @return 발급 요청 식별자
   * @throws EmailVerificationResendTooSoonException 다른 발급 요청이 진행 중인 경우
   * @throws IllegalStateException Redis에서 발급 상태를 확인할 수 없는 경우
   */
  private String reservePendingIssuance(String keySuffix) {
    String requestId = UUID.randomUUID().toString();

    Boolean reserved =
        redisTemplate
            .opsForValue()
            .setIfAbsent(PENDING_KEY_PREFIX + keySuffix, requestId, PENDING_ISSUE_TTL);

    if (reserved == null) {
      LOG.error("이메일 인증번호 발급 상태 확인 실패");
      throw new IllegalStateException("이메일 인증번호 발급 상태를 확인할 수 없습니다.");
    }

    if (!reserved) {
      LOG.debug("이메일 인증번호 발급 거부: reason=issuanceInProgress");
      throw new EmailVerificationResendTooSoonException();
    }

    return requestId;
  }

  /**
   * 현재 발급 요청이 소유한 진행 상태만 정리한다.
   *
   * @param keySuffix 인증 대상 Redis Key 접미사
   * @param requestId 발급 요청 식별자
   */
  private void releasePendingIssuance(String keySuffix, String requestId) {
    redisTemplate.execute(
        RELEASE_PENDING_SCRIPT, List.of(PENDING_KEY_PREFIX + keySuffix), requestId);
  }

  /**
   * 발송에 성공한 인증번호를 원자적으로 활성화한다.
   *
   * @param keySuffix 인증 대상 Redis Key 접미사
   * @param verificationCode 새 인증번호
   * @param requestId 발급 요청 식별자
   * @throws BusinessException 인증번호 활성화에 실패한 경우
   */
  private void activateSentCode(String keySuffix, String verificationCode, String requestId) {

    Long activated =
        redisTemplate.execute(
            ACTIVATE_SENT_CODE_SCRIPT,
            List.of(
                CODE_KEY_PREFIX + keySuffix,
                ATTEMPT_KEY_PREFIX + keySuffix,
                PENDING_KEY_PREFIX + keySuffix),
            verificationCode,
            String.valueOf(codeTtl.toMillis()),
            requestId);

    if (!Long.valueOf(1L).equals(activated)) {
      LOG.error("발송한 이메일 인증번호 활성화 실패");
      throw new BusinessException(MemberErrorCode.EMAIL_VERIFICATION_ACTIVATION_FAILED);
    }
  }

  /**
   * 회원가입 이메일 인증 완료 토큰을 발급한다.
   *
   * <p>인증번호에 연결된 가입 인증 세대를 토큰에도 유지한다.
   *
   * @param email 인증이 완료된 이메일
   * @param codePrefix 인증번호 발급 시 연결된 가입 인증 세대 접두사
   * @return 회원가입 이메일 인증 완료 토큰
   */
  private String completeSignupVerification(String email, String codePrefix) {

    String verificationToken = generateVerificationToken();

    redisTemplate
        .opsForValue()
        .set(
            TOKEN_KEY_PREFIX + verificationToken,
            codePrefix + createKeySuffix(email, EmailVerificationPurpose.SIGNUP),
            verificationTokenTtl);

    return verificationToken;
  }

  private String createKeySuffix(String email, EmailVerificationPurpose purpose) {
    // 이메일을 정규화하여 동일한 인증 대상에 같은 Redis Key를 사용한다.
    return purpose.name() + ":" + EmailNormalizer.normalize(email);
  }

  /**
   * 비밀번호 재설정 인증번호에 연결할 회원 식별자 접두사를 생성한다.
   *
   * <p>탈퇴 전 발급된 인증번호가 재가입한 회원에게 사용되지 않도록 한다.
   *
   * @param memberId 비밀번호 재설정 대상 회원 식별자
   * @return 회원 식별자 접두사
   * @throws IllegalArgumentException 회원 식별자가 없는 경우
   */
  private String createPasswordResetCodePrefix(String memberId) {
    if (memberId == null || memberId.isBlank()) {
      throw new IllegalArgumentException("비밀번호 재설정 대상 회원 식별자가 필요합니다.");
    }

    return memberId + ":";
  }

  /**
   * 이메일 인증 완료 여부를 증명할 임의의 토큰을 생성한다.
   *
   * @return URL-safe Base64 형식의 인증 토큰
   */
  private String generateVerificationToken() {
    byte[] tokenBytes = new byte[32];

    secureRandom.nextBytes(tokenBytes);
    // URL이나 JSON으로 전달하기 편하도록 padding 없는 URL-safe Base64를 사용한다.
    return Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
  }

  /**
   * 인증번호 유효 시간을 초 단위로 반환한다.
   *
   * @return 인증번호 유효 시간(초)
   */
  public long getCodeExpirationSeconds() {
    return codeTtl.toSeconds();
  }

  /**
   * 인증번호 재발급 대기 시간을 초 단위로 반환한다.
   *
   * @return 재발급 대기 시간(초)
   */
  public long getResendCooldownSeconds() {
    return resendCooldown.toSeconds();
  }

  /**
   * 이메일 인증 완료 토큰의 유효 시간을 초 단위로 반환한다.
   *
   * @return 인증 완료 토큰 유효 시간(초)
   */
  public long getVerificationTokenExpirationSeconds() {
    return verificationTokenTtl.toSeconds();
  }

  /**
   * 인증번호 입력 최대 실패 횟수를 반환한다.
   *
   * @return 인증번호 입력 최대 실패 횟수
   */
  public long getMaxFailureCount() {
    return maxFailureCount;
  }

  /**
   * 인증 이메일을 발송하고 실패 시 해당 발송 요청의 제한을 해제한다.
   *
   * <p>이메일 발송 실패 시 기존 인증번호와 입력 실패 횟수는 삭제하지 않는다. 발송 횟수 기록은 유지한다.
   *
   * @param email 수신 이메일
   * @param verificationCode 발송할 인증번호
   * @param keySuffix 인증 대상 Redis Key 접미사
   * @param requestId 발송 요청 식별자
   * @throws BusinessException 이메일 발송 실패
   */
  private void sendVerificationEmail(
      String email, String verificationCode, String keySuffix, String requestId) {

    try {
      resendEmailClient.sendVerificationCode(email, verificationCode);
    } catch (RuntimeException exception) {
      LOG.error(
          "인증 이메일 발송 실패: error={}, cause={}",
          exception.getClass().getSimpleName(),
          NestedExceptionUtils.getMostSpecificCause(exception).getClass().getSimpleName());
      // 해당 발송 요청이 소유한 재발송 제한만 해제
      redisTemplate.execute(
          RELEASE_RESEND_SCRIPT,
          List.of(PENDING_KEY_PREFIX + keySuffix, RESEND_KEY_PREFIX + keySuffix),
          requestId);

      // 기존 인증번호와 실패 횟수는 보존
      throw new BusinessException(MemberErrorCode.EMAIL_DELIVERY_FAILED);
    }
  }

  /**
   * 이메일 발송 제한을 확인하고 발송 시도를 집계한다.
   *
   * @param email 발송 대상 이메일
   * @param keySuffix 이메일과 인증 목적을 결합한 Redis Key 접미사
   * @param checkCooldown 1분 재발송 제한 검사 여부
   * @throws EmailVerificationResendTooSoonException 재발송 대기 중인 경우
   * @throws BusinessException 발송 횟수 제한을 초과한 경우
   * @throws IllegalStateException Redis 발송 제한 정보를 확인할 수 없는 경우
   */
  private void recordEmailSendAttempt(String email, String keySuffix, boolean checkCooldown) {

    String normalizedEmail = EmailNormalizer.normalize(email);

    String countKey = SEND_COUNT_KEY_PREFIX + normalizedEmail;
    String blockKey = SEND_BLOCK_KEY_PREFIX + normalizedEmail;
    String resendKey = RESEND_KEY_PREFIX + keySuffix;

    Long result =
        redisTemplate.execute(
            SEND_LIMIT_SCRIPT,
            List.of(countKey, blockKey, resendKey),
            String.valueOf(sendWindow.toMillis()),
            String.valueOf(maxSendCount),
            String.valueOf(sendBlockDuration.toMillis()),
            String.valueOf(resendCooldown.toMillis()),
            checkCooldown ? "1" : "0");

    if (result == null) {
      LOG.error("이메일 발송 제한 정보 확인 실패");
      throw new IllegalStateException("이메일 발송 제한 정보를 확인할 수 없습니다.");
    }

    if (result == -1L) {
      LOG.warn("이메일 인증 발송 제한 적용");
      throw new BusinessException(MemberErrorCode.EMAIL_VERIFICATION_SEND_LIMIT_EXCEEDED);
    }

    if (result == -2L) {
      LOG.debug("이메일 인증 발송 거부: reason=resendCooldown");
      throw new EmailVerificationResendTooSoonException();
    }
  }

  /**
   * 비밀번호 재설정 대상이 아닌 이메일의 발송 요청을 집계한다.
   *
   * <p>등록된 회원과 동일한 Redis 발송 횟수·재발송 제한을 적용한다. 다만 인증번호는 생성하지 않으며 이메일도 발송하지 않는다.
   *
   * @param email 재설정 인증번호를 요청한 이메일
   * @throws EmailVerificationResendTooSoonException 1분 재발송 제한에 해당하는 경우
   * @throws BusinessException 10분 발송 횟수 한도를 초과한 경우
   */
  public void recordSkippedPasswordResetRequest(String email) {
    String normalizedEmail = EmailNormalizer.normalize(email);
    String keySuffix = createKeySuffix(normalizedEmail, EmailVerificationPurpose.PASSWORD_RESET);

    recordEmailSendAttempt(normalizedEmail, keySuffix, true);
  }

  /**
   * 재설정 토큰에 연결된 회원 식별자를 조회한다.
   *
   * <p>회원가입 인증 토큰과 기존 이메일 기반 재설정 토큰은 사용할 수 없다.
   *
   * @param resetToken 비밀번호 재설정 토큰
   * @return 인증이 완료된 회원 식별자
   * @throws InvalidEmailVerificationTokenException 토큰이 유효하지 않거나 인증 목적이 다른 경우
   */
  public String findPasswordResetMemberId(String resetToken) {
    if (resetToken == null || resetToken.isBlank()) {
      throw new InvalidEmailVerificationTokenException();
    }

    String storedVerification = redisTemplate.opsForValue().get(TOKEN_KEY_PREFIX + resetToken);

    if (storedVerification == null
        || !storedVerification.startsWith(PASSWORD_RESET_MEMBER_PREFIX)) {
      throw new InvalidEmailVerificationTokenException();
    }

    String memberId = storedVerification.substring(PASSWORD_RESET_MEMBER_PREFIX.length());

    if (memberId.isBlank()) {
      throw new InvalidEmailVerificationTokenException();
    }

    return memberId;
  }

  /**
   * 회원에게 발급된 비밀번호 재설정 토큰을 원자적으로 검증하고 소비한다.
   *
   * <p>제출한 토큰이 해당 회원의 최신 토큰인지 확인하고, 검증에 성공하면 최신 토큰 Key와 토큰 정보 Key를 함께 삭제한다.
   *
   * @param memberId 토큰으로 인증한 회원 식별자
   * @param resetToken 소비할 재설정 토큰
   * @throws InvalidEmailVerificationTokenException 토큰이 만료·교체·사용되었거나 다른 회원에게 발급된 경우
   */
  public void consumePasswordResetToken(String memberId, String resetToken) {

    String resetTokenKey = RESET_TOKEN_KEY_PREFIX + memberId;
    String tokenKey = TOKEN_KEY_PREFIX + resetToken;

    String expectedVerification = PASSWORD_RESET_MEMBER_PREFIX + memberId;

    Long consumed =
        redisTemplate.execute(
            CONSUME_RESET_TOKEN_SCRIPT,
            List.of(resetTokenKey, tokenKey),
            resetToken,
            expectedVerification);

    if (!Long.valueOf(1L).equals(consumed)) {
      throw new InvalidEmailVerificationTokenException();
    }
  }

  /**
   * 탈퇴 회원에게 발급된 비밀번호 재설정 인증정보를 제거한다.
   *
   * <p>회원 탈퇴 트랜잭션에서 회원 행을 잠근 상태로 호출한다. 인증번호, 입력 실패 횟수, 발급 진행 상태 및 최신 재설정 토큰을 제거한다.
   *
   * <p>이메일 발송 제한 정보는 기존 유효시간까지 유지한다.
   *
   * @param email 탈퇴 회원의 이메일
   * @param memberId 탈퇴 회원 식별자
   * @throws IllegalStateException 인증정보 정리 결과를 확인할 수 없는 경우
   */
  public void clearPasswordReset(String email, String memberId) {

    String keySuffix = createKeySuffix(email, EmailVerificationPurpose.PASSWORD_RESET);

    Long result =
        redisTemplate.execute(
            CLEAR_PASSWORD_RESET_SCRIPT,
            List.of(
                RESET_TOKEN_KEY_PREFIX + memberId,
                CODE_KEY_PREFIX + keySuffix,
                ATTEMPT_KEY_PREFIX + keySuffix,
                PENDING_KEY_PREFIX + keySuffix),
            TOKEN_KEY_PREFIX);

    if (!Long.valueOf(1L).equals(result)) {
      throw new IllegalStateException("비밀번호 재설정 인증정보 정리 결과를 확인할 수 없습니다.");
    }
  }

  /**
   * 탈퇴 회원의 기존 회원가입 인증번호와 발급 상태를 제거한다.
   *
   * <p>이메일 발송 횟수와 재발송 제한은 기존 만료 정책을 유지한다.
   *
   * @param email 탈퇴 회원 이메일
   */
  public void clearSignupVerification(String email) {
    String keySuffix = createKeySuffix(email, EmailVerificationPurpose.SIGNUP);

    redisTemplate.delete(
        List.of(
            CODE_KEY_PREFIX + keySuffix,
            ATTEMPT_KEY_PREFIX + keySuffix,
            PENDING_KEY_PREFIX + keySuffix));
  }
}
