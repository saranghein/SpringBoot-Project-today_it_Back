package com.todayit.member.client.external;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jose.RemoteKeySourceException;
import com.todayit.member.client.external.GoogleOAuthException.Reason;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.HttpMessageWriter;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.client.reactive.MockClientHttpRequest;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.web.reactive.function.BodyInserter;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

class GoogleOAuthClientTest {

  private static final String REDIRECT_URI = "http://localhost:3000/oauth/google/callback";

  /**
   * Google 서버의 HTTP 응답을 가짜로 반환하는 테스트 클라이언트를 생성한다.
   *
   * @param status Google 서버가 반환할 HTTP 상태
   * @return 테스트용 Google OAuth 클라이언트
   */
  private GoogleOAuthClient createClient(HttpStatus status) {

    // 실제 Google 서버에 접속하지 않고 지정한 HTTP 응답을 반환
    WebClient.Builder builder =
        WebClient.builder()
            .exchangeFunction(request -> Mono.just(ClientResponse.create(status).build()));

    return new GoogleOAuthClient(builder, "test-client-id", "test-client-secret", REDIRECT_URI);
  }

  @Test
  @DisplayName("Google이 429를 반환하면 외부 서비스 장애로 처리한다")
  void handlesTooManyRequests() {

    // given
    GoogleOAuthClient client = createClient(HttpStatus.TOO_MANY_REQUESTS);

    // when
    GoogleOAuthException exception =
        assertThrows(
            GoogleOAuthException.class,
            () -> client.authenticate("authorization-code", REDIRECT_URI));

    // then
    assertEquals(Reason.PROVIDER_UNAVAILABLE, exception.getReason());
  }

  @Test
  @DisplayName("Google이 400을 반환하면 잘못된 인가 코드로 처리한다")
  void handlesBadAuthorizationCode() {

    // given
    GoogleOAuthClient client = createClient(HttpStatus.BAD_REQUEST);

    // when
    GoogleOAuthException exception =
        assertThrows(
            GoogleOAuthException.class, () -> client.authenticate("invalid-code", REDIRECT_URI));

    // then
    assertEquals(Reason.INVALID_AUTHORIZATION_CODE, exception.getReason());
  }

  @Test
  @DisplayName("Google 공개키 조회 실패를 외부 서비스 장애로 구분한다")
  void detectsJwkSetRetrievalFailure() {

    // given
    // Spring Security가 공개키 조회 실패를 JwtException으로 감싼 상황
    JwtException exception =
        new JwtException(
            "JWT 검증 실패",
            new RemoteKeySourceException("Google 공개키 조회 실패", new RuntimeException("연결 시간 초과")));

    // when
    boolean result = GoogleOAuthClient.isJwkSetRetrievalFailure(exception);

    // then
    assertTrue(result);
  }

  @Test
  @DisplayName("일반 JWT 검증 오류는 공개키 조회 장애로 분류하지 않는다")
  void doesNotClassifyInvalidJwtAsProviderFailure() {

    // given
    JwtException exception = new BadJwtException("JWT 서명이 올바르지 않습니다.");

    // when
    boolean result = GoogleOAuthClient.isJwkSetRetrievalFailure(exception);

    // then
    assertFalse(result);
  }

  @Test
  @DisplayName("허용 목록의 로컬 Redirect URI로 토큰 교환을 요청한다")
  void exchangesCodeWithLocalRedirectUri() {
    // Given
    String requestedUri = "http://localhost:3000/callback";
    GoogleOAuthClient client = createRedirectUriClient(requestedUri);

    // When
    GoogleOAuthException exception =
        assertThrows(GoogleOAuthException.class, () -> client.authenticate("code", requestedUri));

    // Then
    assertEquals(Reason.PROVIDER_UNAVAILABLE, exception.getReason());
  }

  @Test
  @DisplayName("허용 목록의 운영 Redirect URI로 토큰 교환을 요청한다")
  void exchangesCodeWithProductionRedirectUri() {
    // Given
    String requestedUri = "https://app.example.com/callback";
    GoogleOAuthClient client = createRedirectUriClient(requestedUri);

    // When
    GoogleOAuthException exception =
        assertThrows(GoogleOAuthException.class, () -> client.authenticate("code", requestedUri));

    // Then
    assertEquals(Reason.PROVIDER_UNAVAILABLE, exception.getReason());
  }

  @Test
  @DisplayName("허용 목록에 없는 Redirect URI는 거부한다")
  void rejectsUnregisteredRedirectUri() {
    // Given
    String requestedUri = "https://untrusted.example.com/callback";
    GoogleOAuthClient client = createRejectingRedirectUriClient();

    // When
    GoogleOAuthException exception =
        assertThrows(GoogleOAuthException.class, () -> client.authenticate("code", requestedUri));

    // Then
    assertEquals(Reason.INVALID_AUTHORIZATION_CODE, exception.getReason());
  }

