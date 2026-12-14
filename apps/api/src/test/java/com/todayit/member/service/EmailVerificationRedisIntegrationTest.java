package com.todayit.member.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import com.todayit.common.exception.BusinessException;
import com.todayit.member.client.external.GoogleIdentity;
import com.todayit.member.client.external.KakaoIdentity;
import com.todayit.member.client.external.ResendEmailClient;
import com.todayit.member.entity.EmailVerificationPurpose;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.EmailVerificationCodeExpiredException;
import com.todayit.member.exception.EmailVerificationResendTooSoonException;
import com.todayit.member.exception.InvalidEmailVerificationCodeException;
import com.todayit.member.exception.InvalidEmailVerificationTokenException;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.service.model.EmailVerificationConfirmResult;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

/** 실제 Redis에서 인증 목적 구분, 회원 식별자 검증, 최신 토큰 교체 및 일회성 소비를 검증한다. */
@Testcontainers
@DisplayName("이메일 인증 Redis 통합 테스트")
class EmailVerificationRedisIntegrationTest {

  @Container
  private static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

  private LettuceConnectionFactory connectionFactory;
  private StringRedisTemplate redisTemplate;
  private EmailVerificationService service;
  private SignupProofService signupProofService;
  private ResendEmailClient resendEmailClient;

  @BeforeEach
  void setUp() {
    connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
    connectionFactory.afterPropertiesSet();

    redisTemplate = spy(new StringRedisTemplate(connectionFactory));
    redisTemplate.afterPropertiesSet();

    resendEmailClient = mock(ResendEmailClient.class);

    signupProofService = new SignupProofService(redisTemplate);
    service =
        new EmailVerificationService(
            redisTemplate,
            resendEmailClient,
            signupProofService,
            Duration.ofMinutes(30),
            Duration.ofMinutes(1),
            3L,
            Duration.ofMinutes(30),
            Duration.ofMinutes(10),
            5,
            Duration.ofMinutes(30));
  }

  @AfterEach
  void tearDown() {
    connectionFactory.destroy();
  }

  @Test
  @DisplayName("새 재설정 토큰을 발급하면 이전 토큰이 무효화되고 최신 토큰만 한 번 사용할 수 있다")
  void replacesPreviousResetTokenAndConsumesOnlyOnce() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    String memberId = UUID.randomUUID().toString();

    String firstCode = service.issueCode(email, EmailVerificationPurpose.PASSWORD_RESET, memberId);

    String firstToken =
        service
            .confirmCode(email, EmailVerificationPurpose.PASSWORD_RESET, firstCode, memberId)
            .verificationToken();
    // when
    String secondCode = service.issueCode(email, EmailVerificationPurpose.PASSWORD_RESET, memberId);

    String secondToken =
        service
            .confirmCode(email, EmailVerificationPurpose.PASSWORD_RESET, secondCode, memberId)
            .verificationToken();

