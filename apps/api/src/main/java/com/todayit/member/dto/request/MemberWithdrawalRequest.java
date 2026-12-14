package com.todayit.member.dto.request;

import com.todayit.common.exception.InvalidRequestException;
import com.todayit.member.service.command.MemberWithdrawalCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import java.nio.charset.StandardCharsets;

/**
 * 회원 탈퇴 전 본인 확인에 필요한 정보를 전달한다.
 *
 * <p>LOCAL 회원은 password만 전달하고, GOOGLE·KAKAO 회원은 authorizationCode와 redirectUri만 전달한다.
 *
 * <p>가입 방식은 요청에서 받지 않고, 인증된 회원의 DB 정보를 기준으로 판단한다.
 *
 * @param password LOCAL 회원의 현재 비밀번호
 * @param authorizationCode GOOGLE·KAKAO에서 새로 발급받은 인가 코드
 * @param redirectUri 해당 인가 코드를 요청할 때 사용한 Redirect URI
 */
@Schema(description = "회원 탈퇴 본인 확인 요청입니다. 가입 방식에 따라 필요한 필드만 전달합니다.")
public record MemberWithdrawalRequest(
    @Schema(
            description =
                """
                LOCAL 회원의 현재 비밀번호입니다.

                - LOCAL 회원은 필수이며 UTF-8 기준 최대 72바이트입니다.
                - GOOGLE·KAKAO 회원은 생략합니다.
                """,
            example = "CurrentPassword123!",
            format = "password",
            accessMode = Schema.AccessMode.WRITE_ONLY,
            nullable = true,
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String password,
    @Schema(
            description =
                """
                탈퇴용 OAuth 인증 과정에서 새로 발급받은 인가 코드입니다.

                - GOOGLE·KAKAO 회원은 필수입니다.
                - LOCAL 회원은 생략합니다.
                """,
            example = "authorization-code",
            nullable = true,
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String authorizationCode,
    @Schema(
            description =
                """
                인가 코드를 발급받을 때 사용한 Redirect URI입니다.

                - GOOGLE·KAKAO 회원은 필수이며 인가 요청 URI와 동일해야 합니다.
                - 백엔드에 등록된 허용 URI만 사용할 수 있습니다.
                - LOCAL 회원은 생략합니다.
                """,
            example = "http://localhost:3000/oauth/google/callback",
            nullable = true,
            requiredMode = Schema.RequiredMode.NOT_REQUIRED)
        String redirectUri) {

  /**
   * 회원 탈퇴 요청 정보를 Service Command로 변환한다.
   *
   * @return 회원 탈퇴 인증 정보 Command
   */
  public MemberWithdrawalCommand toCommand() {
    return new MemberWithdrawalCommand(password, authorizationCode, redirectUri);
  }

  /**
   * 탈퇴 인증 정보의 필수값과 조합을 검증한다.
   *
   * <p>비밀번호 방식과 소셜 인증 방식을 함께 사용할 수 없다. 회원의 실제 가입 방식과 일치하는지는 Service에서 검증한다.
   *
   * @throws InvalidRequestException 인증 정보, 필드 조합 또는 비밀번호의 바이트 길이가 올바르지 않은 경우
   */
  public void validate() {
    boolean hasPassword = password != null;
    boolean hasSocialAuth = authorizationCode != null || redirectUri != null;

    if (!hasPassword && !hasSocialAuth) {
      throw new InvalidRequestException("탈퇴 인증 정보는 필수입니다.");
    }

    if (hasPassword && hasSocialAuth) {
      throw new InvalidRequestException("비밀번호와 소셜 인증 정보를 함께 전달할 수 없습니다.");
    }

    if (hasPassword) {
      if (password.isBlank()) {
        throw new InvalidRequestException("현재 비밀번호는 필수입니다.");
      }

      if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
        throw new InvalidRequestException("비밀번호는 UTF-8 기준 72바이트 이하로 입력해 주세요.");
      }

      return;
    }

    if (authorizationCode == null || authorizationCode.isBlank()) {
      throw new InvalidRequestException("인가 코드는 필수입니다.");
    }

    if (redirectUri == null || redirectUri.isBlank()) {
      throw new InvalidRequestException("Redirect URI는 필수입니다.");
    }
  }
}
