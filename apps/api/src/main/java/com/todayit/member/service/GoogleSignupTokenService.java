package com.todayit.member.service;

import com.todayit.common.exception.BusinessException;
import com.todayit.member.client.external.GoogleIdentity;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.MemberErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** 신규 Google 사용자의 회원가입용 임시 토큰을 관리한다. */
@Service
public class GoogleSignupTokenService {

  private static final int TOKEN_BYTE_LENGTH = 32;
  private static final Duration TOKEN_TTL = Duration.ofMinutes(30);
  private static final String TOKEN_KEY_PREFIX = "auth:oauth-signup:google:";

  private final StringRedisTemplate redisTemplate;
  private final ObjectMapper objectMapper;
  private final SecureRandom secureRandom = new SecureRandom();
  private final SignupProofService signupProofService;

  /**
   * 임시 토큰 저장에 필요한 객체를 주입받는다.
   *
   * @param redisTemplate Redis 접근 객체
   * @param objectMapper Google 인증정보 직렬화 객체
   * @param signupProofService 가입 인증 세대 관리 서비스
   */
  public GoogleSignupTokenService(
      StringRedisTemplate redisTemplate,
      ObjectMapper objectMapper,
      SignupProofService signupProofService) {

    this.redisTemplate = redisTemplate;
    this.objectMapper = objectMapper;
    this.signupProofService = signupProofService;
  }

  /**
   * 신규 Google 사용자에게 회원가입용 임시 토큰을 발급한다.
   *
   * <p>토큰 원문은 Redis에 저장하지 않고 해시값을 Key로 사용한다. Google 계정 정보는 JSON으로 저장하며 30분 후 자동 만료된다.
   *
   * <p>발급 당시의 가입 인증 세대를 함께 저장하며, 회원 탈퇴로 인증 세대가 변경된 경우 기존 토큰은 사용할 수 없다.
   *
   * @param identity 검증된 Google 계정 정보
   * @return 회원가입용 임시 토큰 원문
   * @throws IllegalArgumentException Google 계정 정보가 유효하지 않은 경우
   * @throws IllegalStateException 토큰 생성 또는 정보 직렬화에 실패한 경우
   */
  public String issue(GoogleIdentity identity) {
    // Google 계정 고유 ID 검증
    if (!isValidIdentity(identity)) {
      throw new IllegalArgumentException("유효한 Google 인증 정보가 필요합니다.");
    }

    String generation =
        signupProofService.acquire(MemberProvider.GOOGLE, identity.providerUserId());

    byte[] tokenBytes = new byte[TOKEN_BYTE_LENGTH];
    secureRandom.nextBytes(tokenBytes);

    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);

    String redisKey = keyOf(token);

    String payload;

    try {
      // Google 고유 ID만 Redis에 저장
      GoogleIdentity signupIdentity = new GoogleIdentity(identity.providerUserId(), null, false);

      payload = objectMapper.writeValueAsString(signupIdentity);
    } catch (JacksonException exception) {
      throw new IllegalStateException("Google 회원가입 정보 직렬화에 실패했습니다.", exception);
    }

    redisTemplate.opsForValue().set(redisKey, generation + "\n" + payload, TOKEN_TTL);

    return token;
  }

  /**
   * Google 회원가입용 임시 토큰과 발급 세대를 검증한다.
   *
   * <p>실제 회원가입이 완료되기 전에는 토큰을 삭제하지 않는다.
   *
   * @param signupToken Google 회원가입 임시 토큰
   * @return 검증된 Google 사용자 정보
   * @throws BusinessException 토큰이 만료되었거나 유효하지 않은 경우
   */
  public GoogleIdentity getVerifiedIdentity(String signupToken) {

    String redisKey = keyOf(signupToken);
    String payload = redisTemplate.opsForValue().get(redisKey);

    if (payload == null || payload.isBlank()) {
      throw new BusinessException(MemberErrorCode.GOOGLE_SIGNUP_TOKEN_INVALID);
    }

    int separator = payload.indexOf('\n');

    if (separator <= 0) {
      throw new BusinessException(MemberErrorCode.GOOGLE_SIGNUP_TOKEN_INVALID);
    }

    String generation = payload.substring(0, separator);
    GoogleIdentity identity;

    try {
      identity = objectMapper.readValue(payload.substring(separator + 1), GoogleIdentity.class);

    } catch (JacksonException exception) {
      throw new BusinessException(MemberErrorCode.GOOGLE_SIGNUP_TOKEN_INVALID);
    }

    if (!isValidIdentity(identity)
        || !generation.equals(
            signupProofService.current(MemberProvider.GOOGLE, identity.providerUserId()))) {

      throw new BusinessException(MemberErrorCode.GOOGLE_SIGNUP_TOKEN_INVALID);
    }

    return new GoogleIdentity(identity.providerUserId(), null, false);
  }

  /**
   * 회원가입에 사용한 Google 임시 토큰을 무효화한다.
   *
   * <p>회원 DB 트랜잭션이 성공한 뒤 호출해야 한다.
   *
   * @param signupToken 무효화할 Google 회원가입용 임시 토큰
   */
  public void invalidate(String signupToken) {

    // 가입 완료 후 기존 임시 토큰을 사용할 수 없도록 삭제
    redisTemplate.delete(keyOf(signupToken));
  }

  /**
   * 회원가입 토큰을 검증하고 Redis Key로 변환한다.
   *
   * @param token 회원가입 임시 토큰 원문
   * @return SHA-256 해시값이 포함된 Redis Key
   * @throws BusinessException 토큰 형식이 유효하지 않은 경우
   */
  private String keyOf(String token) {

    // 기존 issue()가 발급하는 토큰은 Base64URL 43자리 문자열
    if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
      throw new BusinessException(MemberErrorCode.GOOGLE_SIGNUP_TOKEN_INVALID);
    }

    return TOKEN_KEY_PREFIX + hash(token);
  }

  /**
   * 토큰을 SHA-256 해시로 변환한다.
   *
   * @param token 해시할 토큰
   * @return URL-safe Base64 형식의 해시
   * @throws IllegalStateException SHA-256 알고리즘을 사용할 수 없는 경우
   */
  private String hash(String token) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");

      byte[] hashed = digest.digest(token.getBytes(StandardCharsets.UTF_8));

      return Base64.getUrlEncoder().withoutPadding().encodeToString(hashed);
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("회원가입 토큰 해시 생성에 실패했습니다.", exception);
    }
  }

  /**
   * Google 사용자 고유 ID가 유효한지 확인한다.
   *
   * @param identity Google 사용자 정보
   * @return 고유 ID가 유효하면 true
   */
  private boolean isValidIdentity(GoogleIdentity identity) {
    return identity != null
        && identity.providerUserId() != null
        && !identity.providerUserId().isBlank()
        && identity.providerUserId().length() <= 255;
  }
}
