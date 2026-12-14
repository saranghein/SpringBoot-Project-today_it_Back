package com.todayit.member.dto.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.todayit.common.exception.InvalidRequestException;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.service.command.SignupCommand;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SignupRequestTest {

  private static final String PASSWORD_ERROR = "비밀번호는 영문, 숫자, 특수문자를 각각 1개 이상 포함해야 합니다.";

  /** 테스트용 LOCAL 회원가입 요청을 생성한다. */
  private SignupRequest localRequest(String password, String nickname) {
    return new SignupRequest(
        "test@example.com",
        "verification-token",
        password,
        nickname,
        Map.of(
            "TOS", true,
            "ACCOUNT_PRIVACY", true));
  }

  @ParameterizedTest
  @ValueSource(strings = {"123456789!", "abcdefghij!", "Abcdef12345"})
  @DisplayName("필수 문자 조합이 누락된 비밀번호는 거부한다")
  void rejectsPasswordWithoutRequiredCharacters(String password) {

    // given
    SignupRequest request = localRequest(password, "오늘이");

    // when & then
    assertThatThrownBy(request::validate)
        .isInstanceOf(InvalidRequestException.class)
        .hasMessage(PASSWORD_ERROR);
  }

  @Test
  @DisplayName("LOCAL 회원가입 시 닉네임 앞뒤 공백을 제거한다")
  void trimsLocalNickname() {
    // given
    SignupRequest request = localRequest("Abcd12345!", "  오늘이  ");

    // when
    request.validate();

    // then
    assertThat(request.nickname()).isEqualTo("오늘이");
    assertThat(request.toCommand().nickname()).isEqualTo("오늘이");
  }

  @Test
  @DisplayName("닉네임 중간 공백은 허용하지 않는다")
  void rejectsNicknameWithInternalSpaces() {
    // given
    SignupRequest request = localRequest("Abcd12345!", "  오 늘이  ");

    // when & then
    assertThatThrownBy(request::validate)
        .isInstanceOf(InvalidRequestException.class)
        .hasMessage("닉네임은 한글, 영문, 숫자만 사용할 수 있습니다.");
  }

  @Test
  @DisplayName("Command를 직접 생성해도 닉네임 공백을 제거한다")
  void trimsNicknameInCommand() {
    // given: 앞뒤 공백이 포함된 닉네임을 사용한다.
    // when
    SignupCommand command =
        new SignupCommand(
            "test@example.com", "verification-token", "Abcd12345!", "  오늘이  ", Map.of("TOS", true));

    // then
    assertThat(command.nickname()).isEqualTo("오늘이");
  }

  @Test
  @DisplayName("KAKAO 회원가입은 이메일 없이 signupToken으로 요청할 수 있다")
  void acceptsKakaoSignupWithoutEmail() {
    // given
    SignupRequest request =
        new SignupRequest(
            MemberProvider.KAKAO,
            null,
            null,
            null,
            "kakao-signup-token",
            "  카카오회원  ",
            Map.of(
                "TOS", true,
                "ACCOUNT_PRIVACY", true));

    // when
    request.validate();

    // then
    assertThat(request.nickname()).isEqualTo("카카오회원");
    assertThat(request.toCommand().provider()).isEqualTo(MemberProvider.KAKAO);
  }

  @Test
  @DisplayName("KAKAO 회원가입에서는 클라이언트가 전달한 이메일을 거부한다")
  void rejectsClientProvidedKakaoEmail() {
    // given
    SignupRequest request =
        new SignupRequest(
            MemberProvider.KAKAO,
            "user@example.com",
            null,
            null,
            "kakao-signup-token",
            "카카오회원",
            Map.of(
                "TOS", true,
                "ACCOUNT_PRIVACY", true));

    // when & then
    assertThatThrownBy(request::validate).isInstanceOf(InvalidRequestException.class);
  }

  @Test
  @DisplayName("회원가입 요청과 Command는 약관 동의 정보를 방어적으로 복사한다")
  void copiesAgreements() {
    // given
    Map<String, Boolean> agreements = new LinkedHashMap<>();
    agreements.put("TOS", true);
    agreements.put("ACCOUNT_PRIVACY", true);
    agreements.put("PROFILE_IMAGE", null);

    // when
    SignupRequest request =
        new SignupRequest(
            "test@example.com", "verification-token", "Abcd12345!", "오늘이", agreements);
    SignupCommand command =
        new SignupCommand(
            "test@example.com", "verification-token", "Abcd12345!", "오늘이", agreements);
    agreements.put("TOS", false);
    agreements.remove("PROFILE_IMAGE");

    // then
    assertThat(request.agreements())
        .containsEntry("TOS", true)
        .containsEntry("PROFILE_IMAGE", null);
    assertThat(command.agreements())
        .containsEntry("TOS", true)
        .containsEntry("PROFILE_IMAGE", null);
    assertThatThrownBy(() -> request.agreements().put("TOS", false))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> command.agreements().put("TOS", false))
        .isInstanceOf(UnsupportedOperationException.class);
  }
}
