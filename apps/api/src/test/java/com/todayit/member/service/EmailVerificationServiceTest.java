package com.todayit.member.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

@ExtendWith(MockitoExtension.class)
public class EmailVerificationServiceTest {

  private static final String MEMBER_ID = "member-1";

  @Mock private StringRedisTemplate redisTemplate;
  @Mock private ValueOperations<String, String> valueOperations;
  @Mock private ResendEmailClient resendEmailClient;
  @Mock private SignupProofService signupProofService;
  private static final String GENERATION = "test-generation";
  private EmailVerificationService emailVerificationService;

  private void mockSendLimitResult(
      String email, EmailVerificationPurpose purpose, boolean checkCooldown, long result) {

    String keySuffix = purpose.name() + ":" + email;

    when(redisTemplate.execute(
            any(),
            eq(
                List.of(
                    "auth:email-verification:send-count:" + email,
                    "auth:email-verification:send-block:" + email,
                    "auth:email-verification:resend:" + keySuffix)),
            eq("600000"),
            eq("5"),
            eq("1800000"),
            eq("60000"),
            eq(checkCooldown ? "1" : "0")))
        .thenReturn(result);
  }

  private void mockCodeActivation(String email, EmailVerificationPurpose purpose) {
    String keySuffix = purpose.name() + ":" + email;

    when(redisTemplate.execute(
            any(),
            eq(
                List.of(
                    "auth:email-verification:code:" + keySuffix,
                    "auth:email-verification:attempt:" + keySuffix,
                    "auth:email-verification:pending:" + keySuffix)),
            anyString(),
            eq("1800000"),
            anyString()))
        .thenReturn(1L);
  }

  /**
   * 인증번호 검증 Lua 스크립트의 반환값을 설정한다.
   *
   * @param email 인증 대상 이메일
   * @param purpose 인증 목적
   * @param submittedCode 제출한 인증번호
   * @param result Lua 스크립트 결과
   */
  private void mockVerificationResult(
      String email, EmailVerificationPurpose purpose, String submittedCode, long result) {

    String suffix = purpose.name() + ":" + email;

    when(redisTemplate.execute(
            any(),
            eq(
                List.of(
                    "auth:email-verification:code:" + suffix,
                    "auth:email-verification:attempt:" + suffix,
                    "auth:email-verification:resend:" + suffix,
                    "auth:email-verification:pending:" + suffix)),
            eq(submittedCode),
            eq("3"),
            eq(GENERATION + ":"),
            anyString(),
            eq("120000"),
            anyString()))
        .thenReturn(result);
  }

  @BeforeEach
  void setUp() {
    lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    lenient()
        .when(signupProofService.acquire(eq(MemberProvider.LOCAL), anyString()))
        .thenReturn(GENERATION);
    lenient()
        .when(signupProofService.refresh(eq(MemberProvider.LOCAL), anyString()))
        .thenReturn(GENERATION);
    lenient()
        .when(signupProofService.current(eq(MemberProvider.LOCAL), anyString()))
        .thenReturn(GENERATION);

    // 인증번호 발급 진행 상태 선점에 성공한 상황
    lenient()
        .when(
            valueOperations.setIfAbsent(
                startsWith("auth:email-verification:pending:"),
                anyString(),
                eq(Duration.ofMinutes(2))))
        .thenReturn(true);

    emailVerificationService =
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

  @Test
  @DisplayName("이메일 인증번호를 발급하면 가입 인증 세대와 6자리 번호를 30분 동안 저장한다")
  void issuesVerificationCode() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String codeKey = "auth:email-verification:code:SIGNUP:test@test.com";

    String attemptKey = "auth:email-verification:attempt:SIGNUP:test@test.com";

    mockSendLimitResult(email, purpose, true, 1L);

    mockCodeActivation(email, purpose);

    // when
    String verificationCode = emailVerificationService.issueCode(email, purpose);

    // then
    assertEquals(6, verificationCode.length());
    assertTrue(verificationCode.matches("\\d{6}"));

    verify(redisTemplate)
        .execute(
            any(),
            eq(
                List.of(
                    codeKey, attemptKey, "auth:email-verification:pending:SIGNUP:test@test.com")),
            eq(GENERATION + ":" + verificationCode),
            eq("1800000"),
            anyString());

    verify(resendEmailClient).sendVerificationCode(email, verificationCode);
  }

