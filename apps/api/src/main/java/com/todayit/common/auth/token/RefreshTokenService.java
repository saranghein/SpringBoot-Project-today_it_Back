package com.todayit.common.auth.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

/**
 * Refresh Token과 로그인 세션의 생성, 회전, 조회 및 삭제를 관리한다.
 *
 * <p>로그인 세션 ID와 Refresh Token을 분리하여 관리한다. Refresh Token 갱신 시 기존 토큰은 무효화하지만 세션 ID는 유지하므로 사용자의 로그인
 * 세션이 불필요하게 종료되지 않는다.
 *
 * <p>Refresh Token 원문은 Redis에 저장하지 않고 SHA-256 해시값을 사용한다. 현재 정책에 따라 로그인 세션과 Refresh Token에는 별도의 TTL을
 * 설정하지 않는다.
 */
@Service
public class RefreshTokenService {
  private static final Logger LOG = LoggerFactory.getLogger(RefreshTokenService.class);

  // Refresh Token 생성에 사용하는 난수의 바이트 길이
  private static final int TOKEN_BYTE_LENGTH = 32;

  // 로그인 세션 정보: sessionId -> memberId
  private static final String SESSION_KEY_PREFIX = "auth:refresh:";

  // Refresh Token 조회 정보: tokenHash -> sessionId
  private static final String TOKEN_KEY_PREFIX = "auth:refresh:token:";

  // 세션별 현재 유효한 Refresh Token: sessionId -> tokenHash
  private static final String CURRENT_TOKEN_KEY_PREFIX = "auth:refresh:current:";

  // 회원별 로그인 세션 목록: memberId -> Set<sessionId>
  private static final String MEMBER_KEY_PREFIX = "auth:refresh:member:";

  /**
   * 로그인 세션과 최초 Refresh Token 정보를 원자적으로 저장하는 Lua 스크립트이다.
   *
   * <p>KEYS[1]: 로그인 세션 Key KEYS[2]: Refresh Token 조회 Key KEYS[3]: 현재 Refresh Token Key KEYS[4]: 회원별
   * 세션 목록 Key
   *
   * <p>ARGV[1]: 회원 ID ARGV[2]: 세션 ID ARGV[3]: Refresh Token 해시
   *
   * <p>반환값: 1(생성 성공), 0(Key 중복)
   */
  private static final RedisScript<Long> CREATE_SCRIPT =
      RedisScript.of(
          """
                  -- 동일한 세션 또는 토큰 정보가 이미 존재하면 생성하지 않음
                  if redis.call('EXISTS', KEYS[1]) == 1
                      or redis.call('EXISTS', KEYS[2]) == 1
                      or redis.call('EXISTS', KEYS[3]) == 1 then
                    return 0
                  end

                  -- 세션 ID에 회원 ID 연결
                  redis.call('SET', KEYS[1], ARGV[1])

                  -- Refresh Token 해시에 세션 ID 연결
                  redis.call('SET', KEYS[2], ARGV[2])

                  -- 세션에서 현재 유효한 Refresh Token 해시 저장
                  redis.call('SET', KEYS[3], ARGV[3])

                  -- 회원의 로그인 세션 목록에 신규 세션 추가
                  redis.call('SADD', KEYS[4], ARGV[2])

                  return 1
                  """,
          Long.class);

  /**
   * 기존 Refresh Token을 검증하고 새 토큰으로 교체하는 Lua 스크립트이다.
   *
   * <p>토큰 검증과 교체를 하나의 Redis 작업으로 처리하여 동일한 Refresh Token으로 동시에 여러 갱신 요청이 발생하는 경우 하나의 요청만 성공하도록 한다.
   *
   * <p>KEYS[1]: 로그인 세션 Key KEYS[2]: 현재 Refresh Token Key KEYS[3]: 기존 Refresh Token 조회 Key KEYS[4]:
   * 새로운 Refresh Token 조회 Key
   *
   * <p>ARGV[1]: 회원 ID ARGV[2]: 기존 Refresh Token 해시 ARGV[3]: 세션 ID ARGV[4]: 새로운 Refresh Token 해시
   *
   * <p>반환값: 1(회전 성공), 0(검증 실패 또는 동시 갱신 충돌)
   */
  private static final RedisScript<Long> ROTATE_SCRIPT =
      RedisScript.of(
          """
                  -- 요청 회원과 현재 로그인 세션의 소유자가 일치하는지 확인
                  if redis.call('GET', KEYS[1]) ~= ARGV[1]
                      -- 요청한 토큰이 현재 유효한 Refresh Token인지 확인
                      or redis.call('GET', KEYS[2]) ~= ARGV[2]
                      -- 기존 토큰이 현재 세션에 연결되어 있는지 확인
                      or redis.call('GET', KEYS[3]) ~= ARGV[3]
                      -- 새로운 토큰 해시가 이미 등록되어 있으면 거부
                      or redis.call('EXISTS', KEYS[4]) == 1 then
                    return 0
                  end

                  -- 기존 Refresh Token을 즉시 무효화
                  redis.call('DEL', KEYS[3])

                  -- 새 Refresh Token을 기존 세션 ID에 연결
                  redis.call('SET', KEYS[4], ARGV[3])

                  -- 현재 유효한 토큰 해시 갱신
                  redis.call('SET', KEYS[2], ARGV[4])

                  return 1
                  """,
          Long.class);

