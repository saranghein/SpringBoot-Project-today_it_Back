package com.todayit.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import com.todayit.common.auth.service.LoginAttemptService;
import com.todayit.common.auth.token.RefreshTokenService;
import com.todayit.common.auth.token.RefreshTokenSession;
import com.todayit.member.client.external.ResendEmailClient;
import com.todayit.member.exception.InvalidEmailVerificationTokenException;
import com.todayit.member.exception.LoginFailedException;
import com.todayit.member.exception.LoginLockedException;
import com.todayit.member.service.command.LoginCommand;
import com.todayit.member.service.model.LoginResult;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** 실제 PostgreSQL과 Redis를 이용해 비밀번호 재설정 및 롤백을 검증한다. */
@Testcontainers
@ActiveProfiles("test")
@SpringBootTest
@DisplayName("비밀번호 재설정 통합 테스트")
class PasswordResetIntegrationTest {

  private static final String OLD_PASSWORD = "OldPassword123!";
  private static final String NEW_PASSWORD = "NewPassword123!";
  private static final String WRONG_PASSWORD = "WrongPassword123!";

  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("postgres:17-alpine")
          .withDatabaseName("todayit")
          .withUsername("todayit")
          .withPassword("test-password")
          .withUrlParam("currentSchema", "todayit");

  @Container
  static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

  @DynamicPropertySource
  static void redisProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.data.redis.host", REDIS::getHost);
    registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private StringRedisTemplate redisTemplate;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private LoginFacade loginFacade;
  @Autowired private PasswordResetService passwordResetService;
  @Autowired private EmailVerificationService emailVerificationService;
  @Autowired private RefreshTokenService refreshTokenService;

  @MockitoSpyBean private LoginAttemptService loginAttemptService;
  @MockitoBean private ResendEmailClient resendEmailClient;

  private String memberId;
  private String email;

  @BeforeEach
  void setUp() {
    memberId = UUID.randomUUID().toString();
    email = "reset-" + memberId.substring(0, 8) + "@test.com";

    // 기존 회원가입과 동일한 BCrypt 해시를 저장한다.
    jdbc.update(
        """
                    INSERT INTO member
                        (member_id, email, password, provider, nickname)
                    VALUES (?, ?, ?, 'LOCAL', ?)
                    """,
        memberId,
        email,
        passwordEncoder.encode(OLD_PASSWORD),
        "재설정" + memberId.substring(0, 8));

    // 실제 로그인 시 USER 권한 조회가 가능하도록 연결한다.
    jdbc.update(
        """
                    INSERT INTO member_roles (member_id, roles_id)
                    SELECT ?, roles_id
                    FROM roles
                    WHERE name = 'USER'
                    """,
        memberId);
  }

  @AfterEach
  void tearDown() {
    // Spy에 설정한 실패 동작을 복구한다.
    reset(loginAttemptService);

    // 테스트 회원의 Redis 세션 및 로그인 실패 기록을 정리한다.
    refreshTokenService.deleteAll(memberId);
    redisTemplate.delete("auth:login:attempt:" + email);

    // 외래 키 관계를 정리한 뒤 테스트 회원을 삭제한다.
    jdbc.update("DELETE FROM member_roles WHERE member_id = ?", memberId);
    jdbc.update("DELETE FROM member WHERE member_id = ?", memberId);
  }

  @Test
  @DisplayName("5회 로그인 실패 후 비밀번호를 재설정하면 잠금이 해제되고 새 비밀번호로 로그인한다")
  void resetsLockedAccountAndLogsInWithNewPassword() {

    // given: 비밀번호 재설정 전 생성된 세션이다.
    LoginResult existingLogin = loginFacade.login(new LoginCommand(email, OLD_PASSWORD));

    // 기존 비밀번호로 다섯 번 로그인에 실패해 계정을 잠근다.
    for (int attempt = 0; attempt < 4; attempt++) {
      assertThrows(
          LoginFailedException.class,
          () -> loginFacade.login(new LoginCommand(email, WRONG_PASSWORD)));
    }

    assertThrows(
        LoginLockedException.class,
        () -> loginFacade.login(new LoginCommand(email, WRONG_PASSWORD)));

    assertThat(loginAttemptService.isLocked(email)).isTrue();

    String resetToken = issuePasswordResetToken();

    // when: 이메일 인증 토큰으로 비밀번호를 변경한다.
    passwordResetService.resetPassword(resetToken, NEW_PASSWORD);

    // then: 잠금이 해제되고 이전 비밀번호로는 로그인할 수 없다.
    assertThat(loginAttemptService.isLocked(email)).isFalse();

    assertThrows(
        LoginFailedException.class, () -> loginFacade.login(new LoginCommand(email, OLD_PASSWORD)));

    // 새 비밀번호로 다시 로그인할 수 있다.
    LoginResult newLogin = loginFacade.login(new LoginCommand(email, NEW_PASSWORD));

    assertThat(newLogin.accessToken()).isNotBlank();
    assertThat(newLogin.refreshToken()).isNotBlank();
    assertThat(loginAttemptService.isLocked(email)).isFalse();

    // 정책에 따라 기존 Refresh Token은 삭제하지 않는다.
    assertThat(refreshTokenService.findSession(existingLogin.refreshToken()))
        .map(RefreshTokenSession::memberId)
        .contains(memberId);

    // 재설정 성공 후 동일 토큰 재사용은 불가능해야 한다.
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> passwordResetService.resetPassword(resetToken, NEW_PASSWORD));
  }

  @Test
  @DisplayName("로그인 실패 기록 초기화에 실패하면 비밀번호 DB 변경을 롤백한다")
  void rollsBackPasswordWhenLoginUnlockFails() {

    // given: 기존 이메일 인증 절차로 resetToken을 발급한다.
    String resetToken = issuePasswordResetToken();

    // Redis 잠금 해제 실패를 주입한다.
    doThrow(new DataAccessResourceFailureException("테스트 Redis 오류"))
        .when(loginAttemptService)
        .resetFailures(email);

    // when: 비밀번호 저장 이후 Redis 처리에서 예외가 발생한다.
    assertThrows(
        DataAccessResourceFailureException.class,
        () -> passwordResetService.resetPassword(resetToken, NEW_PASSWORD));

    // then: PostgreSQL에는 기존 비밀번호가 남아 있어야 한다.
    String storedPassword =
        jdbc.queryForObject(
            "SELECT password FROM member WHERE member_id = ?", String.class, memberId);

    assertThat(passwordEncoder.matches(OLD_PASSWORD, storedPassword)).isTrue();

    assertThat(passwordEncoder.matches(NEW_PASSWORD, storedPassword)).isFalse();

    // Redis에서 이미 소비된 토큰은 복구하지 않는다.
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> emailVerificationService.findPasswordResetMemberId(resetToken));
  }

  /**
   * 외부 메일 발송만 Mock으로 대체하고 실제 Redis 인증 과정을 실행한다.
   *
   * @return 인증 완료 후 발급된 비밀번호 재설정 토큰
   */
  private String issuePasswordResetToken() {
    passwordResetService.requestVerificationCode(email);

    // 실제 사용자에게 이메일로 전송될 6자리 인증번호를 가져온다.
    ArgumentCaptor<String> codeCaptor = ArgumentCaptor.forClass(String.class);

    verify(resendEmailClient).sendVerificationCode(eq(email), codeCaptor.capture());

    // 실제 Redis에 저장된 인증번호를 확인해 resetToken을 발급한다.
    return passwordResetService
        .confirmVerificationCode(email, codeCaptor.getValue())
        .verificationToken();
  }
}
