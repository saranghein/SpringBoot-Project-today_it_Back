package com.todayit.common.auth.handler;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 인증된 사용자의 접근 권한 부족 오류를 공통 JSON 응답으로 반환한다. */
@Component
public class RestAccessDeniedHandler implements AccessDeniedHandler {

  private static final Logger LOG = LoggerFactory.getLogger(RestAccessDeniedHandler.class);

  private static final String ERROR_CODE = "ACCESS_DENIED";
  private static final String ERROR_MESSAGE = "접근 권한이 없습니다.";

  private final JsonMapper jsonMapper;

  /**
   * 공통 오류 응답을 JSON으로 변환할 객체를 주입받는다.
   *
   * @param jsonMapper JSON 변환 객체
   */
  public RestAccessDeniedHandler(JsonMapper jsonMapper) {
    this.jsonMapper = jsonMapper;
  }

  @Override
  public void handle(
      HttpServletRequest request,
      HttpServletResponse response,
      AccessDeniedException accessDeniedException)
      throws IOException {
    LOG.warn("접근 권한 거부: status=403, code={}", ERROR_CODE);
    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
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