  /**
   * 현재 Refresh Token에 연결된 로그인 세션을 종료하는 Lua 스크립트이다.
   *
   * <p>회원과 토큰의 소유 관계를 검증한 뒤 세션 정보, 토큰 정보, 회원별 세션 목록을 함께 정리한다.
   *
   * <p>KEYS[1]: 로그인 세션 Key KEYS[2]: 현재 Refresh Token Key KEYS[3]: Refresh Token 조회 Key KEYS[4]: 회원별
   * 세션 목록 Key
   *
   * <p>ARGV[1]: 회원 ID ARGV[2]: Refresh Token 해시 ARGV[3]: 세션 ID
   *
   * <p>반환값: 1(삭제 성공), 0(검증 실패)
   */
  private static final RedisScript<Long> DELETE_SCRIPT =
      RedisScript.of(
          """
                  -- 해당 회원의 현재 Refresh Token인지 확인
                  if redis.call('GET', KEYS[1]) ~= ARGV[1]
                      or redis.call('GET', KEYS[2]) ~= ARGV[2]
                      or redis.call('GET', KEYS[3]) ~= ARGV[3] then
                    return 0
                  end

                  -- 현재 기기의 세션 및 토큰 정보 삭제
                  redis.call('DEL', KEYS[1], KEYS[2], KEYS[3])

                  -- 회원별 세션 목록에서 해당 세션 제거
                  redis.call('SREM', KEYS[4], ARGV[3])

                  return 1
                  """,
          Long.class);

  /**
   * 회원의 모든 로그인 세션을 삭제하는 Lua 스크립트이다.
   *
   * <p>회원 탈퇴처럼 모든 기기의 로그인을 종료해야 하는 상황에서 사용한다. 비밀번호 재설정은 기존 세션 유지 정책에 따라 이 스크립트를 호출하지 않는다.
   *
   * <p>KEYS[1]: 회원별 세션 목록 Key
   *
   * <p>ARGV[1]: 로그인 세션 Key prefix ARGV[2]: 현재 Refresh Token Key prefix ARGV[3]: Refresh Token 조회
   * Key prefix
   *
   * <p>반환값: 삭제 대상 세션 수
   */
  private static final RedisScript<Long> DELETE_ALL_SCRIPT =
      RedisScript.of(
          """
                  -- 회원에게 연결된 모든 로그인 세션 ID 조회
                  local sessions = redis.call('SMEMBERS', KEYS[1])

                  for _, sessionId in ipairs(sessions) do
                    -- 각 세션에 연결된 현재 Refresh Token 해시 조회
                    local tokenHash = redis.call('GET', ARGV[2] .. sessionId)

                    if tokenHash then
                      -- Refresh Token 조회 정보 삭제
                      redis.call('DEL', ARGV[3] .. tokenHash)
                    end

                    -- 세션 정보와 현재 토큰 정보 삭제
                    redis.call('DEL', ARGV[1] .. sessionId, ARGV[2] .. sessionId)
                  end

                  -- 회원별 로그인 세션 목록 삭제
                  redis.call('DEL', KEYS[1])

                  return #sessions
                  """,
          Long.class);

  private final StringRedisTemplate redisTemplate;
  private final SecureRandom secureRandom = new SecureRandom();

  /**
   * Refresh Token과 로그인 세션 관리에 필요한 Redis 접근 객체를 주입받는다.
   *
   * @param redisTemplate 문자열 기반 Redis 접근 객체
   */
  public RefreshTokenService(StringRedisTemplate redisTemplate) {
    this.redisTemplate = redisTemplate;
  }

