package com.todayit.member.dto.response;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.todayit.member.service.model.MemberLoginResult;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LoginResponseTest {

  @Test
  @DisplayName("회원 로그인 결과는 권한 목록을 방어적으로 복사한다")
  void copiesMemberLoginResultRoles() {
    // given
    List<String> roles = new ArrayList<>(List.of("USER"));

    // when
    MemberLoginResult result = new MemberLoginResult("member-id", "오늘이", false, roles);
    roles.add("ADMIN");

    // then
    assertThat(result.roles()).containsExactly("USER");
    assertThatThrownBy(() -> result.roles().add("ADMIN"))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  @DisplayName("로그인 회원 응답은 권한 목록을 방어적으로 복사한다")
  void copiesMemberResponseRoles() {
    // given
    List<String> roles = new ArrayList<>(List.of("USER"));

    // when
    LoginResponse.MemberResponse response =
        new LoginResponse.MemberResponse("member-id", "오늘이", false, roles);
    roles.clear();

    // then
    assertThat(response.roles()).containsExactly("USER");
    assertThatThrownBy(() -> response.roles().add("ADMIN"))
        .isInstanceOf(UnsupportedOperationException.class);
  }
}
