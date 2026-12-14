package com.todayit.member.client.external;

import com.todayit.member.client.external.KakaoOAuthException.Reason;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.codec.CodecException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientException;
import reactor.core.publisher.Mono;

/**
 * Kakao OAuth 인가 코드 교환, 사용자 정보 조회 및 계정 연결 해제를 담당한다.
 *
 * <p>일반 로그인에서는 기존 인가 코드 교환과 사용자 정보 조회를 수행한다.
 *
 * <p>회원 탈퇴에서는 새로 발급받은 Kakao Access Token으로 사용자 정보를 확인한 후 연결 해제 API를 호출한다.
 */
public class KakaoOAuthClient {

  private static final String TOKEN_URL = "https://kauth.kakao.com/oauth/token";

  private static final String USER_INFO_URL = "https://kapi.kakao.com/v2/user/me";

  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

  private static final String UNLINK_URL = "https://kapi.kakao.com/v1/user/unlink";

  private final WebClient webClient;
  private final String clientId;
  private final String clientSecret;
  private final Set<String> redirectUris;

  /**
   * Kakao OAuth 클라이언트를 생성한다.
   *
   * @param webClientBuilder HTTP 클라이언트 빌더
   * @param clientId Kakao REST API 키
   * @param clientSecret Kakao Client Secret
   * @param redirectUri 쉼표로 구분한 허용 Redirect URI 목록
   */
  public KakaoOAuthClient(
      WebClient.Builder webClientBuilder,
      String clientId,
      String clientSecret,
      String redirectUri) {
    this.webClient = webClientBuilder.build();
    this.clientId = clientId;
    this.clientSecret = clientSecret;
    this.redirectUris =
        redirectUri == null
            ? Set.of()
            : Arrays.stream(redirectUri.split(","))
                .map(String::trim)
                .filter(uri -> !uri.isBlank())
                .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * 인가 코드를 Kakao Access Token으로 교환한다.
   *
   * @param authorizationCode Kakao 인가 코드
   * @param requestedRedirectUri 인증 요청에 사용한 Redirect URI
   * @return Kakao Access Token
   * @throws KakaoOAuthException 인증 실패 또는 통신 오류
   * @throws IllegalStateException OAuth 환경변수가 없는 경우
   */
  public String exchangeCode(String authorizationCode, String requestedRedirectUri) {
    // Kakao OAuth 설정 확인
    if (clientId == null
        || clientId.isBlank()
        || clientSecret == null
        || clientSecret.isBlank()
        || redirectUris.isEmpty()) {
      throw new IllegalStateException("Kakao OAuth 설정이 없습니다.");
    }

    // 인가 코드와 Redirect URI 검증
    if (authorizationCode == null
        || authorizationCode.isBlank()
        || (requestedRedirectUri == null || !redirectUris.contains(requestedRedirectUri))) {
      throw new KakaoOAuthException(Reason.INVALID_AUTHORIZATION_CODE);
    }

    // Kakao 토큰 발급 요청 파라미터
    MultiValueMap<String, String> form = new LinkedMultiValueMap<>();

    form.add("grant_type", "authorization_code");
    form.add("client_id", clientId);
    form.add("client_secret", clientSecret);
    form.add("redirect_uri", requestedRedirectUri);
    form.add("code", authorizationCode);

    Map<String, Object> response =
        webClient
            .post()
            .uri(TOKEN_URL)
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .bodyValue(form)
            .retrieve()
            .onStatus(
                status -> status.value() == HttpStatus.TOO_MANY_REQUESTS.value(),
                result -> Mono.error(new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE)))
            .onStatus(
                HttpStatusCode::is4xxClientError,
                result -> Mono.error(new KakaoOAuthException(Reason.INVALID_AUTHORIZATION_CODE)))
            .onStatus(
                HttpStatusCode::is5xxServerError,
                result -> Mono.error(new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE)))
            .bodyToMono(new ParameterizedTypeReference<Map<String, Object>>() {})
            .timeout(REQUEST_TIMEOUT)
            .onErrorMap(
                WebClientException.class,
                exception -> new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE, exception))
            .onErrorMap(
                CodecException.class,
                exception -> new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE, exception))
            .onErrorMap(
                TimeoutException.class,
                exception -> new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE, exception))
            .block();

    // 응답에 정상적인 Access Token이 있는지 확인
    if (response == null
        || !(response.get("access_token") instanceof String accessToken)
        || accessToken.isBlank()
        || !"bearer".equalsIgnoreCase(String.valueOf(response.get("token_type")))) {
      throw new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE);
    }

    return accessToken;
  }

  /**
   * Kakao Access Token을 사용하여 사용자 정보를 조회한다.
   *
   * @param accessToken Kakao Access Token
   * @return Kakao 사용자 정보
   * @throws KakaoOAuthException 토큰이 잘못되었거나 사용자 정보 조회에 실패한 경우
   */
  public KakaoIdentity getUserInfo(String accessToken) {
    // Access Token 입력값 검증
    if (accessToken == null || accessToken.isBlank()) {
      throw new KakaoOAuthException(Reason.INVALID_ACCESS_TOKEN);
    }

    // Kakao 사용자 정보 조회 API 호출
    Map<String, Object> response =
        webClient
            .get()
            .uri(USER_INFO_URL)
            .headers(headers -> headers.setBearerAuth(accessToken))
            .retrieve()

            // Access Token이 잘못되었거나 만료된 경우
            .onStatus(
                status -> status.value() == HttpStatus.UNAUTHORIZED.value(),
                result -> Mono.error(new KakaoOAuthException(Reason.INVALID_ACCESS_TOKEN)))

            // 요청 제한 및 Kakao 서버 장애
            .onStatus(
                status ->
                    status.value() == HttpStatus.TOO_MANY_REQUESTS.value()
                        || status.is5xxServerError(),
                result -> Mono.error(new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE)))

            // 그 외 잘못된 요청이나 권한 부족 등
            .onStatus(
                HttpStatusCode::is4xxClientError,
                result -> Mono.error(new KakaoOAuthException(Reason.PROVIDER_REQUEST_REJECTED)))

            // JSON 응답을 Map으로 변환
            .bodyToMono(new ParameterizedTypeReference<Map<String, Object>>() {})

            // 응답 대기 시간 제한
            .timeout(REQUEST_TIMEOUT)

            // 네트워크 및 응답 처리 오류
            .onErrorMap(
                WebClientException.class,
                exception -> new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE, exception))
            .onErrorMap(
                CodecException.class,
                exception -> new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE, exception))
            .onErrorMap(
                TimeoutException.class,
                exception -> new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE, exception))
            .block();

    // Kakao 회원 고유 ID 검증
    if (response == null
        || !(response.get("id") instanceof Number kakaoId)
        || kakaoId.longValue() <= 0) {
      throw new KakaoOAuthException(Reason.INVALID_USER_INFO);
    }

    // 검증된 Kakao 고유 ID만 회원 식별에 사용
    return new KakaoIdentity(String.valueOf(kakaoId.longValue()), null, false);
  }

  /**
   * Kakao Access Token으로 현재 사용자의 소셜 연결을 해제한다.
   *
   * <p>탈퇴 직전에 새로 발급받은 Kakao Access Token을 사용한다. 사용자 정보 조회로 현재 Today-it 회원과 동일한 계정임을 확인한 뒤 호출해야 한다.
   *
   * <p>정상 응답의 id를 반환하여 요청한 회원의 providerUserId와 다시 비교할 수 있도록 한다.
   *
   * @param accessToken 새 OAuth 인증 과정에서 발급받은 Kakao Access Token
   * @return 연결 해제된 Kakao 사용자 고유 ID
   * @throws KakaoOAuthException 토큰 오류, 연결 해제 거부 또는 Kakao 서버 통신 실패
   */
  public String unlink(String accessToken) {
    if (accessToken == null || accessToken.isBlank()) {
      throw new KakaoOAuthException(Reason.INVALID_ACCESS_TOKEN);
    }

    Map<String, Object> response =
        webClient
            .post()
            .uri(UNLINK_URL)
            .headers(headers -> headers.setBearerAuth(accessToken))
            .retrieve()

            // 인증 토큰이 만료되었거나 유효하지 않은 경우
            .onStatus(
                status -> status.value() == HttpStatus.UNAUTHORIZED.value(),
                result -> Mono.error(new KakaoOAuthException(Reason.INVALID_ACCESS_TOKEN)))

            // 요청 제한 또는 Kakao 서버 장애
            .onStatus(
                status ->
                    status.value() == HttpStatus.TOO_MANY_REQUESTS.value()
                        || status.is5xxServerError(),
                result -> Mono.error(new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE)))

            // 정상 응답 상태가 아니면 연결 해제 성공으로 판단하지 않음
            .onStatus(
                status -> status.value() != HttpStatus.OK.value(),
                result -> Mono.error(new KakaoOAuthException(Reason.PROVIDER_REQUEST_REJECTED)))
            .bodyToMono(new ParameterizedTypeReference<Map<String, Object>>() {})
            .timeout(REQUEST_TIMEOUT)
            .onErrorMap(
                WebClientException.class,
                exception -> new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE, exception))
            .onErrorMap(
                CodecException.class,
                exception -> new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE, exception))
            .onErrorMap(
                TimeoutException.class,
                exception -> new KakaoOAuthException(Reason.PROVIDER_UNAVAILABLE, exception))
            .block();

    // 연결 해제 응답에 유효한 사용자 ID가 있는지 확인
    if (response == null
        || !(response.get("id") instanceof Number kakaoId)
        || kakaoId.longValue() <= 0) {
      throw new KakaoOAuthException(Reason.PROVIDER_REQUEST_REJECTED);
    }

    return String.valueOf(kakaoId.longValue());
  }
}