  /**
   * 회원의 로그인 세션과 최초 Refresh Token을 생성한다.
   *
   * <p>Refresh Token과 세션 ID를 각각 생성하여 Redis에 저장한다. 토큰이 회전해도 세션 ID는 유지한다. 생성 결과가 불명확하면 해당 요청의 세션만 보상
   * 삭제하며, 기존 키 충돌로 생성이 거부되면 삭제하지 않는다.
   *
   * @param memberId 로그인한 회원 식별자
   * @return 생성된 Refresh Token과 로그인 세션 ID
   * @throws DataAccessResourceFailureException Redis 세션 생성이 거부되거나 생성 성공을 확인할 수 없는 경우
   * @throws DataAccessException Redis 세션 생성 중 데이터 접근 오류가 발생한 경우
   */
  public RefreshTokenResult create(String memberId) {

    // 클라이언트에 전달할 Refresh Token 생성
    String token = generateToken();

    // Redis에는 토큰 원문 대신 해시값을 저장
    String tokenHash = hash(token);

    // Refresh Token과 독립적인 로그인 세션 ID 생성
    String sessionId = UUID.randomUUID().toString();

    // 세션 정보와 토큰 정보를 원자적으로 저장
    Long created;

    try {
      created =
          redisTemplate.execute(
              CREATE_SCRIPT,
              List.of(
                  SESSION_KEY_PREFIX + sessionId,
                  TOKEN_KEY_PREFIX + tokenHash,
                  CURRENT_TOKEN_KEY_PREFIX + sessionId,
                  MEMBER_KEY_PREFIX + memberId),
              memberId,
              sessionId,
              tokenHash);
    } catch (DataAccessException exception) {
      // Redis가 저장한 뒤 응답을 잃었을 수 있으므로 이번 요청의 세션만 정리를 시도한다.
      cleanupUnconfirmedSession(tokenHash, sessionId, memberId, exception);
      throw exception;
    }

    if (!Long.valueOf(1L).equals(created)) {
      DataAccessResourceFailureException exception =
          new DataAccessResourceFailureException("로그인 세션 생성에 실패했습니다.");

      // 0은 기존 키와 충돌하여 저장하지 않았다는 결과이므로 삭제하지 않는다.
      if (!Long.valueOf(0L).equals(created)) {
        cleanupUnconfirmedSession(tokenHash, sessionId, memberId, exception);
      }

      throw exception;
    }

    LOG.info("Redis 로그인 세션 생성 완료: memberId={}", memberId);
    // Refresh Token 원문은 서버에 저장하지 않고 클라이언트에 반환
    return new RefreshTokenResult(token, sessionId);
  }

  /**
   * Refresh Token에 연결된 회원 식별자와 로그인 세션 ID를 함께 조회한다.
   *
   * <p>조회 이후 토큰이 무효화될 수 있으므로 실제 토큰 회전 시 유효성을 다시 확인해야 한다.
   *
   * @param token 조회할 Refresh Token
   * @return 회원 및 로그인 세션 정보, 토큰 또는 세션이 존재하지 않으면 empty
   */
  public Optional<RefreshTokenSession> findSession(String token) {
    return findSessionId(token)
        .flatMap(
            sessionId ->
                Optional.ofNullable(redisTemplate.opsForValue().get(SESSION_KEY_PREFIX + sessionId))
                    .map(memberId -> new RefreshTokenSession(memberId, sessionId)));
  }

