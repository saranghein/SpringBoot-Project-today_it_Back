package com.todayit.common.auth.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Refresh Token 생성, 회전 및 로그인 세션 관리 기능을 검증한다.
 *
 * <p>Redis Lua 스크립트의 실행 결과를 Mock으로 설정하여 성공, 실패 및 동시 갱신 충돌 시 Service 동작을 확인한다.
 *
 * <p>실제 Redis의 원자적 처리 여부는 별도 통합 테스트에서 검증해야 한다.
 */
@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceTest {

  @Mock private StringRedisTemplate redisTemplate;

  @Mock private ValueOperations<String, String> valueOperations;

  @Captor private ArgumentCaptor<List<String>> sessionKeys;

  private RefreshTokenService refreshTokenService;

  @BeforeEach
  void setUp() {
    refreshTokenService = new RefreshTokenService(redisTemplate);
  }

  @Test
  @DisplayName("Refresh Token과 독립적인 로그인 세션 ID를 생성한다")
  void createsRefreshTokenWithIndependentSessionId() {

    // given
    String memberId = "member-1";

    // Redis Lua 스크립트에서 생성 성공을 반환
    when(redisTemplate.execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            anyList(),
            anyString(),
            anyString(),
            anyString()))
        .thenReturn(1L);

    // when
    RefreshTokenResult result = refreshTokenService.create(memberId);

    // then
    assertFalse(result.token().isBlank());
    assertFalse(result.sessionId().isBlank());

    // Refresh Token 해시와 세션 ID는 서로 다른 값이어야 함
    assertNotEquals(hash(result.token()), result.sessionId());

    // 세션 ID는 UUID 형식으로 생성됨
    assertEquals(result.sessionId(), UUID.fromString(result.sessionId()).toString());

    // 세션, 토큰, 현재 토큰, 회원별 세션 정보의 저장 요청 검증
    verify(redisTemplate)
        .execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            eq(
                List.of(
                    "auth:refresh:" + result.sessionId(),
                    "auth:refresh:token:" + hash(result.token()),
                    "auth:refresh:current:" + result.sessionId(),
                    "auth:refresh:member:" + memberId)),
            eq(memberId),
            eq(result.sessionId()),
            eq(hash(result.token())));
  }

  @Test
  @DisplayName("Redis에서 로그인 세션 생성이 거부되면 예외를 발생시킨다")
  void rejectsFailedSessionCreation() {

    // given
    when(redisTemplate.execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            anyList(),
            anyString(),
            anyString(),
            anyString()))
        .thenReturn(0L);

    // when & then
    assertThrows(
        DataAccessResourceFailureException.class, () -> refreshTokenService.create("member-1"));
    verify(redisTemplate)
        .execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            anyList(),
            anyString(),
            anyString(),
            anyString());
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(longs = {0L, 1L})
  @DisplayName("Redis 세션 생성 응답을 잃으면 해당 요청의 세션만 정리한다")
  void cleansUpSessionWhenCreationResponseIsLost(Long deleted) {
    // given
    DataAccessResourceFailureException failure =
        new DataAccessResourceFailureException("Redis 응답 확인 실패");

    when(redisTemplate.execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            anyList(),
            anyString(),
            anyString(),
            anyString()))
        .thenThrow(failure)
        .thenReturn(deleted);

    // when
    DataAccessResourceFailureException exception =
        assertThrows(
            DataAccessResourceFailureException.class, () -> refreshTokenService.create("member-1"));

    // then
    assertSame(failure, exception);
    verify(redisTemplate, times(2))
        .execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            sessionKeys.capture(),
            anyString(),
            anyString(),
            anyString());

    List<String> createdKeys = sessionKeys.getAllValues().getFirst();
    List<String> deletedKeys = sessionKeys.getAllValues().getLast();

    assertEquals(
        List.of(createdKeys.get(0), createdKeys.get(2), createdKeys.get(1), createdKeys.get(3)),
        deletedKeys);
  }

  @Test
  @DisplayName("Refresh Token에 연결된 회원과 로그인 세션 식별자를 함께 조회한다")
  void findsSessionByRefreshToken() {
    // given
    String token = "refresh-token";
    String sessionId = "session-1";
    String memberId = "member-1";

    when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    when(valueOperations.get("auth:refresh:token:" + hash(token))).thenReturn(sessionId);
    when(valueOperations.get("auth:refresh:" + sessionId)).thenReturn(memberId);

    // when
    Optional<RefreshTokenSession> result = refreshTokenService.findSession(token);

    // then
    assertEquals(Optional.of(new RefreshTokenSession(memberId, sessionId)), result);
  }

  @Test
  @DisplayName("Refresh Token이 존재해도 로그인 세션이 없으면 조회할 수 없다")
  void rejectsRefreshTokenWithoutSession() {
    // given
    String token = "refresh-token";
    String sessionId = "session-1";

    when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    when(valueOperations.get("auth:refresh:token:" + hash(token))).thenReturn(sessionId);

    // when
    Optional<RefreshTokenSession> result = refreshTokenService.findSession(token);

    // then
    assertTrue(result.isEmpty());
  }

  @Test
  @DisplayName("존재하지 않는 Refresh Token은 로그인 세션을 조회할 수 없다")
  void rejectsUnknownRefreshToken() {

    // given
    when(redisTemplate.opsForValue()).thenReturn(valueOperations);

    // Redis에 토큰 조회 정보가 없으면 null 반환

    // when
    Optional<RefreshTokenSession> result = refreshTokenService.findSession("unknown-token");

    // then
    assertTrue(result.isEmpty());
  }

  @Test
  @DisplayName("Refresh Token 회전 시 기존 세션 ID를 유지한다")
  void rotatesRefreshTokenWithSameSessionId() {

    // given
    String oldToken = "old-refresh-token";
    String memberId = "member-1";
    String sessionId = "session-1";

    // Redis Lua 스크립트에서 토큰 회전 성공 반환
    when(redisTemplate.execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            anyList(),
            anyString(),
            anyString(),
            anyString(),
            anyString()))
        .thenReturn(1L);

    // when
    RefreshTokenResult result =
        refreshTokenService
            .rotate(oldToken, new RefreshTokenSession(memberId, sessionId))
            .orElseThrow();

    // then
    assertNotEquals(oldToken, result.token());
    assertEquals(sessionId, result.sessionId());
    verify(redisTemplate, never()).opsForValue();

    // 기존 토큰을 새 토큰으로 교체하는 Redis 작업 검증
    verify(redisTemplate)
        .execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            eq(
                List.of(
                    "auth:refresh:" + sessionId,
                    "auth:refresh:current:" + sessionId,
                    "auth:refresh:token:" + hash(oldToken),
                    "auth:refresh:token:" + hash(result.token()))),
            eq(memberId),
            eq(hash(oldToken)),
            eq(sessionId),
            eq(hash(result.token())));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(longs = {0L})
  @ExtendWith(OutputCaptureExtension.class)
  @DisplayName("Redis 갱신 거부와 결과 미확인을 구분하여 기록하고 기존 실패 응답을 유지한다")
  void rejectsUnsuccessfulRotation(Long rotated, CapturedOutput output) {

    // given
    String oldToken = "old-refresh-token";
    String sessionId = "session-1";

    // 0은 갱신 거부, null은 실행 결과 미확인이다.
    when(redisTemplate.execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            anyList(),
            anyString(),
            anyString(),
            anyString(),
            anyString()))
        .thenReturn(rotated);

    // when
    Optional<RefreshTokenResult> result =
        refreshTokenService.rotate(oldToken, new RefreshTokenSession("member-1", sessionId));

    // then
    assertTrue(result.isEmpty());
    String logs = output.getAll();
    assertEquals(rotated == null, logs.contains("Redis 토큰 갱신 결과 확인 실패: memberId=member-1"));
    assertFalse(logs.contains(oldToken));
    assertFalse(logs.contains(sessionId));
  }

  @Test
  @DisplayName("로그인 세션이 유효하면 true를 반환한다")
  void checksActiveLoginSession() {

    // given
    String memberId = "member-1";
    String sessionId = "session-1";

    when(redisTemplate.opsForValue()).thenReturn(valueOperations);

    when(valueOperations.get("auth:refresh:" + sessionId)).thenReturn(memberId);

    // when
    boolean active = refreshTokenService.isSessionActive(sessionId, memberId);

    // then
    assertTrue(active);
  }

  @Test
  @DisplayName("다른 회원의 로그인 세션은 유효하지 않다")
  void rejectsAnotherMembersLoginSession() {

    // given
    String memberId = "member-1";
    String sessionId = "session-1";

    when(redisTemplate.opsForValue()).thenReturn(valueOperations);

    when(valueOperations.get("auth:refresh:" + sessionId)).thenReturn("member-2");

    // when
    boolean active = refreshTokenService.isSessionActive(sessionId, memberId);

    // then
    assertFalse(active);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(longs = {0L, 1L})
  @DisplayName("현재 세션을 삭제하고 삭제 결과가 null 또는 0이어도 기존 로그아웃 정책을 유지한다")
  void deletesCurrentLoginSession(Long deleted) {

    // given
    String token = "refresh-token";
    String memberId = "member-1";
    String sessionId = "session-1";

    when(redisTemplate.opsForValue()).thenReturn(valueOperations);

    when(valueOperations.get("auth:refresh:token:" + hash(token))).thenReturn(sessionId);
    when(redisTemplate.execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            anyList(),
            eq(memberId),
            eq(hash(token)),
            eq(sessionId)))
        .thenReturn(deleted);

    // when
    refreshTokenService.delete(token, memberId);

    // then
    // 현재 기기의 세션 및 토큰을 삭제하는 Lua 스크립트 호출
    verify(redisTemplate)
        .execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            eq(
                List.of(
                    "auth:refresh:" + sessionId,
                    "auth:refresh:current:" + sessionId,
                    "auth:refresh:token:" + hash(token),
                    "auth:refresh:member:" + memberId)),
            eq(memberId),
            eq(hash(token)),
            eq(sessionId));
  }

  @Test
  @DisplayName("회원의 모든 로그인 세션 삭제를 요청한다")
  void deletesAllLoginSessions() {
    // given
    String memberId = "member-1";

    when(redisTemplate.execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            eq(List.of("auth:refresh:member:" + memberId)),
            eq("auth:refresh:"),
            eq("auth:refresh:current:"),
            eq("auth:refresh:token:")))
        .thenReturn(0L);

    // when
    refreshTokenService.deleteAll(memberId);

    // then
    verify(redisTemplate)
        .execute(
            ArgumentMatchers.<RedisScript<Long>>any(),
            eq(List.of("auth:refresh:member:" + memberId)),
            eq("auth:refresh:"),
            eq("auth:refresh:current:"),
            eq("auth:refresh:token:"));
  }

  @Test
  @DisplayName("전체 로그인 세션 삭제 결과가 없으면 실패 처리한다")
  void rejectsMissingSessionDeletionResult() {
    // given
    String memberId = "member-1";

    // Redis 실행 결과가 null인 상황을 Mock 기본값으로 재현한다.

    // when & then
    IllegalStateException exception =
        assertThrows(IllegalStateException.class, () -> refreshTokenService.deleteAll(memberId));

    assertEquals("로그인 세션 삭제 결과를 확인할 수 없습니다.", exception.getMessage());
  }

  /**
   * 테스트에서 Refresh Token 해시값을 계산한다.
   *
   * <p>실제 Service와 동일한 SHA-256 알고리즘을 사용하여 Redis Key에 사용되는 토큰 해시를 검증한다.
   *
   * @param token 해시를 생성할 Refresh Token
   * @return URL-safe Base64 형식의 SHA-256 해시값
   */
  private String hash(String token) {

    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");

      byte[] hashed = digest.digest(token.getBytes(StandardCharsets.UTF_8));

      return Base64.getUrlEncoder().withoutPadding().encodeToString(hashed);

    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("테스트용 Refresh Token 해시 생성에 실패했습니다.", exception);
    }
  }
}
