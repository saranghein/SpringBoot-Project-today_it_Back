package com.todayit.common.auth.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.todayit.common.auth.jwt.JwtTokenProvider;
import com.todayit.common.auth.token.RefreshTokenService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실제 서버의 입력 오류와 오류 디스패치가 인증 실패로 바뀌지 않는지 검증합니다. */
@ActiveProfiles("test")
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.servlet.multipart.max-file-size=1KB",
      "spring.servlet.multipart.max-request-size=4KB"
    })
class RequestErrorIntegrationTest {

  @LocalServerPort private int port;
  @Autowired private JsonMapper jsonMapper;
  @MockitoBean private JwtTokenProvider jwtTokenProvider;
  @MockitoBean private RefreshTokenService refreshTokenService;

  @Test
  @DisplayName("인증된 요청의 장소 식별자가 숫자가 아니면 400을 반환한다")
  void returnsBadRequestForInvalidPlaceIdWithValidAuthentication() throws Exception {
    // Given
    authenticate();
    String path = "/api/v1/places/not-a-number/scrap";

    // When
    HttpResponse<String> response = send(path, "POST", true);

    // Then
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(jsonMapper.readTree(response.body()).get("code").asText())
        .isEqualTo("INVALID_REQUEST");
  }

  @Test
  @DisplayName("인증된 요청의 장소 식별자가 치환되지 않은 변수이면 400을 반환한다")
  void returnsBadRequestForUnresolvedPlaceIdWithValidAuthentication() throws Exception {
    // Given
    authenticate();
    String path = "/api/v1/places/%7BplaceId%7D/scrap";

    // When
    HttpResponse<String> response = send(path, "POST", true);

    // Then
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(jsonMapper.readTree(response.body()).get("code").asText())
        .isEqualTo("INVALID_REQUEST");
  }

  @Test
  @DisplayName("공개 API의 페이지 번호가 숫자가 아니면 400을 반환한다")
  void returnsBadRequestForInvalidPageOnPublicEndpoint() throws Exception {
    // Given
    String path = "/api/v1/places?page=invalid";

    // When
    HttpResponse<String> response = send(path, "GET", false);

    // Then
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(jsonMapper.readTree(response.body()).get("code").asText())
        .isEqualTo("INVALID_REQUEST");
  }

  @Test
  @DisplayName("공개 API의 페이지 크기가 숫자가 아니면 400을 반환한다")
  void returnsBadRequestForInvalidSizeOnPublicEndpoint() throws Exception {
    // Given
    String path = "/api/v1/places?size=invalid";

    // When
    HttpResponse<String> response = send(path, "GET", false);

    // Then
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(jsonMapper.readTree(response.body()).get("code").asText())
        .isEqualTo("INVALID_REQUEST");
  }

  @Test
  @DisplayName("공개 API의 정렬 기준이 유효하지 않으면 400을 반환한다")
  void returnsBadRequestForInvalidSortOnPublicEndpoint() throws Exception {
    // Given
    String path = "/api/v1/places?sort=INVALID";

    // When
    HttpResponse<String> response = send(path, "GET", false);

    // Then
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(jsonMapper.readTree(response.body()).get("code").asText())
        .isEqualTo("INVALID_REQUEST");
  }

  @Test
  @DisplayName("인증된 요청에서 조회 경로에 POST를 보내면 405를 반환한다")
  void returnsMethodNotAllowedForPostToPlaceDetailWithValidAuthentication() throws Exception {
    // Given
    authenticate();
    String path = "/api/v1/places/scrap";

    // When
    HttpResponse<String> response = send(path, "POST", true);

    // Then
    assertThat(response.statusCode()).isEqualTo(405);
  }

  @Test
  @DisplayName("인증 없이 보호 API를 요청하면 입력값이 잘못되어도 401을 반환한다")
  void requiresAuthenticationForInvalidProtectedRequest() throws Exception {
    // Given
    String path = "/api/v1/places/invalid/scrap";

    // When
    HttpResponse<String> response = send(path, "POST", false);

    // Then
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(jsonMapper.readTree(response.body()).get("code").asText())
        .isEqualTo("AUTHENTICATION_REQUIRED");
  }