  /**
   * 기존 Refresh Token을 무효화하고 새로운 Refresh Token을 발급한다.
   *
   * <p>토큰 갱신 시 새로운 Refresh Token을 생성하지만 로그인 세션 ID는 유지하여 기존 로그인 상태를 보존한다.
   *
   * <p>기존 토큰 검증과 신규 토큰 등록은 Lua 스크립트에서 원자적으로 처리한다. 동일한 기존 토큰으로 중복 요청이 발생하면 하나의 회전만 성공할 수 있다.
   *
   * @param token 기존 Refresh Token
   * @param session 기존 토큰으로 조회한 회원 및 로그인 세션 정보
   * @return 새로운 Refresh Token과 기존 세션 ID, 회전에 실패하면 empty
   */
  public Optional<RefreshTokenResult> rotate(String token, RefreshTokenSession session) {
    String oldTokenHash = hash(token);
    String memberId = session.memberId();
    String sessionId = session.sessionId();

    // 새롭게 사용할 Refresh Token 및 해시 생성
    String newToken = generateToken();
    String newTokenHash = hash(newToken);

    // 기존 토큰 유효성 검사와 새 토큰 등록을 원자적으로 처리
    Long rotated =
        redisTemplate.execute(
            ROTATE_SCRIPT,
            List.of(
                SESSION_KEY_PREFIX + sessionId,
                CURRENT_TOKEN_KEY_PREFIX + sessionId,
                TOKEN_KEY_PREFIX + oldTokenHash,
                TOKEN_KEY_PREFIX + newTokenHash),
            memberId,
            oldTokenHash,
            sessionId,
            newTokenHash);

    if (rotated == null) {
      LOG.error("Redis 토큰 갱신 결과 확인 실패: memberId={}", memberId);
      return Optional.empty();
    }

    // 기존 토큰이 이미 사용됐거나 세션이 종료된 경우 갱신 거부
    if (!Long.valueOf(1L).equals(rotated)) {
      return Optional.empty();
    }

    // 기존 세션 ID를 유지한 채 새로운 Refresh Token 반환
    LOG.info("Redis Refresh Token 회전 완료: memberId={}", memberId);
    return Optional.of(new RefreshTokenResult(newToken, sessionId));
  }

  /**
   * Refresh Token에 연결된 현재 기기의 로그인 세션을 종료한다.
   *
   * <p>전달받은 토큰이 현재 회원에게 발급된 유효한 토큰인지 확인한 뒤 해당 세션과 관련 Redis 데이터를 삭제한다.
   *
   * <p>다른 기기에서 사용 중인 로그인 세션은 유지한다.
   *
   * @param token 삭제할 Refresh Token
   * @param memberId 로그아웃할 회원 식별자
   */
  public void delete(String token, String memberId) {

    String tokenHash = hash(token);

    // Refresh Token에 연결된 세션 ID 조회
    String sessionId = redisTemplate.opsForValue().get(TOKEN_KEY_PREFIX + tokenHash);

    // 존재하지 않거나 이미 무효화된 토큰이면 종료
    if (sessionId == null) {
      LOG.debug("로그인 세션 삭제 대상 없음: memberId={}", memberId);
      return;
    }

    deleteSession(tokenHash, sessionId, memberId);
  }

  /**
   * 생성 결과가 불명확한 로그인 세션에 대해 보상 삭제를 시도한다.
   *
   * <p>Redis 응답을 받지 못했더라도 요청이 실행되었을 수 있다. 정리 실패가 원래 예외를 덮어쓰지 않도록 한다.
   *
   * @param tokenHash 이번 요청에서 생성한 Refresh Token 해시
   * @param sessionId 이번 요청에서 생성한 세션 식별자
   * @param memberId 세션 소유 회원 식별자
   * @param failure 원래 세션 생성 실패 예외
   */
  private void cleanupUnconfirmedSession(
      String tokenHash, String sessionId, String memberId, RuntimeException failure) {
    try {
      deleteSession(tokenHash, sessionId, memberId);
    } catch (RuntimeException exception) {
      if (exception != failure) {
        failure.addSuppressed(exception);
      }
      LOG.error(
          "생성 미확인 로그인 세션 정리 실패: memberId={}, error={}, cause={}",
          memberId,
          exception.getClass().getSimpleName(),
          NestedExceptionUtils.getMostSpecificCause(exception).getClass().getSimpleName());
    }
  }

  /**
   * 회원, 세션 및 현재 토큰의 소유 관계가 일치하는 Redis 로그인 세션만 삭제한다.
   *
   * <p>삭제 결과가 null이면 정리 성공 여부를 확인할 수 없으므로 경고를 기록한다. 소유 관계 불일치 또는 이미 삭제된 경우의 0은 기존 로그아웃 정책과 동일하게 정상
   * 처리한다.
   *
   * @param tokenHash Refresh Token 해시
   * @param sessionId 로그인 세션 식별자
   * @param memberId 세션 소유 회원 식별자
   * @throws DataAccessException Redis 세션 삭제에 실패한 경우
   */
  private void deleteSession(String tokenHash, String sessionId, String memberId) {
    Long deleted =
        redisTemplate.execute(
            DELETE_SCRIPT,
            List.of(
                SESSION_KEY_PREFIX + sessionId,
                CURRENT_TOKEN_KEY_PREFIX + sessionId,
                TOKEN_KEY_PREFIX + tokenHash,
                MEMBER_KEY_PREFIX + memberId),
            memberId,
            tokenHash,
            sessionId);

    if (deleted == null) {
      LOG.warn("로그인 세션 삭제 결과를 확인할 수 없습니다. memberId={}", memberId);
    } else {
      LOG.info("Redis 로그인 세션 삭제 처리 완료: memberId={}, deleted={}", memberId, deleted);
    }
  }