  @Test
  @DisplayName("재발송 대기 시간이 지나지 않으면 인증번호를 다시 발급하지 않는다")
  void rejectsRequestDuringResendCooldown() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    // Lua 스크립트에서 1분 재발송 제한 확인
    mockSendLimitResult(email, purpose, true, -2L);

    // when
    EmailVerificationResendTooSoonException exception =
        assertThrows(
            EmailVerificationResendTooSoonException.class,
            () -> emailVerificationService.issueCode(email, purpose));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_RESEND_TOO_SOON, exception.getErrorCode());

    verify(valueOperations, never()).set(anyString(), anyString(), eq(Duration.ofMinutes(30)));

    verify(resendEmailClient, never()).sendVerificationCode(anyString(), anyString());
  }

  @Test
  @DisplayName("올바른 인증번호를 입력하면 이메일 인증 토큰을 발급한다")
  void confirmsValidVerificationCode() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;
    String verificationCode = "123456";

    String keySuffix = "SIGNUP:" + email;
    String codeKey = "auth:email-verification:code:" + keySuffix;
    String attemptKey = "auth:email-verification:attempt:" + keySuffix;
    String resendKey = "auth:email-verification:resend:" + keySuffix;
    String pendingKey = "auth:email-verification:pending:" + keySuffix;

    when(valueOperations.get(codeKey)).thenReturn(GENERATION + ":" + verificationCode);

    // Lua에서 인증 성공(-1)을 반환
    mockVerificationResult(email, purpose, verificationCode, -1L);

    // when
    EmailVerificationConfirmResult result =
        emailVerificationService.confirmCode(email, purpose, verificationCode);

    // then
    assertTrue(result.verified());
    assertNotNull(result.verificationToken());

    String tokenKey = "auth:email-verification:token:" + result.verificationToken();

    verify(redisTemplate)
        .execute(
            any(),
            eq(List.of(codeKey, attemptKey, resendKey, pendingKey)),
            eq(verificationCode),
            eq("3"),
            eq(GENERATION + ":"),
            anyString(),
            eq("120000"),
            eq(GENERATION + ":" + verificationCode));

    verify(valueOperations).set(tokenKey, GENERATION + ":" + keySuffix, Duration.ofMinutes(30));
  }

  @Test
  @DisplayName("저장된 인증번호가 없으면 만료된 인증번호로 처리한다")
  void rejectsExpiredVerificationCode() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    // Lua에서 인증번호 없음(-2)을 반환
    mockVerificationResult(email, purpose, "123456", -2L);

    // when
    EmailVerificationCodeExpiredException exception =
        assertThrows(
            EmailVerificationCodeExpiredException.class,
            () -> emailVerificationService.confirmCode(email, purpose, "123456"));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_CODE_EXPIRED, exception.getErrorCode());
  }

  @Test
  @DisplayName("잘못된 인증번호를 입력하면 실패 횟수를 증가시킨다")
  void incrementsFailureCountForInvalidCode() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String codeKey = "auth:email-verification:code:SIGNUP:" + email;

    when(valueOperations.get(codeKey)).thenReturn(GENERATION + ":123456");

    // 첫 번째 인증 실패
    mockVerificationResult(email, purpose, "999999", 1L);

    // when
    InvalidEmailVerificationCodeException exception =
        assertThrows(
            InvalidEmailVerificationCodeException.class,
            () -> emailVerificationService.confirmCode(email, purpose, "999999"));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_CODE_INVALID, exception.getErrorCode());
    assertEquals(1L, exception.getDetails().get("failureCount"));
    assertEquals(3L, exception.getDetails().get("maxFailureCount"));
  }

  @Test
  @DisplayName("인증번호를 세 번 틀리면 새 인증번호를 발급하고 실패 횟수를 초기화한다")
  void reissuesCodeAfterThreeFailures() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String keySuffix = "SIGNUP:" + email;
    String codeKey = "auth:email-verification:code:" + keySuffix;
    String attemptKey = "auth:email-verification:attempt:" + keySuffix;
    String pendingKey = "auth:email-verification:pending:" + keySuffix;

    when(valueOperations.get(codeKey)).thenReturn(GENERATION + ":123456");

    // 세 번째 인증 실패로 자동 재발급 필요
    mockVerificationResult(email, purpose, "999999", -3L);

    // 자동 재발급은 1분 재발송 대기시간 검사 생략
    mockSendLimitResult(email, purpose, false, 2L);

    // 새 인증번호 활성화 성공
    mockCodeActivation(email, purpose);

    // when
    EmailVerificationConfirmResult result =
        emailVerificationService.confirmCode(email, purpose, "999999");

    // then
    assertFalse(result.verified());
    assertNull(result.verificationToken());

    // 활성화 스크립트에 전달된 새 인증번호 확인
    ArgumentCaptor<String> codeCaptor = ArgumentCaptor.forClass(String.class);

    verify(redisTemplate)
        .execute(
            any(),
            eq(List.of(codeKey, attemptKey, pendingKey)),
            codeCaptor.capture(),
            eq("1800000"),
            anyString());

    assertTrue(codeCaptor.getValue().startsWith(GENERATION + ":"));
    String reissuedCode = codeCaptor.getValue().substring(GENERATION.length() + 1);

    assertTrue(reissuedCode.matches("[0-9]{6}"));
    assertFalse("123456".equals(reissuedCode));

    verify(resendEmailClient).sendVerificationCode(email, reissuedCode);

    // 검증 Lua에서 이미 발급 진행 상태를 선점했으므로 다시 선점하지 않는다.
    verify(valueOperations, never())
        .setIfAbsent(eq(pendingKey), anyString(), eq(Duration.ofMinutes(2)));
  }

  @Test
  @DisplayName("3회 실패 시 발송 제한 중이어도 기존 인증번호를 무효화한다")
  void invalidatesCodeAfterThreeFailuresWhenSendBlocked() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String codeKey = "auth:email-verification:code:SIGNUP:" + email;

    when(valueOperations.get(codeKey)).thenReturn(GENERATION + ":123456");

    // 세 번째 실패로 기존 인증번호 무효화
    mockVerificationResult(email, purpose, "999999", -3L);

    // 발송 횟수 제한에 걸린 상황
    mockSendLimitResult(email, purpose, false, -1L);

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () -> emailVerificationService.confirmCode(email, purpose, "999999"));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_SEND_LIMIT_EXCEEDED, exception.getErrorCode());

    // 발송 제한 상태에서는 새 이메일을 발송하지 않음
    verify(resendEmailClient, never()).sendVerificationCode(anyString(), anyString());
  }

  @Test
  @DisplayName("이메일과 인증 목적이 일치하는 인증 토큰은 검증에 성공한다")
  void validatesVerificationToken() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;
    String verificationToken = "verification-token";

    String tokenKey = "auth:email-verification:token:" + verificationToken;

    when(valueOperations.get(tokenKey)).thenReturn(GENERATION + ":SIGNUP:test@test.com");

    // when
    emailVerificationService.validateVerificationToken(email, purpose, verificationToken);

    // then
    verify(valueOperations).get(tokenKey);
  }

  @Test
  @DisplayName("존재하지 않거나 만료된 인증 토큰은 검증에 실패한다")
  void rejectsExpiredVerificationToken() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;
    String verificationToken = "expired-token";

    String tokenKey = "auth:email-verification:token:" + verificationToken;

    when(valueOperations.get(tokenKey)).thenReturn(null);

    // when
    InvalidEmailVerificationTokenException exception =
        assertThrows(
            InvalidEmailVerificationTokenException.class,
            () ->
                emailVerificationService.validateVerificationToken(
                    email, purpose, verificationToken));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_TOKEN_INVALID, exception.getErrorCode());
  }

  @Test
  @DisplayName("다른 이메일로 발급된 인증 토큰은 검증에 실패한다")
  void rejectsVerificationTokenForDifferentEmail() {
    // given
    String email = "other@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;
    String verificationToken = "verification-token";

    String tokenKey = "auth:email-verification:token:" + verificationToken;

    when(valueOperations.get(tokenKey)).thenReturn(GENERATION + ":SIGNUP:test@test.com");

    // when
    InvalidEmailVerificationTokenException exception =
        assertThrows(
            InvalidEmailVerificationTokenException.class,
            () ->
                emailVerificationService.validateVerificationToken(
                    email, purpose, verificationToken));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_TOKEN_INVALID, exception.getErrorCode());
  }

  @Test
  @DisplayName("이미 사용된 인증번호로는 인증 토큰을 다시 발급할 수 없다")
  void rejectsAlreadyConsumedVerificationCode() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;
    String verificationCode = "123456";

    // 이미 소비된 인증번호이므로 Lua에서 -2 반환
    mockVerificationResult(email, purpose, verificationCode, -2L);

    // when
    EmailVerificationCodeExpiredException exception =
        assertThrows(
            EmailVerificationCodeExpiredException.class,
            () -> emailVerificationService.confirmCode(email, purpose, verificationCode));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_CODE_EXPIRED, exception.getErrorCode());
  }

  @Test
  @DisplayName("발송 횟수 제한에 도달하면 인증메일을 추가로 발송하지 않는다")
  void rejectsEmailSendWhenLimitExceeded() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    // Lua 스크립트에서 30분 발송 제한 확인
    mockSendLimitResult(email, purpose, true, -1L);

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class, () -> emailVerificationService.issueCode(email, purpose));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_SEND_LIMIT_EXCEEDED, exception.getErrorCode());

    verify(resendEmailClient, never()).sendVerificationCode(anyString(), anyString());
  }

  @Test
  @DisplayName("PASSWORD_RESET 인증 성공 시 인증번호 소비와 최신 resetToken 발급을 함께 처리한다")
  void issuesPasswordResetToken() {
    // given
    String email = "test@test.com";
    String code = "123456";
    String suffix = "PASSWORD_RESET:" + email;
    String codeKey = "auth:email-verification:code:" + suffix;

    when(valueOperations.get(codeKey)).thenReturn(MEMBER_ID + ":" + code);

    when(redisTemplate.execute(
            any(),
            anyList(),
            eq(code),
            eq("3"),
            eq(MEMBER_ID + ":"),
            anyString(),
            eq("120000"),
            eq(MEMBER_ID + ":" + code),
            eq("auth:email-verification:token:"),
            eq("PASSWORD_RESET_MEMBER:" + MEMBER_ID),
            eq("1800000"),
            anyString()))
        .thenReturn(-1L);

    // when
    EmailVerificationConfirmResult result =
        emailVerificationService.confirmCode(
            email, EmailVerificationPurpose.PASSWORD_RESET, code, MEMBER_ID);

    // then
    assertTrue(result.verified());
    assertNotNull(result.verificationToken());

    verify(redisTemplate)
        .execute(
            any(),
            eq(
                List.of(
                    codeKey,
                    "auth:email-verification:attempt:" + suffix,
                    "auth:email-verification:resend:" + suffix,
                    "auth:email-verification:pending:" + suffix,
                    "auth:email-verification:reset-token:" + MEMBER_ID,
                    "auth:email-verification:token:" + result.verificationToken())),
            eq(code),
            eq("3"),
            eq(MEMBER_ID + ":"),
            anyString(),
            eq("120000"),
            eq(MEMBER_ID + ":" + code),
            eq("auth:email-verification:token:"),
            eq("PASSWORD_RESET_MEMBER:" + MEMBER_ID),
            eq("1800000"),
            eq(result.verificationToken()));
  }

  @Test
  @DisplayName("SIGNUP 토큰은 비밀번호 재설정에 사용할 수 없다")
  void rejectsSignupTokenForPasswordReset() {
    // given
    when(valueOperations.get("auth:email-verification:token:signup-token"))
        .thenReturn(GENERATION + ":SIGNUP:test@test.com");

    // when
    InvalidEmailVerificationTokenException exception =
        assertThrows(
            InvalidEmailVerificationTokenException.class,
            () -> emailVerificationService.findPasswordResetMemberId("signup-token"));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_TOKEN_INVALID, exception.getErrorCode());
  }

  @Test
  @DisplayName("사용한 resetToken은 재사용할 수 없다")
  void rejectsAlreadyConsumedResetToken() {
    // given
    String token = "reset-token";

    List<String> keys =
        List.of(
            "auth:email-verification:reset-token:" + MEMBER_ID,
            "auth:email-verification:token:" + token);

    when(redisTemplate.execute(
            any(), eq(keys), eq(token), eq("PASSWORD_RESET_MEMBER:" + MEMBER_ID)))
        .thenReturn(1L, 0L);

    emailVerificationService.consumePasswordResetToken(MEMBER_ID, token);

    // when & then
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> emailVerificationService.consumePasswordResetToken(MEMBER_ID, token));
  }

  @Test
  @DisplayName("기존 이메일 기반 재설정 토큰은 사용할 수 없다")
  void rejectsLegacyEmailBasedResetToken() {
    // given
    when(valueOperations.get("auth:email-verification:token:legacy-token"))
        .thenReturn("PASSWORD_RESET:test@test.com");

    // when & then
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> emailVerificationService.findPasswordResetMemberId("legacy-token"));
  }

  @Test
  @DisplayName("이전 세대의 가입 인증 토큰은 사용할 수 없다")
  void rejectsRevokedSignupVerificationToken() {
    // given
    when(valueOperations.get("auth:email-verification:token:old-token"))
        .thenReturn("old-generation:SIGNUP:test@test.com");
    // when & then
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () ->
            emailVerificationService.validateVerificationToken(
                "test@test.com", EmailVerificationPurpose.SIGNUP, "old-token"));
  }

  @Test
  @DisplayName("가입 인증 세대가 사라졌으면 인증번호를 소비하지 않는다")
  void rejectsCodeWithoutSignupGeneration() {
    // given
    when(signupProofService.refresh(MemberProvider.LOCAL, "test@test.com")).thenReturn(null);
    // when & then
    assertThrows(
        EmailVerificationCodeExpiredException.class,
        () ->
            emailVerificationService.confirmCode(
                "test@test.com", EmailVerificationPurpose.SIGNUP, "123456"));
  }

  @Test
  @DisplayName("다른 인증번호 발급 요청이 진행 중이면 자동 재발급을 중복 실행하지 않는다")
  void rejectsAutomaticReissueWhileIssuanceIsPending() {
    // given
    String email = "test@test.com";
    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String suffix = "SIGNUP:" + email;
    String codeKey = "auth:email-verification:code:" + suffix;
    String pendingKey = "auth:email-verification:pending:" + suffix;

    when(valueOperations.get(codeKey)).thenReturn(GENERATION + ":123456");

    // 기존 번호는 무효화했지만 다른 발급 요청이 진행 중인 상황
    mockVerificationResult(email, purpose, "999999", -4L);

    // when
    EmailVerificationResendTooSoonException exception =
        assertThrows(
            EmailVerificationResendTooSoonException.class,
            () -> emailVerificationService.confirmCode(email, purpose, "999999"));

    // then
    assertEquals(MemberErrorCode.EMAIL_VERIFICATION_RESEND_TOO_SOON, exception.getErrorCode());

    verify(resendEmailClient, never()).sendVerificationCode(anyString(), anyString());

    verify(valueOperations, never())
        .setIfAbsent(eq(pendingKey), anyString(), eq(Duration.ofMinutes(2)));
  }
}