  @Test
  @DisplayName("인증 없이 오류 경로를 직접 요청하면 401을 반환한다")
  void requiresAuthenticationForDirectErrorEndpointRequest() throws Exception {
    // Given
    String path = "/error";

    // When
    HttpResponse<String> response = send(path, "GET", false);

    // Then
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(jsonMapper.readTree(response.body()).get("code").asText())
        .isEqualTo("AUTHENTICATION_REQUIRED");
  }

  @Test
  @DisplayName("로그인 요청 본문이 없으면 400을 반환한다")
  void returnsBadRequestForMissingLoginBody() throws Exception {
    // Given
    String path = "/api/v1/auth/login";

    // When
    HttpResponse<String> response = send(path, "POST", false);

    // Then
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(jsonMapper.readTree(response.body()).get("code").asText())
        .isEqualTo("INVALID_REQUEST");
  }

  @ParameterizedTest
  @CsvSource({
    "POST, /api/v1/auth/login, false",
    "POST, /api/v1/auth/oauth/google, false",
    "POST, /api/v1/auth/oauth/kakao, false",
    "POST, /api/v1/auth/signup, false",
    "POST, /api/v1/auth/logout, true",
    "POST, /api/v1/auth/emails/verification, false",
    "POST, /api/v1/auth/emails/verification/confirm, false",
    "PATCH, /api/v1/auth/password, false",
    "POST, /api/v1/auth/refresh, false",
    "PATCH, /api/v1/members/me, true",
    "POST, /api/v1/members/me, true",
    "POST, /api/v1/members/me/profile-image, true"
  })
  @DisplayName("지원하지 않는 회원 및 인증 API 요청 형식은 공통 415 오류 응답을 반환한다")
  void returnsUnsupportedMediaType(String method, String path, boolean authenticated)
      throws Exception {
    // given
    if (authenticated) {
      authenticate();
    }

    // when
    HttpResponse<String> response =
        send(path, method, authenticated, "text/plain", HttpRequest.BodyPublishers.ofString("{}"));

    // then
    assertErrorResponse(response, 415, "UNSUPPORTED_MEDIA_TYPE", "지원하지 않는 요청 형식입니다.");
  }

  @Test
  @DisplayName("회원가입 request 파트의 Content-Type이 잘못되면 공통 415 오류 응답을 반환한다")
  void rejectsUnsupportedSignupRequestPart() throws Exception {
    // given
    String body =
        "--test-boundary\r\n"
            + "Content-Disposition: form-data; name=\"request\"\r\n"
            + "Content-Type: text/plain\r\n\r\n"
            + "{}\r\n--test-boundary--\r\n";

    // when
    HttpResponse<String> response =
        send(
            "/api/v1/auth/signup",
            "POST",
            false,
            "multipart/form-data; boundary=test-boundary",
            HttpRequest.BodyPublishers.ofString(body));

    // then
    assertErrorResponse(response, 415, "UNSUPPORTED_MEDIA_TYPE", "지원하지 않는 요청 형식입니다.");
  }

  @ParameterizedTest
  @CsvSource({"/api/v1/auth/signup, false", "/api/v1/members/me/profile-image, true"})
  @DisplayName("Multipart 파일 크기 제한을 초과하면 공통 413 오류 응답을 반환한다")
  void rejectsOversizedMultipartFile(String path, boolean authenticated) throws Exception {
    // given
    if (authenticated) {
      authenticate();
    }
    String body =
        "--test-boundary\r\n"
            + "Content-Disposition: form-data; name=\"file\"; filename=\"profile.png\"\r\n"
            + "Content-Type: image/png\r\n\r\n"
            + "x".repeat(1025)
            + "\r\n--test-boundary--\r\n";

    // when
    HttpResponse<String> response =
        send(
            path,
            "POST",
            authenticated,
            "multipart/form-data; boundary=test-boundary",
            HttpRequest.BodyPublishers.ofString(body));

    // then
    assertErrorResponse(response, 413, "PAYLOAD_TOO_LARGE", "요청 크기가 허용 범위를 초과했습니다.");
  }

