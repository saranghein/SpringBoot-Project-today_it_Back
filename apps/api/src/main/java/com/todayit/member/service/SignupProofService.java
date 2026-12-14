package com.todayit.member.service;

import com.todayit.member.entity.MemberProvider;
import com.todayit.member.util.EmailNormalizer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

/** 가입 인증정보의 발급 세대와 무효화를 관리한다. */
@Service
public class SignupProofService {

  private static final String KEY_PREFIX = "auth:signup-proof:";
  private static final Duration GENERATION_TTL = Duration.ofHours(2);

  /**
   * 현재 가입 인증 세대를 조회하거나 새로 생성한다.
   *
   * <p>기존 세대가 있으면 유효시간만 갱신한다.
   */
  private static final RedisScript<String> ACQUIRE_SCRIPT =
      RedisScript.of(
          """
                    local generation = redis.call('GET', KEYS[1])

                    if generation then
                      redis.call('PEXPIRE', KEYS[1], ARGV[2])
                      return generation
                    end

                    redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])
                    return ARGV[1]
                    """,
          String.class);

  private final StringRedisTemplate redisTemplate;

  /**
   * 가입 인증 세대 저장소를 주입받는다.
   *
   * @param redisTemplate 문자열 기반 Redis 접근 객체
   */
  public SignupProofService(StringRedisTemplate redisTemplate) {
    this.redisTemplate = redisTemplate;
  }

  /**
   * 가입 인증정보 발급에 사용할 세대를 확보한다.
   *
   * @param provider 가입 방식
   * @param identifier 이메일 또는 소셜 계정 식별자
   * @return 현재 가입 인증 세대
   * @throws IllegalStateException 인증 세대를 확보하지 못한 경우
   */
  public String acquire(MemberProvider provider, String identifier) {
    String generation =
        redisTemplate.execute(
            ACQUIRE_SCRIPT,
            List.of(keyOf(provider, identifier)),
            UUID.randomUUID().toString(),
            String.valueOf(GENERATION_TTL.toMillis()));

    if (generation == null) {
      throw new IllegalStateException("가입 인증정보를 생성할 수 없습니다.");
    }

    return generation;
  }

  /**
   * 기존 가입 인증 세대의 유효시간을 갱신하고 조회한다.
   *
   * @param provider 가입 방식
   * @param identifier 계정 식별자
   * @return 현재 인증 세대, 존재하지 않으면 null
   */
  public String refresh(MemberProvider provider, String identifier) {
    return redisTemplate.opsForValue().getAndExpire(keyOf(provider, identifier), GENERATION_TTL);
  }

  /**
   * 현재 유효한 가입 인증 세대를 조회한다.
   *
   * @param provider 가입 방식
   * @param identifier 계정 식별자
   * @return 현재 인증 세대, 존재하지 않으면 null
   */
  public String current(MemberProvider provider, String identifier) {
    return redisTemplate.opsForValue().get(keyOf(provider, identifier));
  }

  /**
   * 기존 가입 인증 세대를 무효화한다.
   *
   * @param provider 가입 방식
   * @param identifier 계정 식별자
   */
  public void revoke(MemberProvider provider, String identifier) {
    redisTemplate.delete(keyOf(provider, identifier));
  }

  /**
   * 계정 식별자를 해싱하여 Redis Key를 생성한다.
   *
   * @param provider 가입 방식
   * @param identifier 계정 식별자
   * @return 가입 인증 세대 Redis Key
   */
  private String keyOf(MemberProvider provider, String identifier) {
    String normalizedIdentifier =
        provider == MemberProvider.LOCAL ? EmailNormalizer.normalize(identifier) : identifier;

    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256")
              .digest(
                  (provider.name() + ":" + normalizedIdentifier).getBytes(StandardCharsets.UTF_8));

      return KEY_PREFIX + HexFormat.of().formatHex(hash);

    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("가입 인증 식별자 해시 생성에 실패했습니다.", exception);
    }
  }
}