  @Test
  @DisplayName("경로가 다른 Redirect URI는 거부한다")
  void rejectsRedirectUriWithDifferentPath() {
    // Given
    String requestedUri = "http://localhost:3000/callback/";
    GoogleOAuthClient client = createRejectingRedirectUriClient();

    // When
    GoogleOAuthException exception =
        assertThrows(GoogleOAuthException.class, () -> client.authenticate("code", requestedUri));

    // Then
    assertEquals(Reason.INVALID_AUTHORIZATION_CODE, exception.getReason());
  }

  @Test
  @DisplayName("null인 Redirect URI는 거부한다")
  void rejectsNullRedirectUri() {
    // Given
    String requestedUri = null;
    GoogleOAuthClient client = createRejectingRedirectUriClient();

    // When
    GoogleOAuthException exception =
        assertThrows(GoogleOAuthException.class, () -> client.authenticate("code", requestedUri));

    // Then
    assertEquals(Reason.INVALID_AUTHORIZATION_CODE, exception.getReason());
  }

  @Test
  @DisplayName("빈 Redirect URI는 거부한다")
  void rejectsEmptyRedirectUri() {
    // Given
    String requestedUri = "";
    GoogleOAuthClient client = createRejectingRedirectUriClient();

    // When
    GoogleOAuthException exception =
        assertThrows(GoogleOAuthException.class, () -> client.authenticate("code", requestedUri));

    // Then
    assertEquals(Reason.INVALID_AUTHORIZATION_CODE, exception.getReason());
  }

  @Test
  @DisplayName("공백만 있는 Redirect URI는 거부한다")
  void rejectsBlankRedirectUri() {
    // Given
    String requestedUri = " ";
    GoogleOAuthClient client = createRejectingRedirectUriClient();

    // When
    GoogleOAuthException exception =
        assertThrows(GoogleOAuthException.class, () -> client.authenticate("code", requestedUri));

    // Then
    assertEquals(Reason.INVALID_AUTHORIZATION_CODE, exception.getReason());
  }