  @Test
  @DisplayName("개별 파일 크기가 유효해도 전체 Multipart 요청 크기가 초과하면 413을 반환한다")
  void rejectsOversizedMultipartRequest() throws Exception {
    // given
    String part =
        "--test-boundary\r\n"
            + "Content-Disposition: form-data; name=\"file\"; filename=\"profile.png\"\r\n"
            + "Content-Type: image/png\r\n\r\n"
            + "x".repeat(900)
            + "\r\n";
    String body = part.repeat(5) + "--test-boundary--\r\n";

    // when
    HttpResponse<String> response =
        send(
            "/api/v1/auth/signup",
            "POST",
            false,
            "multipart/form-data; boundary=test-boundary",
            HttpRequest.BodyPublishers.ofString(body));

    // then
    assertErrorResponse(response, 413, "PAYLOAD_TOO_LARGE", "요청 크기가 허용 범위를 초과했습니다.");
  }

  /**
   * 실제 HTTP 응답의 상태와 공통 오류 응답 필드를 확인한다.
   *
   * @param response 서버에서 반환한 HTTP 응답
   * @param status 예상 HTTP 상태
   * @param code 예상 오류 코드
   * @param message 예상 오류 메시지
   */
  private void assertErrorResponse(
      HttpResponse<String> response, int status, String code, String message) {
    assertThat(response.statusCode()).isEqualTo(status);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(contentType -> assertThat(contentType).startsWith("application/json"));
    JsonNode error = jsonMapper.readTree(response.body());
    assertThat(error.get("success").asBoolean()).isFalse();
    assertThat(error.get("code").asText()).isEqualTo(code);
    assertThat(error.get("message").asText()).isEqualTo(message);
    assertThat(error.has("data")).isFalse();
  }

  private void authenticate() {
    when(jwtTokenProvider.validateToken("test-access-token")).thenReturn(true);
    when(jwtTokenProvider.getMemberId("test-access-token")).thenReturn("member-1");
    when(jwtTokenProvider.getSessionId("test-access-token")).thenReturn("session-1");
    when(jwtTokenProvider.getRoles("test-access-token")).thenReturn(List.of("USER"));
    when(refreshTokenService.isSessionActive("session-1", "member-1")).thenReturn(true);
  }

  private HttpResponse<String> send(String path, String method, boolean authenticated)
      throws Exception {
    return send(
        path, method, authenticated, "application/json", HttpRequest.BodyPublishers.noBody());
  }

  private HttpResponse<String> send(
      String path,
      String method,
      boolean authenticated,
      String contentType,
      HttpRequest.BodyPublisher body)
      throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", contentType)
            .method(method, body);
    if (authenticated) {
      request.header("Authorization", "Bearer test-access-token");
    }
    try (HttpClient client = HttpClient.newHttpClient()) {
      return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
  }

  @ParameterizedTest(name = "{index} => {0} {1}")
  @DisplayName("회원 프로필 API는 인증 없이 접근하면 401을 반환한다")
  @CsvSource({
    "PATCH, /api/v1/members/me",
    "GET, /api/v1/members/me",
    "DELETE, /api/v1/members/me/profile-image"
  })
  void requiresAuthenticationForMemberProfileEndpoints(String method, String path)
      throws Exception {

    // given: 전달받은 HTTP 메서드와 경로를 인증 없이 호출한다.
    // when
    HttpResponse<String> response = send(path, method, false);

    // then
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(jsonMapper.readTree(response.body()).get("code").asText())
        .isEqualTo("AUTHENTICATION_REQUIRED");
  }
}
