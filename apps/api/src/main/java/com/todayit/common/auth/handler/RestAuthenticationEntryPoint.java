package com.todayit.common.auth.handler;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 인증되지 않은 사용자의 인증 필요 오류를 공통 JSON 응답으로 반환한다. */
@Component
public class RestAuthenticationEntryPoint implements AuthenticationEntryPoint {

  private static final Logger LOG = LoggerFactory.getLogger(RestAuthenticationEntryPoint.class);

  private static final String ERROR_CODE = "AUTHENTICATION_REQUIRED";
  private static final String ERROR_MESSAGE = "인증이 필요합니다.";

  private final JsonMapper jsonMapper;

  /**
   * 공통 오류 응답을 JSON으로 변환할 객체를 주입받는다.
   *
   * @param jsonMapper JSON 변환 객체
   */
  public RestAuthenticationEntryPoint(JsonMapper jsonMapper) {
    this.jsonMapper = jsonMapper;
  }

  @Override
  public void commence(
      HttpServletRequest request,
      HttpServletResponse response,
      AuthenticationException authenticationException)
      throws IOException {
    LOG.debug("인증 필요: status=401, code={}", ERROR_CODE);
    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());

    Map<String, Object> errorResponse =
        Map.of(
            "success", false,
            "code", ERROR_CODE,
            "message", ERROR_MESSAGE);

    jsonMapper.writeValue(response.getOutputStream(), errorResponse);
  }
}
