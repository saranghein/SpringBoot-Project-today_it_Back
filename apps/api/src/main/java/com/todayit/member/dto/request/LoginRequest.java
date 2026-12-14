package com.todayit.member.dto.request;

import com.todayit.common.exception.InvalidRequestException;
import com.todayit.member.service.command.LoginCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import java.nio.charset.StandardCharsets;

/**
 * 로컬 로그인 요청이다.
 *
 * @param email 로그인 이메일
 * @param password 로그인 비밀번호
 */
@Schema(description = "LOCAL 로그인 요청입니다.")
public record LoginRequest(
    @Schema(
            description =
                """
                로그인에 사용할 이메일입니다.

                - 앞뒤 공백을 제거하고 영문을 소문자로 변환하여 비교합니다.
                """,
            example = "user@example.com",
            requiredMode = Schema.RequiredMode.REQUIRED)
        String email,
    @Schema(
            description =
                """
                로그인 비밀번호입니다.

                - UTF-8 기준 최대 72바이트입니다.
                """,
            example = "ExamplePassword123!",
            format = "password",
            accessMode = Schema.AccessMode.WRITE_ONLY,
            requiredMode = Schema.RequiredMode.REQUIRED)
        String password) {

  /**
   * 요청으로 받은 로그인 정보를 서비스에 전달할 형태로 변환한다.
   *
   * @return 로그인 서비스에 전달할 정보
   */
  public LoginCommand toCommand() {
    return new LoginCommand(email, password);
  }

  /**
   * 로그인에 필요한 필수 입력값과 비밀번호 바이트 길이를 확인한다.
   *
   * @throws InvalidRequestException 이메일 또는 비밀번호가 없거나 공백이거나, 비밀번호가 UTF-8 기준 72바이트를 초과하는 경우
   */
  public void validate() {
    if (email == null || email.isBlank()) {
      throw new InvalidRequestException("이메일은 필수입니다.");
    }

    if (password == null || password.isBlank()) {
      throw new InvalidRequestException("비밀번호는 필수입니다.");
    }

    if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
      throw new InvalidRequestException("비밀번호는 UTF-8 기준 72바이트 이하로 입력해 주세요.");
    }
  }
}