    // then
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> service.findPasswordResetMemberId(firstToken));

    assertEquals(memberId, service.findPasswordResetMemberId(secondToken));

    // 최신 토큰 1회 사용
    service.consumePasswordResetToken(memberId, secondToken);

    // 동일 토큰 재사용 거부
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> service.consumePasswordResetToken(memberId, secondToken));
  }

  @Test
  @DisplayName("회원가입 인증 토큰은 비밀번호 재설정에 사용할 수 없다")
  void rejectsSignupTokenForPasswordReset() {
    // given
    String email = UUID.randomUUID() + "@test.com";

    String code = service.issueCode(email, EmailVerificationPurpose.SIGNUP);

    String signupToken =
        service.confirmCode(email, EmailVerificationPurpose.SIGNUP, code).verificationToken();

    // when & then
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> service.findPasswordResetMemberId(signupToken));
  }

  @Test
  @DisplayName("새 인증번호 발송만으로 기존 resetToken을 무효화하지 않는다")
  void keepsResetTokenWhenOnlyNewCodeIsIssued() {
    // given: 첫 번째 인증 완료 토큰 발급
    String email = UUID.randomUUID() + "@test.com";
    String memberId = UUID.randomUUID().toString();

    String firstCode = service.issueCode(email, EmailVerificationPurpose.PASSWORD_RESET, memberId);

    String firstToken =
        service
            .confirmCode(email, EmailVerificationPurpose.PASSWORD_RESET, firstCode, memberId)
            .verificationToken();

    // when: 새로운 인증번호만 발송하고 인증은 완료하지 않음
    service.issueCode(email, EmailVerificationPurpose.PASSWORD_RESET, memberId);

    // then: 기존 resetToken은 여전히 유효
    assertEquals(memberId, service.findPasswordResetMemberId(firstToken));
  }

  @Test
  @DisplayName("resetToken과 최신 토큰 정보는 30분 TTL로 저장된다")
  void setsThirtyMinuteExpirationForResetToken() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    String memberId = UUID.randomUUID().toString();

    String code = service.issueCode(email, EmailVerificationPurpose.PASSWORD_RESET, memberId);

    String token =
        service
            .confirmCode(email, EmailVerificationPurpose.PASSWORD_RESET, code, memberId)
            .verificationToken();

    // when: Redis에 설정된 유효시간 확인
    Long tokenTtl =
        redisTemplate.getExpire("auth:email-verification:token:" + token, TimeUnit.SECONDS);

    Long latestTokenTtl =
        redisTemplate.getExpire(
            "auth:email-verification:reset-token:" + memberId, TimeUnit.SECONDS);

    // then: Redis 조회 및 테스트 실행 지연을 고려하여 최대 10초의 오차를 허용한다.
    assertNotNull(tokenTtl);
    assertNotNull(latestTokenTtl);

    assertTrue(tokenTtl >= 1790 && tokenTtl <= 1800);
    assertTrue(latestTokenTtl >= 1790 && latestTokenTtl <= 1800);

    // 만료되어 토큰 정보가 사라진 상황을 재현한다.
    redisTemplate.delete("auth:email-verification:token:" + token);

    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> service.findPasswordResetMemberId(token));
  }

  @Test
  @DisplayName("동일한 resetToken을 동시에 소비하면 하나의 요청만 성공한다")
  void allowsOnlyOneConcurrentResetTokenConsumption() throws Exception {
    // given: 하나의 재설정 토큰 준비
    String email = UUID.randomUUID() + "@test.com";
    String memberId = UUID.randomUUID().toString();

    String code = service.issueCode(email, EmailVerificationPurpose.PASSWORD_RESET, memberId);

    String token =
        service
            .confirmCode(email, EmailVerificationPurpose.PASSWORD_RESET, code, memberId)
            .verificationToken();

    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);

    Callable<Boolean> consume =
        () -> {
          ready.countDown();

          if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("동시 실행 대기 시간 초과");
          }

          try {
            service.consumePasswordResetToken(memberId, token);
            return true;
          } catch (InvalidEmailVerificationTokenException exception) {
            return false;
          }
        };

    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      Future<Boolean> first = executor.submit(consume);
      Future<Boolean> second = executor.submit(consume);

      // when: 두 요청을 동시에 Redis로 전달
      boolean bothReady = ready.await(5, TimeUnit.SECONDS);
      start.countDown();

      assertTrue(bothReady);

      // then: 정확히 하나의 요청만 토큰을 소비해야 한다.
      int successCount =
          (first.get(5, TimeUnit.SECONDS) ? 1 : 0) + (second.get(5, TimeUnit.SECONDS) ? 1 : 0);

      assertEquals(1, successCount);
    }
  }

  @Test
  @DisplayName("비밀번호 재설정 토큰은 회원가입 인증에 사용할 수 없다")
  void rejectsPasswordResetTokenForSignup() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    String memberId = UUID.randomUUID().toString();

    String signupCode = service.issueCode(email, EmailVerificationPurpose.SIGNUP);

    String signupToken =
        service.confirmCode(email, EmailVerificationPurpose.SIGNUP, signupCode).verificationToken();

    String resetCode = service.issueCode(email, EmailVerificationPurpose.PASSWORD_RESET, memberId);

    String resetToken =
        service
            .confirmCode(email, EmailVerificationPurpose.PASSWORD_RESET, resetCode, memberId)
            .verificationToken();

    // when & then: 유효한 가입 인증 세대와 가입 토큰이 존재하는 상태이다.
    service.validateVerificationToken(email, EmailVerificationPurpose.SIGNUP, signupToken);

    InvalidEmailVerificationTokenException exception =
        assertThrows(
            InvalidEmailVerificationTokenException.class,
            () ->
                service.validateVerificationToken(
                    email, EmailVerificationPurpose.SIGNUP, resetToken));

    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_TOKEN_INVALID, exception.getErrorCode());

    // 목적이 다른 검증 요청으로 정상 토큰까지 무효화되지 않아야 한다.
    service.validateVerificationToken(email, EmailVerificationPurpose.SIGNUP, signupToken);

    assertEquals(memberId, service.findPasswordResetMemberId(resetToken));
  }

  @Test
  @DisplayName("이메일 재발송 실패 시 기존 인증번호와 발송 횟수를 유지한다")
  void preservesPreviousCodeWhenResendFails() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String keySuffix = "SIGNUP:" + email;
    String codeKey = "auth:email-verification:code:" + keySuffix;
    String resendKey = "auth:email-verification:resend:" + keySuffix;
    String sendCountKey = "auth:email-verification:send-count:" + email;

    // 최초 인증번호 정상 발급
    String originalCode = service.issueCode(email, purpose);

    // 1분 재발송 대기시간이 지난 상태를 재현
    redisTemplate.delete(resendKey);

    // 두 번째 이메일 발송 실패
    doThrow(new IllegalStateException("Resend 발송 실패"))
        .when(resendEmailClient)
        .sendVerificationCode(eq(email), anyString());

    // when
    assertThrows(BusinessException.class, () -> service.issueCode(email, purpose));

    // then: 기존 인증번호와 발송 횟수 유지
    assertEquals(
        signupProofService.current(MemberProvider.LOCAL, email) + ":" + originalCode,
        redisTemplate.opsForValue().get(codeKey));
    assertEquals("2", redisTemplate.opsForValue().get(sendCountKey));

    // 기존 번호로 인증 가능
    assertTrue(service.confirmCode(email, purpose, originalCode).verified());
  }

  @Test
  @DisplayName("정상 재발송 시 이전 인증번호를 무효화하고 새 번호만 유지한다")
  void replacesCodeAfterSuccessfulResend() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String suffix = "SIGNUP:" + email;
    String codeKey = "auth:email-verification:code:" + suffix;
    String resendKey = "auth:email-verification:resend:" + suffix;

    String firstCode = service.issueCode(email, purpose);

    // 1분 재발송 대기시간 경과 재현
    redisTemplate.delete(resendKey);

    // when
    String secondCode = service.issueCode(email, purpose);

    // then
    assertNotEquals(firstCode, secondCode);
    assertEquals(
        signupProofService.current(MemberProvider.LOCAL, email) + ":" + secondCode,
        redisTemplate.opsForValue().get(codeKey));

    // 이전 인증번호로는 인증할 수 없음
    assertThrows(
        InvalidEmailVerificationCodeException.class,
        () -> service.confirmCode(email, purpose, firstCode));

    // 최신 인증번호는 유효함
    assertTrue(service.confirmCode(email, purpose, secondCode).verified());
  }

  @Test
  @DisplayName("3회 오입력하면 기존 인증번호가 무효화되고 새 번호로 인증할 수 있다")
  void reissuesAfterThreeInvalidAttempts() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String codeKey = "auth:email-verification:code:SIGNUP:" + email;

    String firstCode = service.issueCode(email, purpose);
    String invalidCode = firstCode.equals("000000") ? "000001" : "000000";

    // when: 처음 두 번은 입력 실패
    assertThrows(
        InvalidEmailVerificationCodeException.class,
        () -> service.confirmCode(email, purpose, invalidCode));

    assertThrows(
        InvalidEmailVerificationCodeException.class,
        () -> service.confirmCode(email, purpose, invalidCode));

    // 세 번째 오류는 자동 재발급
    EmailVerificationConfirmResult result = service.confirmCode(email, purpose, invalidCode);

    // then
    assertFalse(result.verified());

    String storedCode = redisTemplate.opsForValue().get(codeKey);
    assertNotNull(storedCode);
    String prefix = signupProofService.current(MemberProvider.LOCAL, email) + ":";
    assertTrue(storedCode.startsWith(prefix));
    String reissuedCode = storedCode.substring(prefix.length());
    assertNotEquals(firstCode, reissuedCode);

    // 새 번호로 정상 인증 가능
    assertTrue(service.confirmCode(email, purpose, reissuedCode).verified());
  }

  @Test
  @DisplayName("발급 진행 중에는 재발송 제한이 없어도 중복 발급하지 않는다")
  void rejectsIssuanceWhileAnotherRequestIsPending() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String suffix = "SIGNUP:" + email;
    String codeKey = "auth:email-verification:code:" + suffix;
    String resendKey = "auth:email-verification:resend:" + suffix;
    String pendingKey = "auth:email-verification:pending:" + suffix;
    String sendCountKey = "auth:email-verification:send-count:" + email;

    String originalCode = service.issueCode(email, purpose);

    // 재발송 대기시간은 만료됐지만 다른 발급 요청이 진행 중인 상태
    redisTemplate.delete(resendKey);
    redisTemplate.opsForValue().set(pendingKey, "another-request", Duration.ofMinutes(2));

    // when
    assertThrows(
        EmailVerificationResendTooSoonException.class, () -> service.issueCode(email, purpose));

    // then: 기존 번호와 발송 횟수는 변경되지 않음
    assertEquals(
        signupProofService.current(MemberProvider.LOCAL, email) + ":" + originalCode,
        redisTemplate.opsForValue().get(codeKey));
    assertEquals("1", redisTemplate.opsForValue().get(sendCountKey));
  }

  @Test
  @DisplayName("기존 번호 인증 성공 후 늦게 완료된 재발송은 인증번호를 활성화하지 않는다")
  void doesNotActivateCodeAfterVerificationCompletes() throws Exception {
    // given
    String email = UUID.randomUUID() + "@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String suffix = "SIGNUP:" + email;
    String codeKey = "auth:email-verification:code:" + suffix;
    String resendKey = "auth:email-verification:resend:" + suffix;

    String originalCode = service.issueCode(email, purpose);

    redisTemplate.delete(resendKey);

    CountDownLatch sendStarted = new CountDownLatch(1);
    CountDownLatch allowSendToFinish = new CountDownLatch(1);

    // 이메일 전송 중 다른 인증 요청이 완료되는 상황 재현
    doAnswer(
            invocation -> {
              sendStarted.countDown();

              if (!allowSendToFinish.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("메일 발송 대기시간 초과");
              }

              return null;
            })
        .when(resendEmailClient)
        .sendVerificationCode(eq(email), anyString());

    // when
    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {

      Future<String> resendResult =
          executor.submit(
              () -> {
                try {
                  service.issueCode(email, purpose);
                  return "SUCCESS";
                } catch (BusinessException exception) {
                  return exception.getErrorCode().code();
                }
              });

      try {
        assertTrue(sendStarted.await(5, TimeUnit.SECONDS));

        // 재발송 중 기존 번호로 인증 성공
        assertTrue(service.confirmCode(email, purpose, originalCode).verified());
      } finally {
        allowSendToFinish.countDown();
      }

      // then
      // 기존 번호 인증으로 pending이 제거되어 재발송 활성화 실패
      assertEquals("EMAIL_VERIFICATION_ACTIVATION_FAILED", resendResult.get(5, TimeUnit.SECONDS));

      // 인증 성공 후 새 인증번호가 활성화되지 않음
      assertEquals(null, redisTemplate.opsForValue().get(codeKey));
    }
  }

  @Test
  @DisplayName("동일 이메일이어도 다른 회원에게 발급된 재설정 인증번호는 사용할 수 없다")
  void rejectsPasswordResetCodeIssuedForDifferentMember() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    String previousMemberId = UUID.randomUUID().toString();
    String newMemberId = UUID.randomUUID().toString();
    EmailVerificationPurpose purpose = EmailVerificationPurpose.PASSWORD_RESET;

    String code = service.issueCode(email, purpose, previousMemberId);

    // when & then
    assertThrows(
        EmailVerificationCodeExpiredException.class,
        () -> service.confirmCode(email, purpose, code, newMemberId));

    // 다른 회원의 요청으로 기존 번호가 소비되지 않음
    assertTrue(service.confirmCode(email, purpose, code, previousMemberId).verified());
  }

  @Test
  @DisplayName("다른 회원의 재설정 토큰을 소비할 수 없다")
  void rejectsResetTokenConsumptionForDifferentMember() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    String previousMemberId = UUID.randomUUID().toString();
    String newMemberId = UUID.randomUUID().toString();
    EmailVerificationPurpose purpose = EmailVerificationPurpose.PASSWORD_RESET;

    String code = service.issueCode(email, purpose, previousMemberId);
    String token = service.confirmCode(email, purpose, code, previousMemberId).verificationToken();

    // when & then
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> service.consumePasswordResetToken(newMemberId, token));

    assertEquals(previousMemberId, service.findPasswordResetMemberId(token));
    service.consumePasswordResetToken(previousMemberId, token);
  }

  @Test
  @DisplayName("비밀번호 재설정 인증번호 자동 재발급 시 기존 회원 식별자를 유지한다")
  void preservesMemberIdWhenResetCodeIsReissued() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    String memberId = UUID.randomUUID().toString();
    EmailVerificationPurpose purpose = EmailVerificationPurpose.PASSWORD_RESET;
    String codeKey = "auth:email-verification:code:PASSWORD_RESET:" + email;

    String firstCode = service.issueCode(email, purpose, memberId);
    String invalidCode = firstCode.equals("000000") ? "000001" : "000000";

    // when
    assertThrows(
        InvalidEmailVerificationCodeException.class,
        () -> service.confirmCode(email, purpose, invalidCode, memberId));
    assertThrows(
        InvalidEmailVerificationCodeException.class,
        () -> service.confirmCode(email, purpose, invalidCode, memberId));
    assertFalse(service.confirmCode(email, purpose, invalidCode, memberId).verified());

    // then
    String storedCode = redisTemplate.opsForValue().get(codeKey);
    assertNotNull(storedCode);
    assertTrue(storedCode.startsWith(memberId + ":"));

    String reissuedCode = storedCode.substring(memberId.length() + 1);
    assertTrue(reissuedCode.matches("[0-9]{6}"));
    assertNotEquals(firstCode, reissuedCode);
    assertTrue(service.confirmCode(email, purpose, reissuedCode, memberId).verified());
  }

  @Test
  @DisplayName("탈퇴 회원의 재설정 인증정보를 제거하고 이메일 발송 제한은 유지한다")
  void clearsPasswordResetInformationOnWithdrawal() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    String memberId = UUID.randomUUID().toString();
    EmailVerificationPurpose purpose = EmailVerificationPurpose.PASSWORD_RESET;

    String firstCode = service.issueCode(email, purpose, memberId);

    String resetToken =
        service.confirmCode(email, purpose, firstCode, memberId).verificationToken();

    String secondCode = service.issueCode(email, purpose, memberId);

    // when
    service.clearPasswordReset(email, memberId);

    // then
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> service.findPasswordResetMemberId(resetToken));

    assertThrows(
        EmailVerificationCodeExpiredException.class,
        () -> service.confirmCode(email, purpose, secondCode, memberId));

    assertEquals(
        "2", redisTemplate.opsForValue().get("auth:email-verification:send-count:" + email));

    assertTrue(
        Boolean.TRUE.equals(
            redisTemplate.hasKey("auth:email-verification:resend:PASSWORD_RESET:" + email)));
  }

  @Test
  @DisplayName("가입 인증 세대를 삭제하면 기존 가입 토큰과 미사용 인증번호가 모두 무효화된다")
  void revokesSignupProofs() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;
    String first = service.issueCode(email, purpose);
    String token = service.confirmCode(email, purpose, first).verificationToken();
    String oldCode = service.issueCode(email, purpose);

    // when
    signupProofService.revoke(MemberProvider.LOCAL, email);
    // 코드를 일부러 Redis에 남겨 세대 검증 자체가 동작하는지도 확인한다.
    signupProofService.acquire(MemberProvider.LOCAL, email);

    // then
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> service.validateVerificationToken(email, purpose, token));
    assertThrows(
        EmailVerificationCodeExpiredException.class,
        () -> service.confirmCode(email, purpose, oldCode));

    service.clearSignupVerification(email);
    assertEquals(
        "2", redisTemplate.opsForValue().get("auth:email-verification:send-count:" + email));
    redisTemplate.delete("auth:email-verification:resend:SIGNUP:" + email);
    String freshCode = service.issueCode(email, purpose);
    String freshToken = service.confirmCode(email, purpose, freshCode).verificationToken();
    service.validateVerificationToken(email, purpose, freshToken);
  }

  @Test
  @DisplayName("동일 Google 계정의 모든 기존 가입 토큰은 세대 무효화 후 거부된다")
  void revokesGoogleSignupTokens() {
    // given
    GoogleSignupTokenService google =
        new GoogleSignupTokenService(redisTemplate, new ObjectMapper(), signupProofService);

    String id = UUID.randomUUID().toString();
    GoogleIdentity identity = new GoogleIdentity(id, null, false);

    String first = google.issue(identity);
    String second = google.issue(identity);

    assertEquals(identity, google.getVerifiedIdentity(first));

    // when
    signupProofService.revoke(MemberProvider.GOOGLE, id);

    // then
    BusinessException firstException =
        assertThrows(BusinessException.class, () -> google.getVerifiedIdentity(first));

    BusinessException secondException =
        assertThrows(BusinessException.class, () -> google.getVerifiedIdentity(second));

    assertEquals(MemberErrorCode.GOOGLE_SIGNUP_TOKEN_INVALID, firstException.getErrorCode());

    assertEquals(MemberErrorCode.GOOGLE_SIGNUP_TOKEN_INVALID, secondException.getErrorCode());

    // 새 가입 토큰은 사용할 수 있지만 이전 토큰은 복구되지 않는다.
    assertEquals(identity, google.getVerifiedIdentity(google.issue(identity)));

    BusinessException revokedException =
        assertThrows(BusinessException.class, () -> google.getVerifiedIdentity(first));

    assertEquals(MemberErrorCode.GOOGLE_SIGNUP_TOKEN_INVALID, revokedException.getErrorCode());
  }

  @Test
  @DisplayName("Kakao 가입 인증 세대를 무효화해도 다른 가입 방식에는 영향을 주지 않는다")
  void revokesKakaoSignupTokensIndependently() {
    // given
    GoogleSignupTokenService google =
        new GoogleSignupTokenService(redisTemplate, new ObjectMapper(), signupProofService);
    KakaoSignupTokenService kakao =
        new KakaoSignupTokenService(redisTemplate, new ObjectMapper(), signupProofService);
    String id = UUID.randomUUID().toString();
    KakaoIdentity identity = new KakaoIdentity(id, null, false);
    String oldKakao = kakao.issue(identity);
    GoogleIdentity googleIdentity = new GoogleIdentity(id, null, false);
    String googleToken = google.issue(googleIdentity);

    // when
    signupProofService.revoke(MemberProvider.KAKAO, id);
    // then
    BusinessException exception =
        assertThrows(BusinessException.class, () -> kakao.getVerifiedIdentity(oldKakao));

    assertEquals(MemberErrorCode.KAKAO_SIGNUP_TOKEN_INVALID, exception.getErrorCode());
    assertEquals(googleIdentity, google.getVerifiedIdentity(googleToken));
    assertEquals(identity, kakao.getVerifiedIdentity(kakao.issue(identity)));
  }

  @Test
  @DisplayName("3회 오입력 후 자동 재발급에 실패해도 기존 인증번호는 복구하지 않는다")
  void doesNotRestoreCodeWhenAutomaticReissueFails() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String suffix = "SIGNUP:" + email;
    String prefix = "auth:email-verification:";

    String originalCode = service.issueCode(email, purpose);
    String invalidCode = originalCode.equals("000000") ? "000001" : "000000";

    // 최초 두 번의 인증번호 입력 실패
    for (int attempt = 0; attempt < 2; attempt++) {
      assertThrows(
          InvalidEmailVerificationCodeException.class,
          () -> service.confirmCode(email, purpose, invalidCode));
    }

    // 자동 재발급 중 외부 이메일 발송 실패
    doThrow(new IllegalStateException("Resend 발송 실패"))
        .when(resendEmailClient)
        .sendVerificationCode(eq(email), anyString());

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class, () -> service.confirmCode(email, purpose, invalidCode));

    // then
    assertEquals(MemberErrorCode.EMAIL_DELIVERY_FAILED, exception.getErrorCode());

    // 기존 인증번호와 입력 실패 기록은 복구하지 않는다.
    assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(prefix + "code:" + suffix)));
    assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(prefix + "attempt:" + suffix)));
    assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(prefix + "pending:" + suffix)));

    // 실패한 발송 시도도 발송 횟수에 포함한다.
    assertEquals("2", redisTemplate.opsForValue().get(prefix + "send-count:" + email));

    // 이전 인증번호는 더 이상 사용할 수 없다.
    assertThrows(
        EmailVerificationCodeExpiredException.class,
        () -> service.confirmCode(email, purpose, originalCode));
  }

  @Test
  @DisplayName("재설정 인증번호 확인과 탈퇴 인증정보 정리가 동시에 진행되어도 토큰이 남지 않는다")
  void clearsResetTokenDuringConcurrentVerification() throws Exception {
    // given
    String email = UUID.randomUUID() + "@test.com";
    String memberId = UUID.randomUUID().toString();

    EmailVerificationPurpose purpose = EmailVerificationPurpose.PASSWORD_RESET;

    String code = service.issueCode(email, purpose, memberId);

    CountDownLatch start = new CountDownLatch(1);

    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {

      Future<EmailVerificationConfirmResult> confirmation =
          executor.submit(
              () -> {
                assertTrue(start.await(10, TimeUnit.SECONDS));

                try {
                  return service.confirmCode(email, purpose, code, memberId);
                } catch (EmailVerificationCodeExpiredException exception) {
                  // 탈퇴 인증정보 정리가 먼저 완료된 경우이다.
                  return null;
                }
              });

      Future<?> withdrawal =
          executor.submit(
              () -> {
                assertTrue(start.await(10, TimeUnit.SECONDS));

                service.clearPasswordReset(email, memberId);
                return null;
              });

      // when
      start.countDown();

      EmailVerificationConfirmResult result = confirmation.get(20, TimeUnit.SECONDS);

      withdrawal.get(20, TimeUnit.SECONDS);

      // then: 회원별 최신 재설정 토큰이 남아 있지 않아야 한다.
      assertFalse(
          Boolean.TRUE.equals(
              redisTemplate.hasKey("auth:email-verification:reset-token:" + memberId)));

      // 확인이 먼저 성공했더라도 발급된 토큰은 사용할 수 없다.
      if (result != null) {
        assertTrue(result.verified());

        assertThrows(
            InvalidEmailVerificationTokenException.class,
            () -> service.findPasswordResetMemberId(result.verificationToken()));
      }
    }
  }

  @Test
  @DisplayName("기존 번호 무효화 직후 일반 재발송이 들어와도 자동 재발급 선점 상태를 유지한다")
  void reservesAutomaticReissueBeforeConcurrentResend() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String suffix = "SIGNUP:" + email;
    String prefix = "auth:email-verification:";
    String codeKey = prefix + "code:" + suffix;
    String attemptKey = prefix + "attempt:" + suffix;
    String resendKey = prefix + "resend:" + suffix;
    String pendingKey = prefix + "pending:" + suffix;

    String originalCode = service.issueCode(email, purpose);
    String invalidCode = originalCode.equals("000000") ? "000001" : "000000";

    String codePrefix = signupProofService.current(MemberProvider.LOCAL, email) + ":";

    for (int attempt = 0; attempt < 2; attempt++) {
      assertThrows(
          InvalidEmailVerificationCodeException.class,
          () -> service.confirmCode(email, purpose, invalidCode));
    }

    // 일반 재발송이 가능한 시점을 재현한다.
    redisTemplate.delete(resendKey);

    // 인증번호 검증 Lua 실행 직후, 자동 재발급 메서드 실행 전에
    // 일반 재발송 요청이 들어오는 상황을 재현한다.
    doAnswer(
            invocation -> {
              Long result = (Long) invocation.callRealMethod();

              assertEquals(Long.valueOf(-3L), result);

              assertTrue(Boolean.TRUE.equals(redisTemplate.hasKey(pendingKey)));

              assertThrows(
                  EmailVerificationResendTooSoonException.class,
                  () -> service.issueCode(email, purpose));

              return result;
            })
        .when(redisTemplate)
        .execute(
            any(),
            eq(List.of(codeKey, attemptKey, resendKey, pendingKey)),
            eq(invalidCode),
            eq("3"),
            eq(codePrefix),
            anyString(),
            eq("120000"),
            eq(codePrefix + originalCode));

    // when
    EmailVerificationConfirmResult result = service.confirmCode(email, purpose, invalidCode);

    // then
    assertFalse(result.verified());

    String storedCode = redisTemplate.opsForValue().get(codeKey);

    assertNotNull(storedCode);
    assertNotEquals(codePrefix + originalCode, storedCode);

    // 최초 발송과 자동 재발급만 집계되어야 한다.
    assertEquals("2", redisTemplate.opsForValue().get(prefix + "send-count:" + email));

    assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(pendingKey)));
    assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(attemptKey)));
  }

  @Test
  @DisplayName("일반 재발송이 진행 중이면 3회 오입력으로 자동 재발급을 중복 실행하지 않는다")
  void preservesPendingResendAfterThreeInvalidAttempts() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String suffix = "SIGNUP:" + email;
    String prefix = "auth:email-verification:";

    String originalCode = service.issueCode(email, purpose);
    String invalidCode = originalCode.equals("000000") ? "000001" : "000000";

    for (int attempt = 0; attempt < 2; attempt++) {
      assertThrows(
          InvalidEmailVerificationCodeException.class,
          () -> service.confirmCode(email, purpose, invalidCode));
    }

    redisTemplate.delete(prefix + "resend:" + suffix);

    // 일반 재발송 진행 중 세 번째 인증번호 입력 실패를 재현한다.
    doAnswer(
            invocation -> {
              String pendingRequestId =
                  redisTemplate.opsForValue().get(prefix + "pending:" + suffix);

              assertNotNull(pendingRequestId);

              assertThrows(
                  EmailVerificationResendTooSoonException.class,
                  () -> service.confirmCode(email, purpose, invalidCode));

              // 진행 중인 일반 재발송 요청의 소유권이 유지되어야 한다.
              assertEquals(
                  pendingRequestId, redisTemplate.opsForValue().get(prefix + "pending:" + suffix));

              // 세 번 틀린 기존 번호는 무효화되어야 한다.
              assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(prefix + "code:" + suffix)));

              return null;
            })
        .when(resendEmailClient)
        .sendVerificationCode(eq(email), anyString());

    // when
    String newCode = service.issueCode(email, purpose);

    // then
    String codePrefix = signupProofService.current(MemberProvider.LOCAL, email) + ":";

    assertNotEquals(originalCode, newCode);

    assertEquals(codePrefix + newCode, redisTemplate.opsForValue().get(prefix + "code:" + suffix));

    assertEquals("2", redisTemplate.opsForValue().get(prefix + "send-count:" + email));

    assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(prefix + "pending:" + suffix)));
  }

  @Test
  @DisplayName("검증 도중 인증번호가 교체되면 새 번호의 실패 횟수를 변경하지 않는다")
  void doesNotCountFailureAgainstReplacedCode() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String suffix = "SIGNUP:" + email;
    String prefix = "auth:email-verification:";
    String codeKey = prefix + "code:" + suffix;
    String attemptKey = prefix + "attempt:" + suffix;
    String resendKey = prefix + "resend:" + suffix;
    String pendingKey = prefix + "pending:" + suffix;

    String originalCode = service.issueCode(email, purpose);

    String codePrefix = signupProofService.current(MemberProvider.LOCAL, email) + ":";

    redisTemplate.delete(resendKey);

    // 기존 번호 조회 직후, 검증 Lua 실행 전에 새 번호를 발급한다.
    doAnswer(
            invocation -> {
              service.issueCode(email, purpose);
              return invocation.callRealMethod();
            })
        .when(redisTemplate)
        .execute(
            any(),
            eq(List.of(codeKey, attemptKey, resendKey, pendingKey)),
            eq(originalCode),
            eq("3"),
            eq(codePrefix),
            anyString(),
            eq("120000"),
            eq(codePrefix + originalCode));

    // when
    assertThrows(
        EmailVerificationCodeExpiredException.class,
        () -> service.confirmCode(email, purpose, originalCode));

    // then
    String storedCode = redisTemplate.opsForValue().get(codeKey);

    assertNotNull(storedCode);
    assertNotEquals(codePrefix + originalCode, storedCode);

    // 이전 번호에 대한 검증 요청이 새 번호의 실패 기록을 변경하지 않는다.
    assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(attemptKey)));
  }

  @Test
  @DisplayName("비밀번호 재설정 자동 재발급 중 탈퇴 인증정보를 정리하면 새 번호를 활성화하지 않는다")
  void doesNotActivateReissuedCodeAfterWithdrawal() {
    // given
    String email = UUID.randomUUID() + "@test.com";
    String memberId = UUID.randomUUID().toString();

    EmailVerificationPurpose purpose = EmailVerificationPurpose.PASSWORD_RESET;

    String prefix = "auth:email-verification:";
    String suffix = "PASSWORD_RESET:" + email;

    String originalCode = service.issueCode(email, purpose, memberId);
    String invalidCode = originalCode.equals("000000") ? "000001" : "000000";

    for (int attempt = 0; attempt < 2; attempt++) {
      assertThrows(
          InvalidEmailVerificationCodeException.class,
          () -> service.confirmCode(email, purpose, invalidCode, memberId));
    }

    // 자동 재발급 이메일 발송 중 탈퇴로 인증정보가 정리되는 상황
    doAnswer(
            invocation -> {
              service.clearPasswordReset(email, memberId);
              return null;
            })
        .when(resendEmailClient)
        .sendVerificationCode(eq(email), anyString());

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () -> service.confirmCode(email, purpose, invalidCode, memberId));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_ACTIVATION_FAILED, exception.getErrorCode());

    assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(prefix + "code:" + suffix)));

    assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(prefix + "attempt:" + suffix)));

    assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(prefix + "pending:" + suffix)));

    assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey(prefix + "reset-token:" + memberId)));

    // 탈퇴하더라도 기존 발송 횟수 기록은 유지한다.
    assertEquals("2", redisTemplate.opsForValue().get(prefix + "send-count:" + email));
  }
}