  /**
   * 회원에게 발급된 모든 로그인 세션을 종료한다.
   *
   * <p>회원별 세션 목록을 조회한 뒤 해당 회원의 모든 Refresh Token과 로그인 세션 정보를 삭제한다.
   *
   * <p>회원 탈퇴 시 호출하며, 비밀번호 재설정에서는 기존 세션을 유지한다.
   *
   * <p>삭제할 세션이 없는 경우에도 정상 처리한다.
   *
   * @param memberId 모든 로그인 세션을 종료할 회원 식별자
   * @throws IllegalStateException Redis 세션 삭제 결과를 확인할 수 없는 경우
   */
  public void deleteAll(String memberId) {
    // 세션이 없는 회원은 0을 반환할 수 있지만,
    // Redis 실행 결과 자체를 확인할 수 없는 경우에는 탈퇴 성공으로 처리하지 않는다.
    Long deletedSessions =
        redisTemplate.execute(
            DELETE_ALL_SCRIPT,
            List.of(MEMBER_KEY_PREFIX + memberId),
            SESSION_KEY_PREFIX,
            CURRENT_TOKEN_KEY_PREFIX,
            TOKEN_KEY_PREFIX);

    if (deletedSessions == null) {
      LOG.error("전체 로그인 세션 삭제 결과 확인 실패: memberId={}", memberId);
      throw new IllegalStateException("로그인 세션 삭제 결과를 확인할 수 없습니다.");
    }

    LOG.info("Redis 전체 로그인 세션 삭제 처리 완료: memberId={}, count={}", memberId, deletedSessions);
  }

  /**
   * Access Token에 포함된 로그인 세션이 현재 유효한지 확인한다.
   *
   * <p>JWT의 세션 ID로 Redis에서 세션 소유자를 조회하고 Access Token에 포함된 회원 식별자와 일치하는지 확인한다.
   *
   * <p>로그아웃이나 전체 세션 삭제로 Redis 정보가 제거된 경우 Access Token의 만료 시간이 남아 있더라도 인증을 허용하지 않는다.
   *
   * @param sessionId Access Token에 포함된 로그인 세션 ID
   * @param memberId Access Token에 포함된 회원 식별자
   * @return 세션이 존재하고 회원 식별자가 일치하면 true
   */
  public boolean isSessionActive(String sessionId, String memberId) {

    // Redis에서 로그인 세션의 소유 회원 확인
    String storedMemberId = redisTemplate.opsForValue().get(SESSION_KEY_PREFIX + sessionId);

    return memberId.equals(storedMemberId);
  }

  /**
   * Refresh Token으로 로그인 세션 ID를 조회한다.
   *
   * @param token 조회할 Refresh Token
   * @return 연결된 세션 ID, 토큰이 존재하지 않으면 empty
   */
  private Optional<String> findSessionId(String token) {

    String sessionId = redisTemplate.opsForValue().get(TOKEN_KEY_PREFIX + hash(token));

    return Optional.ofNullable(sessionId);
  }

  /**
   * 암호학적으로 안전한 난수로 Refresh Token을 생성한다.
   *
   * <p>32바이트 난수를 URL-safe Base64 문자열로 변환하며 문자열 끝의 padding 문자는 제거한다.
   *
   * @return 새롭게 생성한 Refresh Token 문자열
   */
  private String generateToken() {

    byte[] tokenBytes = new byte[TOKEN_BYTE_LENGTH];

    secureRandom.nextBytes(tokenBytes);

    return Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
  }

  /**
   * Refresh Token의 SHA-256 해시값을 생성한다.
   *
   * <p>토큰 원문을 Redis에 저장하지 않기 위해 사용한다. 생성된 해시는 URL-safe Base64 문자열로 변환한다.
   *
   * @param token 해시를 생성할 Refresh Token
   * @return SHA-256 해시의 URL-safe Base64 문자열
   * @throws IllegalStateException SHA-256 알고리즘을 사용할 수 없는 경우
   */
  private String hash(String token) {

    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");

      byte[] hashed = digest.digest(token.getBytes(StandardCharsets.UTF_8));

      return Base64.getUrlEncoder().withoutPadding().encodeToString(hashed);

    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("Refresh Token 해시 생성에 실패했습니다.", exception);
    }
  }
}