  @Test
  @DisplayName("탈퇴용 Google 인증은 검증된 사용자와 Access Token을 반환한다")
  void authenticatesGoogleUserForWithdrawal() {
    // given
    JwtDecoder jwtDecoder =
        token ->
            Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .issuer("https://accounts.google.com")
                .audience(List.of("test-client-id"))
                .subject("google-123")
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300))
                .build();

    WebClient.Builder builder =
        WebClient.builder()
            .exchangeFunction(
                request -> {
                  if (request.url().toString().equals("https://oauth2.googleapis.com/token")) {
                    return Mono.just(
                        ClientResponse.create(HttpStatus.OK)
                            .header("Content-Type", "application/json")
                            .body(
                                """
                                                        {
                                                          "id_token": "test-id-token",
                                                          "access_token": "google-access-token"
                                                        }
                                                        """)
                            .build());
                  }

                  throw new AssertionError("예상하지 않은 Google API 요청입니다.");
                });

    GoogleOAuthClient client =
        new GoogleOAuthClient(
            builder, "test-client-id", "test-client-secret", REDIRECT_URI, jwtDecoder);

    // when
    GoogleOAuthClient.AuthenticatedGoogleUser result =
        client.authenticateForWithdrawal("authorization-code", REDIRECT_URI);

    // then
    assertEquals("google-123", result.identity().providerUserId());
    assertEquals("google-access-token", result.accessToken());
  }

  @Test
  @DisplayName("Google 권한 철회는 Revoke API에 Access Token을 폼 데이터로 전달한다")
  void revokesGoogleAccessToken() {
    // given
    WebClient.Builder builder =
        WebClient.builder()
            .exchangeFunction(
                request -> {
                  assertEquals(HttpMethod.POST, request.method());
                  assertEquals("https://oauth2.googleapis.com/revoke", request.url().toString());
                  assertEquals(
                      MediaType.APPLICATION_FORM_URLENCODED, request.headers().getContentType());

                  // 실제 전송되는 요청 본문을 확인한다.
                  MockClientHttpRequest outgoing =
                      new MockClientHttpRequest(request.method(), request.url());

                  BodyInserter.Context context =
                      new BodyInserter.Context() {
                        @Override
                        public List<HttpMessageWriter<?>> messageWriters() {
                          return ExchangeStrategies.withDefaults().messageWriters();
                        }

                        @Override
                        public Optional<ServerHttpRequest> serverRequest() {
                          return Optional.empty();
                        }

                        @Override
                        public Map<String, Object> hints() {
                          return Map.of();
                        }
                      };

                  return request
                      .body()
                      .insert(outgoing, context)
                      .then(Mono.defer(outgoing::getBodyAsString))
                      .map(
                          body -> {
                            assertTrue(body.contains("token=google-access-token"));
                            return ClientResponse.create(HttpStatus.OK).build();
                          });
                });

    GoogleOAuthClient client =
        new GoogleOAuthClient(
            builder,
            "test-client-id",
            "test-client-secret",
            REDIRECT_URI,
            token -> {
              throw new AssertionError("Revoke에서는 ID Token을 검증하지 않습니다.");
            });

    // when & then
    assertDoesNotThrow(() -> client.revoke("google-access-token"));
  }

  @Test
  @DisplayName("Google 권한 철회가 거부되면 외부 서비스 오류를 반환한다")
  void handlesGoogleRevokeFailure() {
    // given
    WebClient.Builder builder =
        WebClient.builder()
            .exchangeFunction(
                request -> Mono.just(ClientResponse.create(HttpStatus.BAD_REQUEST).build()));

    GoogleOAuthClient client =
        new GoogleOAuthClient(
            builder,
            "test-client-id",
            "test-client-secret",
            REDIRECT_URI,
            token -> {
              throw new AssertionError("Revoke에서는 ID Token 검증을 하지 않습니다.");
            });

    // when
    GoogleOAuthException exception =
        assertThrows(GoogleOAuthException.class, () -> client.revoke("invalid-google-token"));

    // then
    assertEquals(Reason.PROVIDER_UNAVAILABLE, exception.getReason());
  }

  private GoogleOAuthClient createRedirectUriClient(String requestedUri) {
    WebClient.Builder builder =
        WebClient.builder()
            .exchangeFunction(
                request -> {
                  MockClientHttpRequest outgoing =
                      new MockClientHttpRequest(request.method(), request.url());
                  BodyInserter.Context context =
                      new BodyInserter.Context() {
                        @Override
                        public List<HttpMessageWriter<?>> messageWriters() {
                          return ExchangeStrategies.withDefaults().messageWriters();
                        }

                        @Override
                        public Optional<ServerHttpRequest> serverRequest() {
                          return Optional.empty();
                        }

                        @Override
                        public Map<String, Object> hints() {
                          return Map.of();
                        }
                      };
                  return request
                      .body()
                      .insert(outgoing, context)
                      .then(Mono.defer(outgoing::getBodyAsString))
                      .map(
                          body -> {
                            assertTrue(
                                body.contains(
                                    "redirect_uri="
                                        + URLEncoder.encode(requestedUri, StandardCharsets.UTF_8)));
                            return ClientResponse.create(HttpStatus.TOO_MANY_REQUESTS).build();
                          });
                });
    return new GoogleOAuthClient(
        builder,
        "client",
        "secret",
        " http://localhost:3000/callback , , https://app.example.com/callback, ");
  }

  private GoogleOAuthClient createRejectingRedirectUriClient() {
    WebClient.Builder builder =
        WebClient.builder()
            .exchangeFunction(
                request -> {
                  throw new AssertionError("Unregistered URI must not reach provider");
                });
    return new GoogleOAuthClient(
        builder,
        "client",
        "secret",
        "http://localhost:3000/callback,https://app.example.com/callback");
  }

  @Test
  @DisplayName("Access Token이 없는 응답은 기존 로그인에서는 허용하지만 탈퇴 인증에서는 거부한다")
  void requiresAccessTokenOnlyForWithdrawal() {
    // given
    JwtDecoder jwtDecoder =
        token ->
            Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .issuer("https://accounts.google.com")
                .audience(List.of("test-client-id"))
                .subject("google-123")
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300))
                .build();

    WebClient.Builder builder =
        WebClient.builder()
            .exchangeFunction(
                request ->
                    Mono.just(
                        ClientResponse.create(HttpStatus.OK)
                            .header("Content-Type", "application/json")
                            .body("{\"id_token\":\"test-id-token\"}")
                            .build()));

    GoogleOAuthClient client =
        new GoogleOAuthClient(
            builder, "test-client-id", "test-client-secret", REDIRECT_URI, jwtDecoder);

    // when & then
    GoogleIdentity identity = client.authenticate("login-code", REDIRECT_URI);

    assertEquals("google-123", identity.providerUserId());

    GoogleOAuthException exception =
        assertThrows(
            GoogleOAuthException.class,
            () -> client.authenticateForWithdrawal("withdrawal-code", REDIRECT_URI));

    assertEquals(Reason.PROVIDER_UNAVAILABLE, exception.getReason());
  }
}
