package com.todayit.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.todayit.common.auth.jwt.JwtTokenProvider;
import com.todayit.common.auth.token.RefreshTokenService;
import com.todayit.common.auth.token.RefreshTokenSession;
import com.todayit.common.exception.BusinessException;
import com.todayit.common.exception.InvalidRequestException;
import com.todayit.common.file.client.FileStorage;
import com.todayit.common.file.exception.FileStorageException;
import com.todayit.course.exception.CourseErrorCode;
import com.todayit.course.exception.CourseException;
import com.todayit.course.service.CourseCommandService;
import com.todayit.course.service.CourseFacade;
import com.todayit.course.service.model.CourseDetailResult;
import com.todayit.member.client.external.GoogleIdentity;
import com.todayit.member.client.external.KakaoIdentity;
import com.todayit.member.client.external.ResendEmailClient;
import com.todayit.member.dto.request.SignupRequest;
import com.todayit.member.entity.EmailVerificationPurpose;
import com.todayit.member.entity.Member;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.InvalidEmailVerificationTokenException;
import com.todayit.member.exception.LoginFailedException;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.repository.MemberRepository;
import com.todayit.member.service.command.LoginCommand;
import com.todayit.member.service.command.MemberWithdrawalCommand;
import com.todayit.member.service.command.SignupCommand;
import com.todayit.member.service.model.LoginResult;
import com.todayit.member.service.model.MemberLoginResult;
import com.todayit.member.service.model.SignupResult;
import com.todayit.member.service.model.SignupResult.ProfileImageStatus;
import com.todayit.member.service.model.TokenRefreshResult;
import io.jsonwebtoken.JwtException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제 PostgreSQL과 Redis를 이용해 회원 탈퇴의 데이터 정리 및 인증 관련 요청의 동시성을 검증한다.
 *
 * <p>로그인, 비밀번호 재설정, 토큰 갱신과 회원 탈퇴의 경합 및 탈퇴 이후 재가입과 기존 서비스 데이터 유지 여부를 확인한다.
 */
@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(properties = {"OPENAPI_ENABLED=true", "spring.jpa.open-in-view=true"})
@AutoConfigureMockMvc
@DisplayName("회원 탈퇴 및 인증정보 처리 통합 테스트")
class MemberWithdrawalConcurrencyTest {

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
  @Autowired private LoginFacade loginFacade;
  @Autowired private MemberProfileFacade memberProfileFacade;
  @Autowired private MemberRepository memberRepository;
  @MockitoSpyBean private JwtTokenProvider jwtTokenProvider;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private SignupProofService signupProofService;
  @Autowired private GoogleSignupTokenService googleSignupTokenService;
  @Autowired private SignupService signupService;
  @Autowired private SignupFacade signupFacade;
  @Autowired private PasswordResetService passwordResetService;
  @Autowired private TokenRefreshService tokenRefreshService;
  @Autowired private KakaoSignupTokenService kakaoSignupTokenService;
  @Autowired private MemberWithdrawalService memberWithdrawalService;
  @Autowired private LoginRequestService loginRequestService;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private MockMvc mockMvc;
  @Autowired private JsonMapper jsonMapper;

  @MockitoSpyBean private EmailVerificationService emailVerificationService;
  @MockitoBean private ResendEmailClient resendEmailClient;
  @MockitoBean private FileStorage fileStorage;
  @MockitoSpyBean private RefreshTokenService refreshTokenService;
  @MockitoSpyBean private MemberLoginService memberLoginService;
  @Autowired private CourseCommandService courseCommandService;
  @Autowired private CourseFacade courseFacade;

  private String memberId;
  private String otherMemberId;
  private Integer placeId;
  private Integer regionId;

  @BeforeEach
  void setUp() {
    memberId = UUID.randomUUID().toString();
    otherMemberId = null;
    placeId = null;
    regionId = null;
    jdbc.update(
        "INSERT INTO member (member_id, nickname, provider) VALUES (?, ?, 'GOOGLE')",
        memberId,
        "동시성-" + memberId);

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
    // 테스트에서 설치한 Spy 동작을 해제하고 Redis 및 DB 데이터를 정리한다.
    reset(refreshTokenService, memberLoginService, emailVerificationService, jwtTokenProvider);
    refreshTokenService.deleteAll(memberId);
    deleteMemberFixture(memberId);
    if (otherMemberId != null) {
      refreshTokenService.deleteAll(otherMemberId);
      deleteMemberFixture(otherMemberId);
    }
    if (placeId != null) {
      jdbc.update("DELETE FROM place WHERE place_id = ?", placeId);
    }
    if (regionId != null) {
      jdbc.update("DELETE FROM region WHERE region_id = ?", regionId);
    }
  }

  @Test
  @DisplayName("로그인이 먼저 락을 얻으면 이후 탈퇴가 발급된 세션까지 삭제한다")
  void withdrawalRemovesSessionCreatedByEarlierLogin() throws Exception {
    // given
    CountDownLatch beforeCreate = new CountDownLatch(1);
    CountDownLatch continueCreate = new CountDownLatch(1);

    doAnswer(
            invocation -> {
              pauseRequest(beforeCreate, continueCreate);
              return invocation.callRealMethod();
            })
        .when(refreshTokenService)
        .create(memberId);

    // when
    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      Future<LoginResult> login =
          executor.submit(() -> loginFacade.issueTokens(authenticatedMember()));

      try {
        assertThat(beforeCreate.await(10, TimeUnit.SECONDS)).as("로그인 세션 생성 직전").isTrue();

        Future<?> withdrawal = executor.submit(() -> memberProfileFacade.withdraw(memberId));

        // 로그인 트랜잭션이 회원 행을 잠가 탈퇴 UPDATE가 DB에서 대기하는지 검증한다.
        awaitBlockedRequest();
        continueCreate.countDown();

        LoginResult issued = login.get(20, TimeUnit.SECONDS);
        withdrawal.get(20, TimeUnit.SECONDS);

        // then
        assertInactiveMember();
        assertThat(
                refreshTokenService.isSessionActive(
                    jwtTokenProvider.getSessionId(issued.accessToken()), memberId))
            .isFalse();
        assertThat(refreshTokenService.findSession(issued.refreshToken())).isEmpty();
      } finally {
        continueCreate.countDown();
      }
    }
  }

  @Test
  @DisplayName("탈퇴가 먼저 락을 얻으면 대기하던 로그인의 세션 발급을 거부한다")
  void loginCannotCreateSessionAfterWithdrawal() throws Exception {
    // given
    CountDownLatch beforeDelete = new CountDownLatch(1);
    CountDownLatch continueDelete = new CountDownLatch(1);

    doAnswer(
            invocation -> {
              pauseRequest(beforeDelete, continueDelete);
              return invocation.callRealMethod();
            })
        .when(refreshTokenService)
        .deleteAll(memberId);

    // when
    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      Future<?> withdrawal = executor.submit(() -> memberProfileFacade.withdraw(memberId));

      try {
        assertThat(beforeDelete.await(10, TimeUnit.SECONDS)).as("탈퇴가 행 락을 획득한 상태").isTrue();

        Future<LoginResult> login =
            executor.submit(() -> loginFacade.issueTokens(authenticatedMember()));

        // 탈퇴 트랜잭션이 회원 행을 잠가 로그인이 DB에서 대기하는지 검증한다.
        awaitBlockedRequest();
        continueDelete.countDown();

        withdrawal.get(20, TimeUnit.SECONDS);
        // then
        assertLoginRejected(login);
        assertInactiveMember();
        assertNoLoginSessions();
      } finally {
        continueDelete.countDown();
      }
    }
  }

  @Test
  @DisplayName("로컬 로그인에서 읽은 회원 상태가 오래됐더라도 탈퇴 후 세션을 발급하지 않는다")
  void localLoginRechecksStatusAfterConcurrentWithdrawal() throws Exception {
    // given
    CountDownLatch afterInitialRead = new CountDownLatch(1);
    CountDownLatch continueLogin = new CountDownLatch(1);

    doAnswer(
            invocation -> {
              // LoginFacade.login()의 영속성 컨텍스트에 회원 엔티티를 먼저 적재한다.
              Member cachedMember = memberRepository.findById(memberId).orElseThrow();
              assertThat(cachedMember.isActive()).isTrue();
              pauseRequest(afterInitialRead, continueLogin);
              return authenticatedMember();
            })
        .when(memberLoginService)
        .login(any(LoginCommand.class));

    // when
    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      Future<LoginResult> login =
          executor.submit(() -> loginFacade.login(new LoginCommand("test@example.com", "test")));

      try {
        assertThat(afterInitialRead.await(10, TimeUnit.SECONDS)).as("로컬 로그인 첫 회원 조회 완료").isTrue();
        memberProfileFacade.withdraw(memberId);
        continueLogin.countDown();

        // then
        assertLoginRejected(login);
        assertInactiveMember();
        assertNoLoginSessions();
      } finally {
        continueLogin.countDown();
      }
    }
  }

  @Test
  @DisplayName("Redis 전체 세션 삭제 실패 시 회원 탈퇴 DB 변경을 롤백한다")
  void rollsBackWithdrawalWhenSessionDeletionFails() {
    // given: 개인 코스가 존재하고 Redis 세션 삭제 중 오류 발생
    int privateCourseId = insertCourse(memberId, "ACTIVE", "PRIVATE");
    doThrow(new IllegalStateException("테스트 Redis 오류"))
        .when(refreshTokenService)
        .deleteAll(memberId);

    // when: 회원 탈퇴 요청
    assertThrows(IllegalStateException.class, () -> memberProfileFacade.withdraw(memberId));

    // then: 실제 PostgreSQL에서 활성 상태가 유지되어야 한다.
    Boolean active =
        jdbc.queryForObject(
            "SELECT is_active FROM member WHERE member_id = ?", Boolean.class, memberId);

    assertThat(active).isTrue();

    Member member = memberRepository.findById(memberId).orElseThrow();

    assertThat(member.getWithdrawnAt()).isNull();

    assertThat(member.getNickname()).isEqualTo("동시성-" + memberId);

    assertThat(memberRepository.findRoleNamesByMemberId(memberId)).contains("USER");
    assertThat(findCourseIds(memberId)).containsExactly(privateCourseId);
  }

  private MemberLoginResult authenticatedMember() {
    return new MemberLoginResult(memberId, "동시성회원", false, List.of("USER"));
  }

  private void assertInactiveMember() {
    assertThat(
            jdbc.queryForObject(
                "SELECT is_active FROM member WHERE member_id = ?", Boolean.class, memberId))
        .isFalse();
  }

  private void assertNoLoginSessions() {
    assertThat(redisTemplate.opsForSet().size("auth:refresh:member:" + memberId)).isZero();
  }

  private void assertLoginRejected(Future<LoginResult> login) {
    ExecutionException failure =
        assertThrows(ExecutionException.class, () -> login.get(20, TimeUnit.SECONDS));
    assertThat(failure.getCause())
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));
  }

  private void awaitBlockedRequest() throws InterruptedException {
    // 다른 테스트가 아닌 이 컨테이너에서 회원 행 락을 기다리는 요청을 확인한다.
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      Integer blocked =
          jdbc.queryForObject(
              """
                                            SELECT COUNT(*)
                                            FROM pg_stat_activity
                                            WHERE datname = current_database()
                                              AND cardinality(pg_blocking_pids(pid)) > 0
                                            """,
              Integer.class);
      if (blocked != null && blocked >= 1) {
        return;
      }
      Thread.sleep(25);
    }
    throw new AssertionError("PostgreSQL 회원 행 락 대기를 확인하지 못했습니다.");
  }

  @Test
  @DisplayName("LOCAL 회원 탈퇴 시 개인정보와 권한을 제거하고 회원 행은 유지한다")
  void clearsLocalMemberPersonalInformation() {
    // given
    String email = "withdraw-" + memberId + "@test.com";

    jdbc.update(
        """
                    UPDATE member
                    SET provider = 'LOCAL',
                        email = ?,
                        password = 'encoded-password',
                        preferred_theme = ARRAY['조용함']::varchar(20)[],
                        nickname_updated_at = CURRENT_TIMESTAMP
                    WHERE member_id = ?
                    """,
        email,
        memberId);

    // when
    memberProfileFacade.withdraw(memberId);

    // then
    Member member = memberRepository.findById(memberId).orElseThrow();

    assertThat(member.isActive()).isFalse();
    assertThat(member.getEmail()).isNull();
    assertThat(member.getPassword()).isNull();
    assertThat(member.getProviderUserId()).isNull();
    assertThat(member.getNickname()).isEqualTo("withdrawn_" + memberId);
    assertThat(member.getNicknameUpdatedAt()).isNull();
    assertThat(member.getPreferredRegion()).isNull();
    assertThat(member.getPreferredThemes()).isEmpty();
    assertThat(member.getRegisteredProfileImage()).isNull();
    assertThat(member.getWithdrawnAt()).isNotNull();

    assertThat(memberRepository.findRoleNamesByMemberId(memberId)).isEmpty();

    assertNoLoginSessions();
  }

  @Test
  @DisplayName("소셜 회원 탈퇴 시 제공자의 사용자 고유 ID를 제거한다")
  void clearsSocialMemberIdentifier() {
    // given
    jdbc.update(
        """
                UPDATE member
                SET provider_user_id = ?
                WHERE member_id = ?
                """,
        "google-user-" + memberId,
        memberId);

    // when
    memberProfileFacade.withdraw(memberId);

    // then
    Member member = memberRepository.findById(memberId).orElseThrow();

    assertThat(member.isActive()).isFalse();
    assertThat(member.getProviderUserId()).isNull();
    assertThat(member.getWithdrawnAt()).isNotNull();

    assertThat(memberRepository.findRoleNamesByMemberId(memberId)).isEmpty();
  }

  @Test
  @DisplayName("회원 탈퇴 시 기존 코스와 유효 반응을 유지한다")
  void preservesExistingCoursesAfterWithdrawal() {
    // given
    int publicCourseId = insertCourse(memberId, "ACTIVE", "PUBLIC");
    int privateCourseId = insertCourse(memberId, "ACTIVE", "PRIVATE");
    int draftCourseId = insertCourse(memberId, "DRAFT", "PRIVATE");
    int publicDraftCourseId = insertCourse(memberId, "DRAFT", "PUBLIC");
    int deletedCourseId = insertCourse(memberId, "DELETED", "PUBLIC");
    int deletedAtCourseId = insertCourse(memberId, "ACTIVE", "PUBLIC");
    jdbc.update(
        "UPDATE course SET deleted_at = CURRENT_TIMESTAMP WHERE course_id = ?", deletedAtCourseId);

    otherMemberId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO member (member_id, nickname, provider) VALUES (?, ?, 'GOOGLE')",
        otherMemberId,
        "복사본-" + otherMemberId);
    int otherCourseId = insertCourse(otherMemberId, "ACTIVE", "PUBLIC");

    placeId =
        jdbc.queryForObject(
            """
                    INSERT INTO place (name, latitude, longitude, address, category, is_active, is_deleted)
                    VALUES ('탈퇴 테스트 장소', 37.5, 127.0, '테스트 주소', 'CAFE_DESSERT', TRUE, FALSE)
                    RETURNING place_id
                    """,
            Integer.class);
    regionId =
        jdbc.queryForObject(
            """
                    INSERT INTO region (sido_code, sigungu_code, sido_name, sigungu_name)
                    VALUES ('99', '999', '테스트시', '테스트구')
                    RETURNING region_id
                    """,
            Integer.class);
    int themeId =
        jdbc.queryForObject("SELECT MIN(theme_id) FROM theme WHERE name = '감성적'", Integer.class);

    for (int courseId : List.of(publicCourseId, privateCourseId, draftCourseId)) {
      jdbc.update(
          "INSERT INTO course_place (course_id, place_id, \"order\", stay_minute) VALUES (?, ?, 1, 30)",
          courseId,
          placeId);
      jdbc.update(
          "INSERT INTO region_course (course_id, region_id) VALUES (?, ?)", courseId, regionId);
      jdbc.update(
          "INSERT INTO course_theme (course_id, theme_id) VALUES (?, ?)", courseId, themeId);
    }

    int copiedCourseId =
        courseCommandService.copyCourse(otherMemberId, publicCourseId).getCourseId();

    for (int courseId : List.of(publicCourseId, privateCourseId, otherCourseId)) {
      jdbc.update(
          "INSERT INTO course_member_like (member_id, course_id) VALUES (?, ?), (?, ?)",
          memberId,
          courseId,
          otherMemberId,
          courseId);
      jdbc.update(
          """
              INSERT INTO course_scrap (member_id, course_id, is_active, is_delete)
              VALUES (?, ?, TRUE, FALSE), (?, ?, TRUE, FALSE)
              """,
          memberId,
          courseId,
          otherMemberId,
          courseId);
    }
    jdbc.update(
        "INSERT INTO place_scrap (member_id, place_id, is_deleted) VALUES (?, ?, FALSE)",
        memberId,
        placeId);

    // when: 테스트 자체에는 트랜잭션을 걸지 않아 실제 탈퇴 커밋을 확인한다.
    memberProfileFacade.withdraw(memberId);

    // then
    assertInactiveMember();
    assertThat(findCourseIds(memberId))
        .containsExactlyInAnyOrder(
            publicCourseId,
            privateCourseId,
            draftCourseId,
            publicDraftCourseId,
            deletedCourseId,
            deletedAtCourseId);
    assertThat(findCourseIds(otherMemberId))
        .containsExactlyInAnyOrder(otherCourseId, copiedCourseId);

    for (int courseId : List.of(privateCourseId, draftCourseId)) {
      assertThat(countCourseRows("course", courseId)).isEqualTo(1);
      assertThat(countCourseRows("course_place", courseId)).isEqualTo(1);
      assertThat(countCourseRows("region_course", courseId)).isEqualTo(1);
      assertThat(countCourseRows("course_theme", courseId)).isEqualTo(1);
    }
    assertThat(countCourseRows("course_member_like", privateCourseId)).isEqualTo(2);
    assertThat(countCourseRows("course_scrap", privateCourseId)).isEqualTo(2);
    assertThat(countCourseRows("course_place", publicCourseId)).isEqualTo(1);
    assertThat(countCourseRows("region_course", publicCourseId)).isEqualTo(1);
    assertThat(countCourseRows("course_theme", publicCourseId)).isEqualTo(1);
    assertThat(countCourseRows("course_place", copiedCourseId)).isEqualTo(1);
    assertThat(countCourseRows("course_member_like", publicCourseId)).isEqualTo(2);
    assertThat(countCourseRows("course_scrap", publicCourseId)).isEqualTo(2);
    assertThat(countCourseRows("course_member_like", otherCourseId)).isEqualTo(2);
    assertThat(countCourseRows("course_scrap", otherCourseId)).isEqualTo(2);

    // 탈퇴 회원과 다른 회원의 스크랩이 모두 유효 상태로 유지되는지 확인한다.
    for (int courseId : List.of(publicCourseId, privateCourseId, otherCourseId)) {
      for (String scrapMemberId : List.of(memberId, otherMemberId)) {
        assertThat(
                jdbc.queryForObject(
                    """
                        SELECT COUNT(*)
                        FROM course_scrap
                        WHERE member_id = ?
                          AND course_id = ?
                          AND is_active = TRUE
                          AND is_delete = FALSE
                        """,
                    Integer.class,
                    scrapMemberId,
                    courseId))
            .isEqualTo(1);
      }
    }

    assertThat(
            jdbc.queryForObject(
                """
                    SELECT COUNT(*)
                    FROM place_scrap
                    WHERE member_id = ?
                      AND place_id = ?
                      AND is_deleted = FALSE
                    """,
                Integer.class,
                memberId,
                placeId))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM place WHERE place_id = ?", Integer.class, placeId))
        .isEqualTo(1);

    // 탈퇴 회원의 공개 코스는 기존 조회 정책에 따라 조회할 수 있다.
    CourseDetailResult courseDetail = courseFacade.getCourseDetail(publicCourseId, otherMemberId);

    // 탈퇴 회원의 개인정보 대신 기본 작성자 정보를 반환한다.
    assertThat(courseDetail.courseId()).isEqualTo(publicCourseId);
    assertThat(courseDetail.authorDisplayName()).isEqualTo("ToDayIt");
    assertThat(courseDetail.authorProfileImageUrl()).isNull();
    assertThat(courseDetail.isWriter()).isFalse();

    // 다른 회원이 등록한 기존 좋아요와 스크랩 상태를 유지한다.
    assertThat(courseDetail.liked()).isTrue();
    assertThat(courseDetail.scrapped()).isTrue();

    // 비회원도 탈퇴 회원의 공개 코스를 조회할 수 있다.
    CourseDetailResult anonymousDetail = courseFacade.getCourseDetail(publicCourseId, null);

    assertThat(anonymousDetail.authorDisplayName()).isEqualTo("ToDayIt");
    assertThat(anonymousDetail.authorProfileImageUrl()).isNull();
    assertThat(anonymousDetail.isWriter()).isFalse();
    assertThat(anonymousDetail.liked()).isFalse();
    assertThat(anonymousDetail.scrapped()).isFalse();

    // 탈퇴하더라도 비공개 코스가 외부에 공개되어서는 안 된다.
    CourseException privateCourseFailure =
        assertThrows(
            CourseException.class,
            () -> courseFacade.getCourseDetail(privateCourseId, otherMemberId));

    assertThat(privateCourseFailure.getErrorCode()).isEqualTo(CourseErrorCode.NOT_FOUND);

    // 비회원도 비공개 코스를 조회할 수 없다.
    CourseException anonymousFailure =
        assertThrows(
            CourseException.class, () -> courseFacade.getCourseDetail(privateCourseId, null));

    assertThat(anonymousFailure.getErrorCode()).isEqualTo(CourseErrorCode.NOT_FOUND);
  }

  @Test
  @DisplayName("LOCAL 회원은 실제 비밀번호 인증에 성공하면 탈퇴한다")
  void withdrawsLocalMemberAfterPasswordVerification() {
    // given
    prepareLocalMember();
    int courseId = insertCourse(memberId, "DRAFT", "PRIVATE");

    // when
    memberProfileFacade.withdrawLocal(memberId, "CurrentPassword123!");

    // then
    assertInactiveMember();
    assertThat(findCourseIds(memberId)).containsExactly(courseId);
    assertThat(memberRepository.findById(memberId).orElseThrow().getPassword()).isNull();
    assertNoLoginSessions();
  }

  @Test
  @DisplayName("LOCAL 탈퇴 비밀번호가 틀리면 개인정보와 개인 코스를 유지한다")
  void rejectsWithdrawalWithWrongLocalPassword() {
    // given
    prepareLocalMember();
    int courseId = insertCourse(memberId, "DRAFT", "PRIVATE");

    // when & then
    assertThrows(
        LoginFailedException.class,
        () -> memberProfileFacade.withdrawLocal(memberId, "wrong-password"));

    assertLocalMemberUnchanged(courseId);
  }

  @Test
  @DisplayName("LOCAL 탈퇴 비밀번호가 누락되면 회원 탈퇴를 수행하지 않는다")
  void rejectsWithdrawalWithoutLocalPassword() {
    // given
    prepareLocalMember();
    int courseId = insertCourse(memberId, "DRAFT", "PRIVATE");

    // when
    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class, () -> memberProfileFacade.withdrawLocal(memberId, null));

    // then
    assertThat(exception.getMessage()).isEqualTo("LOCAL 회원은 현재 비밀번호를 입력해 주세요.");
    assertLocalMemberUnchanged(courseId);
  }

  @Test
  @DisplayName("LOCAL 탈퇴 인증 결과의 회원 식별자가 다르면 탈퇴하지 않는다")
  void rejectsWithdrawalWithDifferentLocalMember() {
    // given
    String email = prepareLocalMember();
    int courseId = insertCourse(memberId, "DRAFT", "PRIVATE");
    doReturn(new MemberLoginResult("other-member", "다른회원", false, List.of("USER")))
        .when(memberLoginService)
        .login(new LoginCommand(email, "CurrentPassword123!"));

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () -> memberProfileFacade.withdrawLocal(memberId, "CurrentPassword123!"));

    // then
    assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.WITHDRAWAL_ACCOUNT_MISMATCH);
    assertLocalMemberUnchanged(courseId);
  }

  private String prepareLocalMember() {
    String email = "withdraw-" + memberId + "@test.com";
    jdbc.update(
        "UPDATE member SET provider = 'LOCAL', email = ?, password = ? WHERE member_id = ?",
        email,
        passwordEncoder.encode("CurrentPassword123!"),
        memberId);
    return email;
  }

  /**
   * 실제 이메일 인증 과정을 통해 비밀번호 재설정 토큰을 발급한다.
   *
   * @param email 재설정 대상 이메일
   * @return 비밀번호 재설정 토큰
   */
  private String issuePasswordResetToken(String email) {
    String code =
        emailVerificationService.issueCode(
            email, EmailVerificationPurpose.PASSWORD_RESET, memberId);

    return passwordResetService.confirmVerificationCode(email, code).verificationToken();
  }

  /**
   * 동시성 테스트에서 요청 진행 시점을 제어한다.
   *
   * @param entered 요청 진입 확인용 Latch
   * @param resume 요청 재개용 Latch
   * @throws InterruptedException 대기 중 인터럽트가 발생한 경우
   */
  private void pauseRequest(CountDownLatch entered, CountDownLatch resume)
      throws InterruptedException {

    entered.countDown();

    if (!resume.await(15, TimeUnit.SECONDS)) {
      throw new IllegalStateException("동시성 테스트 요청 대기 시간 초과");
    }
  }

  private void assertLocalMemberUnchanged(int courseId) {
    Member member = memberRepository.findById(memberId).orElseThrow();
    assertThat(member.isActive()).isTrue();
    assertThat(member.getWithdrawnAt()).isNull();
    assertThat(member.getEmail()).isNotNull();
    assertThat(passwordEncoder.matches("CurrentPassword123!", member.getPassword())).isTrue();
    assertThat(memberRepository.findRoleNamesByMemberId(memberId)).contains("USER");
    assertThat(findCourseIds(memberId)).containsExactly(courseId);
  }

  private int insertCourse(String ownerId, String status, String visibility) {
    return jdbc.queryForObject(
        """
            INSERT INTO course (member_id, title, transport, start_at, status, visibility)
            VALUES (?, '탈퇴 테스트 코스', 'WALKING', CURRENT_TIMESTAMP, ?, ?)
            RETURNING course_id
            """,
        Integer.class,
        ownerId,
        status,
        visibility);
  }

  private List<Integer> findCourseIds(String ownerId) {
    return jdbc.queryForList(
        "SELECT course_id FROM course WHERE member_id = ? ORDER BY course_id",
        Integer.class,
        ownerId);
  }

  private int countCourseRows(String table, int courseId) {
    // 테이블 이름은 이 테스트의 고정된 내부 상수만 전달한다.
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM " + table + " WHERE course_id = ?", Integer.class, courseId);
  }

  private void deleteMemberFixture(String ownerId) {
    // 실패한 테스트에서도 FK 순서에 맞춰 테스트 회원의 데이터만 정리한다.
    jdbc.update(
        "DELETE FROM course_member_like WHERE member_id = ? OR course_id IN (SELECT course_id FROM course WHERE member_id = ?)",
        ownerId,
        ownerId);
    jdbc.update(
        "DELETE FROM course_scrap WHERE member_id = ? OR course_id IN (SELECT course_id FROM course WHERE member_id = ?)",
        ownerId,
        ownerId);
    for (String table : List.of("course_place", "region_course", "course_theme")) {
      jdbc.update(
          "DELETE FROM "
              + table
              + " WHERE course_id IN (SELECT course_id FROM course WHERE member_id = ?)",
          ownerId);
    }
    jdbc.update("DELETE FROM course WHERE member_id = ?", ownerId);
    jdbc.update("DELETE FROM place_scrap WHERE member_id = ?", ownerId);
    jdbc.update(
        "DELETE FROM file WHERE related_type = 'MEMBER_PROFILE' AND related_id = ?", ownerId);
    jdbc.update("DELETE FROM member_roles WHERE member_id = ?", ownerId);
    jdbc.update("DELETE FROM member_agreement WHERE member_id = ?", ownerId);
    jdbc.update("DELETE FROM member WHERE member_id = ?", ownerId);
  }

  @Test
  @DisplayName("탈퇴 전 발급된 가입 토큰은 사용할 수 없고 새 인증으로 재가입할 수 있다")
  void allowsGoogleSignupOnlyAfterFreshVerification() {
    // given
    seedRequiredAgreements();

    String providerId = "google-user-" + memberId;
    jdbc.update("UPDATE member SET provider_user_id = ? WHERE member_id = ?", providerId, memberId);
    GoogleIdentity identity = new GoogleIdentity(providerId, null, false);
    String oldToken = googleSignupTokenService.issue(identity);
    String otherOldToken = googleSignupTokenService.issue(identity);
    assertThat(googleSignupTokenService.getVerifiedIdentity(oldToken)).isEqualTo(identity);

    // when
    memberProfileFacade.withdraw(memberId);

    // then
    assertThrows(
        BusinessException.class, () -> googleSignupTokenService.getVerifiedIdentity(oldToken));
    assertThrows(
        BusinessException.class, () -> googleSignupTokenService.getVerifiedIdentity(otherOldToken));
    String freshToken = googleSignupTokenService.issue(identity);
    SignupCommand command =
        new SignupCommand(
            MemberProvider.GOOGLE,
            null,
            null,
            null,
            freshToken,
            "재가입회원",
            Map.of("TOS", true, "ACCOUNT_PRIVACY", true));
    SignupResult signup = signupFacade.signup(command, List.of());
    Member newMember = signup.member();
    otherMemberId = newMember.getId();

    assertThat(signup.loginResult()).isNotNull();
    assertThat(refreshTokenService.findSession(signup.loginResult().refreshToken()))
        .map(RefreshTokenSession::memberId)
        .contains(newMember.getId());
    assertThat(newMember.getId()).isNotEqualTo(memberId);
    assertThat(newMember.getProviderUserId()).isEqualTo(providerId);
  }

  @Test
  @DisplayName("가입 토큰이 회원 저장 전에 무효화되면 최종 검증에서 DB 저장을 롤백한다")
  void rollsBackSignupWhenProofIsRevokedAfterInitialValidation() {
    // given
    seedRequiredAgreements();

    String providerId = "signup-" + memberId;
    GoogleIdentity identity = new GoogleIdentity(providerId, null, false);
    String token = googleSignupTokenService.issue(identity);
    GoogleIdentity verified = googleSignupTokenService.getVerifiedIdentity(token);
    signupProofService.revoke(MemberProvider.GOOGLE, providerId);
    SignupCommand command =
        new SignupCommand(
            MemberProvider.GOOGLE,
            null,
            null,
            null,
            token,
            "검증회원",
            Map.of("TOS", true, "ACCOUNT_PRIVACY", true));

    // when
    BusinessException failure =
        assertThrows(
            BusinessException.class, () -> signupService.createGoogleMember(command, verified));
    // then
    assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.GOOGLE_SIGNUP_TOKEN_INVALID);
    assertThat(memberRepository.findByProviderAndProviderUserId(MemberProvider.GOOGLE, providerId))
        .isEmpty();
    assertThat(memberRepository.existsByNormalizedNickname("검증회원")).isFalse();
  }

  /** 회원가입 통합 테스트에 필요한 필수 약관 데이터를 준비한다. */
  private void seedRequiredAgreements() {
    jdbc.update(
        """
            INSERT INTO agreement (code, title, content, version, is_required)
            VALUES
                ('TOS', '테스트 이용약관', '테스트 약관 내용', 'test', TRUE),
                ('ACCOUNT_PRIVACY', '테스트 개인정보 동의', '테스트 동의 내용', 'test', TRUE)
            ON CONFLICT DO NOTHING
            """);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @DisplayName("회원가입 후 프로필 이미지와 파일 정보는 자동 로그인 성공 여부와 관계없이 유지한다")
  void persistsSignupImageWhenAutomaticLoginFails(boolean tokenFailure) {
    // given
    SignupCommand command = signupWithProfileConsent();
    String imageUrl = "https://example.com/profile.png";

    doReturn(imageUrl).when(fileStorage).accessUrl(any(), any(), any());

    if (tokenFailure) {
      doThrow(new DataAccessResourceFailureException("Redis 연결 실패"))
          .when(refreshTokenService)
          .create(any());
    }

    // when
    SignupResult result = signupFacade.signup(command, List.of(signupProfileImage()));
    otherMemberId = result.member().getId();

    // then
    assertThat(result.profileImageStatus()).isEqualTo(ProfileImageStatus.UPLOADED);
    assertThat(result.profileImage()).isEqualTo(imageUrl);
    assertThat(memberRepository.findById(otherMemberId).orElseThrow().getRegisteredProfileImage())
        .isEqualTo(imageUrl);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM file WHERE related_type = 'MEMBER_PROFILE' AND related_id = ?",
                Long.class,
                otherMemberId))
        .isEqualTo(1L);

    if (tokenFailure) {
      assertThat(result.loginResult()).isNull();
    } else {
      assertThat(jwtTokenProvider.validateToken(result.loginResult().accessToken())).isTrue();
      assertThat(refreshTokenService.findSession(result.loginResult().refreshToken()))
          .map(RefreshTokenSession::memberId)
          .contains(otherMemberId);
    }

    assertThrows(
        BusinessException.class,
        () -> googleSignupTokenService.getVerifiedIdentity(command.signupToken()));
  }

  @Test
  @DisplayName("프로필 저장소 장애가 발생해도 회원을 유지하고 로그인 토큰을 발급한다")
  void preservesSignupWhenProfileStorageFails() {
    // given
    SignupCommand command = signupWithProfileConsent();

    doThrow(new FileStorageException()).when(fileStorage).upload(any(), any(), any(), any());

    // when
    SignupResult result = signupFacade.signup(command, List.of(signupProfileImage()));
    otherMemberId = result.member().getId();

    // then
    assertThat(result.profileImageStatus()).isEqualTo(ProfileImageStatus.FAILED);
    assertThat(result.profileImage()).isNull();
    assertThat(memberRepository.findById(otherMemberId).orElseThrow().getRegisteredProfileImage())
        .isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM file WHERE related_type = 'MEMBER_PROFILE' AND related_id = ?",
                Long.class,
                otherMemberId))
        .isZero();
    assertThat(refreshTokenService.findSession(result.loginResult().refreshToken()))
        .map(RefreshTokenSession::memberId)
        .contains(otherMemberId);
  }

  @ParameterizedTest
  @EnumSource(MemberProvider.class)
  @DisplayName("회원가입에서 발급한 토큰으로 기존 프로필 조회·갱신·로그아웃 API를 사용할 수 있다")
  void usesSignupTokensWithExistingApis(MemberProvider provider) throws Exception {
    // given
    SignupRequest request = createHttpSignupRequest(provider);
    String imageUrl = "https://example.com/profile.png";

    // when
    ResultActions signupResponse;
    if (provider == MemberProvider.GOOGLE) {
      doReturn(imageUrl).when(fileStorage).accessUrl(any(), any(), any());
      signupResponse =
          mockMvc.perform(
              multipart("/api/v1/auth/signup")
                  .file(signupRequestPart(request))
                  .file(signupProfileImage()));
    } else {
      signupResponse =
          mockMvc.perform(
              post("/api/v1/auth/signup")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(jsonMapper.writeValueAsBytes(request)));
    }

    // then
    JsonNode signup = responseData(signupResponse.andExpect(status().isCreated()));
    otherMemberId = signup.get("memberId").asText();
    String accessToken = signup.get("accessToken").asText();
    String refreshToken = signup.get("refreshToken").asText();

    assertThat(accessToken).isNotBlank();
    assertThat(refreshTokenService.findSession(refreshToken))
        .map(RefreshTokenSession::memberId)
        .contains(otherMemberId);

    mockMvc
        .perform(get("/api/v1/members/me").header("Authorization", "Bearer " + accessToken))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.memberId").value(otherMemberId))
        .andExpect(jsonPath("$.data.nickname").value(request.nickname()));

    if (provider == MemberProvider.GOOGLE) {
      assertThat(signup.get("profileImageStatus").asText()).isEqualTo("UPLOADED");
      assertThat(signup.get("profileImage").asText()).isEqualTo(imageUrl);
      assertThat(memberRepository.findById(otherMemberId).orElseThrow().getRegisteredProfileImage())
          .isEqualTo(imageUrl);
    } else {
      assertThat(signup.get("profileImageStatus").asText()).isEqualTo("NOT_REQUESTED");
    }

    JsonNode refreshed =
        responseData(
            mockMvc
                .perform(
                    post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                            jsonMapper.writeValueAsBytes(Map.of("refreshToken", refreshToken))))
                .andExpect(status().isOk()));
    String newAccessToken = refreshed.get("accessToken").asText();
    String newRefreshToken = refreshed.get("refreshToken").asText();
    assertThat(newRefreshToken).isNotEqualTo(refreshToken);

    mockMvc
        .perform(
            post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("refreshToken", refreshToken))))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("REFRESH_TOKEN_INVALID"));

    mockMvc
        .perform(
            post("/api/v1/auth/logout")
                .header("Authorization", "Bearer " + newAccessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsBytes(Map.of("refreshToken", newRefreshToken))))
        .andExpect(status().isNoContent());

    for (String token : List.of(accessToken, newAccessToken)) {
      mockMvc
          .perform(get("/api/v1/members/me").header("Authorization", "Bearer " + token))
          .andExpect(status().isUnauthorized());
    }
    assertThat(refreshTokenService.findSession(newRefreshToken)).isEmpty();
  }

  @Test
  @DisplayName("회원가입 자동 로그인 Redis 오류 이후 기존 LOCAL 로그인으로 복구할 수 있다")
  void recoversFromSignupRedisFailureThroughLoginApi() throws Exception {
    // given
    SignupRequest request = createHttpSignupRequest(MemberProvider.LOCAL);
    doThrow(new RedisSystemException("Redis 명령 실행 실패", new IllegalStateException()))
        .when(refreshTokenService)
        .create(any());

    // when
    JsonNode signup =
        responseData(
            mockMvc
                .perform(
                    post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsBytes(request)))
                .andExpect(status().isCreated()));
    otherMemberId = signup.get("memberId").asText();
    reset(refreshTokenService);

    // then
    assertThat(signup.get("accessToken").isNull()).isTrue();
    assertThat(signup.get("refreshToken").isNull()).isTrue();
    assertThat(signup.get("expiresIn").isNull()).isTrue();
    assertThat(memberRepository.findById(otherMemberId).orElseThrow().isActive()).isTrue();

    JsonNode login =
        responseData(
            mockMvc
                .perform(
                    post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                            jsonMapper.writeValueAsBytes(
                                Map.of("email", request.email(), "password", request.password()))))
                .andExpect(status().isOk()));
    mockMvc
        .perform(
            get("/api/v1/members/me")
                .header("Authorization", "Bearer " + login.get("accessToken").asText()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.memberId").value(otherMemberId));
  }

  @Test
  @DisplayName("회원가입 이미지 업로드 중 탈퇴가 완료되면 이미지 DB 저장을 롤백하고 외부 파일을 정리한다")
  void rejectsSignupImageWhenWithdrawalFinishesDuringUpload() throws Exception {
    // given
    SignupRequest request = createHttpSignupRequest(MemberProvider.GOOGLE);
    doReturn("https://example.com/profile.png").when(fileStorage).accessUrl(any(), any(), any());
    ExecutorService executor = Executors.newSingleThreadExecutor();

    try {
      doAnswer(
              invocation -> {
                String createdMemberId =
                    jdbc.queryForObject(
                        "SELECT member_id FROM member WHERE nickname = ?",
                        String.class,
                        request.nickname());
                otherMemberId = createdMemberId;

                // 외부 업로드가 완료되기 전에 별도 트랜잭션에서 탈퇴를 커밋한다.
                executor
                    .submit(() -> memberProfileFacade.withdraw(createdMemberId))
                    .get(15, TimeUnit.SECONDS);
                return null;
              })
          .when(fileStorage)
          .upload(any(), any(), any(), any());

      // when
      mockMvc
          .perform(
              multipart("/api/v1/auth/signup")
                  .file(signupRequestPart(request))
                  .file(signupProfileImage()))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));

      // then
      assertThat(otherMemberId).isNotNull();
      Member member = memberRepository.findById(otherMemberId).orElseThrow();
      assertThat(member.isActive()).isFalse();
      assertThat(member.getRegisteredProfileImage()).isNull();
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM file WHERE related_type = 'MEMBER_PROFILE' AND related_id = ?",
                  Long.class,
                  otherMemberId))
          .isZero();
      verify(fileStorage).delete(any(), any(), any());
      verify(refreshTokenService, never()).create(otherMemberId);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("탈퇴한 회원의 프로필 이미지 UPDATE는 DB에서도 거부한다")
  void refusesProfileImageUpdateForWithdrawnMember() {
    // given
    memberProfileFacade.withdraw(memberId);
    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);

    // when
    Integer updated =
        transactionTemplate.execute(
            transaction ->
                memberRepository.updateProfileImage(
                    memberId, "https://example.com/profile.png", LocalDateTime.now()));

    // then
    assertThat(updated).isZero();
    assertThat(memberRepository.findById(memberId).orElseThrow().getRegisteredProfileImage())
        .isNull();
  }

  @Test
  @DisplayName("탈퇴한 회원의 프로필 이미지 초기화는 DB에서도 거부한다")
  void refusesProfileImageResetForWithdrawnMember() {
    // given
    memberProfileFacade.withdraw(memberId);
    LocalDateTime previousUpdatedAt =
        memberRepository.findById(memberId).orElseThrow().getUpdatedAt();
    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);

    // when
    Integer updated =
        transactionTemplate.execute(
            transaction -> memberRepository.resetProfileImage(memberId, LocalDateTime.now()));

    // then
    assertThat(updated).isZero();
    Member member = memberRepository.findById(memberId).orElseThrow();
    assertThat(member.getRegisteredProfileImage()).isNull();
    assertThat(member.getUpdatedAt()).isEqualTo(previousUpdatedAt);
  }

  @Test
  @DisplayName("회원가입 OpenAPI 명세에 JSON·Multipart 요청과 성공 응답 스키마를 제공한다")
  void exposesSignupOpenApiContract() throws Exception {
    // given: OpenAPI 문서가 활성화되어 있다.
    // when & then
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath(
                    "$.paths['/api/v1/auth/signup'].post.requestBody.content['application/json'].schema")
                .exists())
        .andExpect(
            jsonPath(
                    "$.paths['/api/v1/auth/signup'].post.requestBody.content['multipart/form-data'].schema.properties.request")
                .exists())
        .andExpect(
            jsonPath(
                    "$.paths['/api/v1/auth/signup'].post.requestBody.content['multipart/form-data'].schema.properties.file.format")
                .value("binary"))
        .andExpect(
            jsonPath(
                    "$.paths['/api/v1/auth/signup'].post.requestBody.content['multipart/form-data'].encoding.request.contentType")
                .value(MediaType.APPLICATION_JSON_VALUE))
        .andExpect(
            jsonPath(
                    "$.paths['/api/v1/auth/signup'].post.responses['201'].content['application/json'].schema")
                .exists())
        .andExpect(jsonPath("$.components.schemas.SignupResponse.properties.accessToken").exists())
        .andExpect(jsonPath("$.components.schemas.SignupResponse.properties.refreshToken").exists())
        .andExpect(
            jsonPath("$.components.schemas.SignupResponse.properties.profileImageStatus").exists());
  }

  @Test
  @DisplayName("회원 및 인증 API의 413·415 오류 명세는 공통 오류 스키마와 실제 오류 예시를 제공한다")
  void exposesMemberRequestErrorOpenApiContract() throws Exception {
    // given
    String document =
        mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    JsonNode paths = jsonMapper.readTree(document).path("paths");

    // when & then
    for (String path :
        List.of(
            "/api/v1/auth/login",
            "/api/v1/auth/oauth/google",
            "/api/v1/auth/oauth/kakao",
            "/api/v1/auth/signup",
            "/api/v1/auth/logout",
            "/api/v1/auth/emails/verification",
            "/api/v1/auth/emails/verification/confirm",
            "/api/v1/auth/refresh",
            "/api/v1/members/me",
            "/api/v1/members/me/profile-image")) {
      assertOpenApiRequestError(
          paths.path(path).path("post").path("responses").path("415"), "UNSUPPORTED_MEDIA_TYPE");
    }

    for (String path : List.of("/api/v1/auth/password", "/api/v1/members/me")) {
      assertOpenApiRequestError(
          paths.path(path).path("patch").path("responses").path("415"), "UNSUPPORTED_MEDIA_TYPE");
    }

    for (String path : List.of("/api/v1/auth/signup", "/api/v1/members/me/profile-image")) {
      assertOpenApiRequestError(
          paths.path(path).path("post").path("responses").path("413"), "PAYLOAD_TOO_LARGE");
    }

    assertOpenApiRequestError(
        paths.path("/api/v1/auth/login").path("post").path("responses").path("404"),
        "MEMBER_NOT_FOUND");
  }

  /**
   * 오류 응답의 OpenAPI 스키마와 실제 오류 예시를 확인한다.
   *
   * @param response OpenAPI 응답 정의
   * @param code 예상 오류 코드
   */
  private void assertOpenApiRequestError(JsonNode response, String code) {
    JsonNode content = response.path("content").path(MediaType.APPLICATION_JSON_VALUE);
    assertThat(content.path("schema").path("$ref").asText())
        .isEqualTo("#/components/schemas/ErrorResponse");
    assertThat(content.toString())
        .contains("\"success\":false", "\"code\":\"" + code + "\"")
        .doesNotContain("\"success\":true");
  }

  private SignupRequest createHttpSignupRequest(MemberProvider provider) {
    if (provider == MemberProvider.GOOGLE) {
      SignupCommand command = signupWithProfileConsent();
      return new SignupRequest(
          provider,
          null,
          null,
          null,
          command.signupToken(),
          command.nickname(),
          command.agreements());
    }

    seedRequiredAgreements();
    String nickname = "가입" + memberId.substring(0, 6);
    Map<String, Boolean> agreements = Map.of("TOS", true, "ACCOUNT_PRIVACY", true);

    if (provider == MemberProvider.LOCAL) {
      String email = "signup-" + memberId + "@example.com";
      EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;
      String code = emailVerificationService.issueCode(email, purpose);
      String token = emailVerificationService.confirmCode(email, purpose, code).verificationToken();

      return new SignupRequest(email, token, "NewPassword123!", nickname, agreements);
    }

    String token =
        kakaoSignupTokenService.issue(new KakaoIdentity("kakao-" + memberId, null, false));
    return new SignupRequest(provider, null, null, null, token, nickname, agreements);
  }

  private MockMultipartFile signupRequestPart(SignupRequest request) {
    return new MockMultipartFile(
        "request", "", MediaType.APPLICATION_JSON_VALUE, jsonMapper.writeValueAsBytes(request));
  }

  private JsonNode responseData(ResultActions response) throws Exception {
    return jsonMapper.readTree(response.andReturn().getResponse().getContentAsString()).get("data");
  }

  private SignupCommand signupWithProfileConsent() {
    seedRequiredAgreements();
    jdbc.update(
        """
            INSERT INTO agreement (code, title, content, version, is_required)
            VALUES ('PROFILE_IMAGE', '프로필 이미지 동의', '테스트 동의 내용', 'test', FALSE)
            ON CONFLICT DO NOTHING
            """);

    GoogleIdentity identity = new GoogleIdentity("google-" + UUID.randomUUID(), null, false);

    return new SignupCommand(
        MemberProvider.GOOGLE,
        null,
        null,
        null,
        googleSignupTokenService.issue(identity),
        "가입" + UUID.randomUUID().toString().substring(0, 4),
        Map.of("TOS", true, "ACCOUNT_PRIVACY", true, "PROFILE_IMAGE", true));
  }

  private MockMultipartFile signupProfileImage() {
    byte[] png =
        Base64.getDecoder()
            .decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jv1sAAAAASUVORK5CYII=");

    return new MockMultipartFile("file", "profile.png", "image/png", png);
  }

  @Test
  @DisplayName("비밀번호 재설정이 먼저 완료되면 이전 비밀번호로 탈퇴할 수 없다")
  void rejectsOldPasswordWithdrawalAfterPasswordReset() throws Exception {

    // given
    String email = prepareLocalMember();
    String resetToken = issuePasswordResetToken(email);
    String newPassword = "NewPassword123!";

    CountDownLatch beforeConsume = new CountDownLatch(1);
    CountDownLatch continueReset = new CountDownLatch(1);

    // 재설정 트랜잭션이 회원 행을 잠근 이후에 대기한다.
    doAnswer(
            invocation -> {
              pauseRequest(beforeConsume, continueReset);
              return invocation.callRealMethod();
            })
        .when(emailVerificationService)
        .consumePasswordResetToken(memberId, resetToken);

    // when
    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {

      Future<?> passwordReset =
          executor.submit(() -> passwordResetService.resetPassword(resetToken, newPassword));

      try {
        assertThat(beforeConsume.await(10, TimeUnit.SECONDS)).isTrue();

        Future<?> withdrawal =
            executor.submit(
                () ->
                    memberWithdrawalService.withdraw(
                        memberId, new MemberWithdrawalCommand("CurrentPassword123!", null, null)));

        // 탈퇴 요청이 회원 행 잠금을 기다리는지 확인한다.
        awaitBlockedRequest();

        continueReset.countDown();

        passwordReset.get(20, TimeUnit.SECONDS);

        // then: 재설정 이전의 비밀번호로는 탈퇴할 수 없다.
        ExecutionException failure =
            assertThrows(ExecutionException.class, () -> withdrawal.get(20, TimeUnit.SECONDS));

        assertThat(failure.getCause()).isInstanceOf(LoginFailedException.class);

        Member member = memberRepository.findById(memberId).orElseThrow();

        assertThat(member.isActive()).isTrue();
        assertThat(member.getWithdrawnAt()).isNull();
        assertThat(passwordEncoder.matches(newPassword, member.getPassword())).isTrue();

      } finally {
        continueReset.countDown();
      }
    }
  }

  @Test
  @DisplayName("재설정 토큰 조회 이후 회원이 탈퇴하면 비밀번호 변경을 거부한다")
  void rejectsPasswordResetAfterConcurrentWithdrawal() throws Exception {

    // given
    String email = prepareLocalMember();
    String resetToken = issuePasswordResetToken(email);

    CountDownLatch afterTokenRead = new CountDownLatch(1);
    CountDownLatch continueReset = new CountDownLatch(1);

    // 유효한 토큰을 조회한 직후 요청을 대기시킨다.
    doAnswer(
            invocation -> {
              Object result = invocation.callRealMethod();
              pauseRequest(afterTokenRead, continueReset);
              return result;
            })
        .when(emailVerificationService)
        .findPasswordResetMemberId(resetToken);

    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {

      Future<?> passwordReset =
          executor.submit(() -> passwordResetService.resetPassword(resetToken, "NewPassword123!"));

      try {
        assertThat(afterTokenRead.await(10, TimeUnit.SECONDS)).isTrue();

        // when: 비밀번호 재설정이 계속되기 전에 탈퇴한다.
        memberProfileFacade.withdrawLocal(memberId, "CurrentPassword123!");

        continueReset.countDown();

        // then
        ExecutionException failure =
            assertThrows(ExecutionException.class, () -> passwordReset.get(20, TimeUnit.SECONDS));

        assertThat(failure.getCause()).isInstanceOf(InvalidEmailVerificationTokenException.class);

        assertInactiveMember();

        Member member = memberRepository.findById(memberId).orElseThrow();

        assertThat(member.getPassword()).isNull();
        assertThat(member.getEmail()).isNull();

        assertThat(redisTemplate.hasKey("auth:email-verification:reset-token:" + memberId))
            .isFalse();

      } finally {
        continueReset.countDown();
      }
    }
  }

  @Test
  @DisplayName("Access Token 생성에 실패해도 기존 Refresh Token으로 다시 갱신할 수 있다")
  void preservesRefreshTokenWhenAccessTokenCreationFails() {
    // given
    LoginResult login = loginFacade.issueTokens(authenticatedMember());
    String sessionId = jwtTokenProvider.getSessionId(login.accessToken());
    JwtException failure = new JwtException("Access Token 생성 실패");

    doThrow(failure)
        .doCallRealMethod()
        .when(jwtTokenProvider)
        .createAccessToken(memberId, List.of("USER"), sessionId);

    // when
    JwtException exception =
        assertThrows(JwtException.class, () -> tokenRefreshService.refresh(login.refreshToken()));

    // then
    assertThat(exception).isSameAs(failure);
    assertThat(refreshTokenService.findSession(login.refreshToken()))
        .map(RefreshTokenSession::memberId)
        .contains(memberId);
    assertThat(refreshTokenService.isSessionActive(sessionId, memberId)).isTrue();

    TokenRefreshResult refreshed = tokenRefreshService.refresh(login.refreshToken());

    assertThat(refreshed.refreshToken()).isNotEqualTo(login.refreshToken());
    assertThat(refreshTokenService.findSession(login.refreshToken())).isEmpty();
    assertThat(refreshTokenService.findSession(refreshed.refreshToken()))
        .map(RefreshTokenSession::memberId)
        .contains(memberId);
    assertThat(jwtTokenProvider.getSessionId(refreshed.accessToken())).isEqualTo(sessionId);
  }

  @Test
  @DisplayName("이전 세션 조회 결과로 이미 회전된 Refresh Token을 재사용할 수 없다")
  void rejectsRotationWithStaleSession() {
    // given
    LoginResult login = loginFacade.issueTokens(authenticatedMember());
    RefreshTokenSession session =
        refreshTokenService.findSession(login.refreshToken()).orElseThrow();

    TokenRefreshResult refreshed = tokenRefreshService.refresh(login.refreshToken());

    // when & then
    assertThat(refreshTokenService.rotate(login.refreshToken(), session)).isEmpty();
    assertThat(refreshTokenService.findSession(refreshed.refreshToken())).contains(session);
  }

  @Test
  @DisplayName("토큰 갱신이 먼저 진행되면 이후 탈퇴가 갱신된 세션까지 제거한다")
  void removesRotatedTokenAfterWithdrawal() throws Exception {

    // given
    LoginResult login = loginFacade.issueTokens(authenticatedMember());
    RefreshTokenSession session =
        refreshTokenService.findSession(login.refreshToken()).orElseThrow();

    CountDownLatch beforeRotate = new CountDownLatch(1);
    CountDownLatch continueRotate = new CountDownLatch(1);

    doAnswer(
            invocation -> {
              pauseRequest(beforeRotate, continueRotate);
              return invocation.callRealMethod();
            })
        .when(refreshTokenService)
        .rotate(login.refreshToken(), session);

    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {

      Future<TokenRefreshResult> refresh =
          executor.submit(() -> tokenRefreshService.refresh(login.refreshToken()));

      try {
        assertThat(beforeRotate.await(10, TimeUnit.SECONDS)).isTrue();

        Future<?> withdrawal = executor.submit(() -> memberProfileFacade.withdraw(memberId));

        // when: 회원 탈퇴가 토큰 갱신 완료까지 대기한다.
        awaitBlockedRequest();

        continueRotate.countDown();

        TokenRefreshResult refreshed = refresh.get(20, TimeUnit.SECONDS);

        withdrawal.get(20, TimeUnit.SECONDS);

        // then
        assertInactiveMember();
        assertNoLoginSessions();

        assertThat(refreshTokenService.findSession(login.refreshToken())).isEmpty();

        assertThat(refreshTokenService.findSession(refreshed.refreshToken())).isEmpty();

        assertThat(
                refreshTokenService.isSessionActive(
                    jwtTokenProvider.getSessionId(refreshed.accessToken()), memberId))
            .isFalse();

      } finally {
        continueRotate.countDown();
      }
    }
  }

  @Test
  @DisplayName("토큰 갱신 도중 회원 탈퇴가 완료되면 토큰 갱신을 거부한다")
  void rejectsTokenRefreshAfterConcurrentWithdrawal() throws Exception {

    // given
    LoginResult login = loginFacade.issueTokens(authenticatedMember());

    CountDownLatch afterTokenRead = new CountDownLatch(1);
    CountDownLatch continueRefresh = new CountDownLatch(1);

    doAnswer(
            invocation -> {
              Object result = invocation.callRealMethod();
              pauseRequest(afterTokenRead, continueRefresh);
              return result;
            })
        .when(refreshTokenService)
        .findSession(login.refreshToken());

    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {

      Future<TokenRefreshResult> refresh =
          executor.submit(() -> tokenRefreshService.refresh(login.refreshToken()));

      try {
        assertThat(afterTokenRead.await(10, TimeUnit.SECONDS)).isTrue();

        // when
        memberProfileFacade.withdraw(memberId);

        continueRefresh.countDown();

        // then
        ExecutionException failure =
            assertThrows(ExecutionException.class, () -> refresh.get(20, TimeUnit.SECONDS));

        assertThat(failure.getCause())
            .isInstanceOfSatisfying(
                BusinessException.class,
                exception ->
                    assertThat(exception.getErrorCode())
                        .isEqualTo(MemberErrorCode.REFRESH_TOKEN_INVALID));

        assertInactiveMember();
        assertNoLoginSessions();

      } finally {
        continueRefresh.countDown();
      }
    }
  }

  @Test
  @DisplayName("동일 회원의 탈퇴 요청이 동시에 발생하면 하나만 성공한다")
  void allowsOnlyOneConcurrentWithdrawal() throws Exception {
    // given
    CountDownLatch beforeDelete = new CountDownLatch(1);
    CountDownLatch continueDelete = new CountDownLatch(1);

    doAnswer(
            invocation -> {
              pauseRequest(beforeDelete, continueDelete);
              return invocation.callRealMethod();
            })
        .when(refreshTokenService)
        .deleteAll(memberId);

    // when
    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {

      Future<?> first = executor.submit(() -> memberProfileFacade.withdraw(memberId));

      try {
        assertThat(beforeDelete.await(10, TimeUnit.SECONDS)).isTrue();

        Future<?> second = executor.submit(() -> memberProfileFacade.withdraw(memberId));

        // 두 번째 요청은 첫 번째 탈퇴 완료까지 대기한다.
        awaitBlockedRequest();

        continueDelete.countDown();

        first.get(20, TimeUnit.SECONDS);

        // then
        ExecutionException failure =
            assertThrows(ExecutionException.class, () -> second.get(20, TimeUnit.SECONDS));

        assertThat(failure.getCause())
            .isInstanceOfSatisfying(
                BusinessException.class,
                exception ->
                    assertThat(exception.getErrorCode())
                        .isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));

        assertInactiveMember();
        assertNoLoginSessions();

      } finally {
        continueDelete.countDown();
      }
    }
  }

  @Test
  @DisplayName("LOCAL 회원 탈퇴 후 기존 인증 토큰은 사용할 수 없고 동일 이메일로 재가입할 수 있다")
  void allowsLocalSignupOnlyAfterFreshVerification() {
    // given
    seedRequiredAgreements();

    String email = prepareLocalMember();
    String nickname = "로컬재가입";

    jdbc.update("UPDATE member SET nickname = ? WHERE member_id = ?", nickname, memberId);

    EmailVerificationPurpose purpose = EmailVerificationPurpose.SIGNUP;

    String oldCode = emailVerificationService.issueCode(email, purpose);

    String oldToken =
        emailVerificationService.confirmCode(email, purpose, oldCode).verificationToken();

    // when
    memberProfileFacade.withdrawLocal(memberId, "CurrentPassword123!");

    // then: 탈퇴 전 가입 인증정보는 사용할 수 없다.
    assertThrows(
        InvalidEmailVerificationTokenException.class,
        () -> emailVerificationService.validateVerificationToken(email, purpose, oldToken));

    assertThat(signupService.isEmailAvailable(email)).isTrue();
    assertThat(signupService.isNicknameAvailable(nickname)).isTrue();

    // 신규 이메일 인증을 완료한다.
    String freshCode = emailVerificationService.issueCode(email, purpose);

    String freshToken =
        emailVerificationService.confirmCode(email, purpose, freshCode).verificationToken();

    SignupCommand command =
        new SignupCommand(
            email,
            freshToken,
            "NewPassword123!",
            nickname,
            Map.of("TOS", true, "ACCOUNT_PRIVACY", true));

    SignupResult signup = signupFacade.signup(command, List.of());
    Member newMember = signup.member();
    otherMemberId = newMember.getId();

    assertThat(signup.loginResult()).isNotNull();
    assertThat(refreshTokenService.findSession(signup.loginResult().refreshToken()))
        .map(RefreshTokenSession::memberId)
        .contains(newMember.getId());

    assertThat(newMember.getId()).isNotEqualTo(memberId);
    assertThat(newMember.getEmail()).isEqualTo(email);
    assertThat(newMember.getNickname()).isEqualTo(nickname);
    assertThat(newMember.isActive()).isTrue();

    assertInactiveMember();

    // 재가입한 계정으로 실제 로그인이 가능해야 한다.
    LoginResult login = loginFacade.login(new LoginCommand(email, "NewPassword123!"));

    assertThat(login.accessToken()).isNotBlank();
    assertThat(login.refreshToken()).isNotBlank();
  }

  @Test
  @DisplayName("Kakao 회원 탈퇴 후 이전 가입 토큰을 거부하고 새 인증으로 재가입할 수 있다")
  void allowsKakaoSignupOnlyAfterFreshVerification() {
    // given
    seedRequiredAgreements();

    String providerId = "kakao-user-" + memberId;

    jdbc.update(
        """
            UPDATE member
            SET provider = 'KAKAO',
                provider_user_id = ?
            WHERE member_id = ?
            """,
        providerId,
        memberId);

    KakaoIdentity identity = new KakaoIdentity(providerId, null, false);

    String oldToken = kakaoSignupTokenService.issue(identity);
    String anotherOldToken = kakaoSignupTokenService.issue(identity);

    // when
    memberProfileFacade.withdraw(memberId);

    // then
    for (String token : List.of(oldToken, anotherOldToken)) {
      BusinessException exception =
          assertThrows(
              BusinessException.class, () -> kakaoSignupTokenService.getVerifiedIdentity(token));

      assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.KAKAO_SIGNUP_TOKEN_INVALID);
    }

    String freshToken = kakaoSignupTokenService.issue(identity);

    SignupCommand command =
        new SignupCommand(
            MemberProvider.KAKAO,
            null,
            null,
            null,
            freshToken,
            "카카오재가입",
            Map.of("TOS", true, "ACCOUNT_PRIVACY", true));

    SignupResult signup = signupFacade.signup(command, List.of());
    Member newMember = signup.member();
    otherMemberId = newMember.getId();

    assertThat(signup.loginResult()).isNotNull();
    assertThat(refreshTokenService.findSession(signup.loginResult().refreshToken()))
        .map(RefreshTokenSession::memberId)
        .contains(newMember.getId());

    assertThat(newMember.getId()).isNotEqualTo(memberId);
    assertThat(newMember.getProviderUserId()).isEqualTo(providerId);
    assertThat(newMember.isActive()).isTrue();

    assertInactiveMember();
  }

  @Test
  @DisplayName("동일 이메일의 동시 로그인 요청은 기존 로그인 트랜잭션 진입 전에 거부된다")
  void rejectsConcurrentLoginBeforeTransaction() throws Exception {
    // given
    String email = prepareLocalMember();
    String key = "auth:login:in-progress:" + email;

    LoginCommand firstCommand = new LoginCommand(email, "CurrentPassword123!");

    LoginCommand duplicateCommand =
        new LoginCommand(" " + email.toUpperCase(Locale.ROOT) + " ", "CurrentPassword123!");

    CountDownLatch beforeCreate = new CountDownLatch(1);
    CountDownLatch continueCreate = new CountDownLatch(1);

    // 첫 번째 요청이 회원 행을 잠근 상태에서 토큰 발급 직전까지 진행한다.
    doAnswer(
            invocation -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();

              pauseRequest(beforeCreate, continueCreate);

              return invocation.callRealMethod();
            })
        .when(refreshTokenService)
        .create(memberId);

    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      Future<LoginResult> first = executor.submit(() -> loginRequestService.login(firstCommand));

      try {
        assertThat(beforeCreate.await(10, TimeUnit.SECONDS)).isTrue();

        // when
        Future<LoginResult> duplicate =
            executor.submit(() -> loginRequestService.login(duplicateCommand));

        // then: 첫 번째 트랜잭션이 종료되지 않았더라도 즉시 거부되어야 한다.
        ExecutionException failure =
            assertThrows(ExecutionException.class, () -> duplicate.get(5, TimeUnit.SECONDS));

        assertThat(failure.getCause())
            .isInstanceOfSatisfying(
                BusinessException.class,
                exception ->
                    assertThat(exception.getErrorCode())
                        .isEqualTo(MemberErrorCode.LOGIN_IN_PROGRESS));

        // 중복 요청은 기존 회원 로그인 서비스까지 도달하지 않는다.
        verify(memberLoginService, never()).login(duplicateCommand);

        // 동시 요청 거부는 비밀번호 실패 횟수에 포함하지 않는다.
        assertThat(redisTemplate.hasKey("auth:login:attempt:" + email)).isFalse();

        // 선점 상태는 비정상 종료를 대비한 5분 TTL을 갖는다.
        assertThat(redisTemplate.getExpire(key, TimeUnit.SECONDS)).isBetween(290L, 300L);

      } finally {
        continueCreate.countDown();
      }

      LoginResult result = first.get(20, TimeUnit.SECONDS);

      assertThat(result.accessToken()).isNotBlank();
      assertThat(result.refreshToken()).isNotBlank();
    }

    // 기존 로그인 트랜잭션 종료 이후 선점 상태가 제거된다.
    assertThat(redisTemplate.hasKey(key)).isFalse();

    // 첫 번째 요청 완료 후 동일 이메일로 다시 로그인할 수 있다.
    LoginResult retried = loginRequestService.login(firstCommand);

    assertThat(retried.accessToken()).isNotBlank();
  }

  @Test
  @DisplayName("다른 이메일의 로그인 요청은 기존 선점 상태에 영향을 받지 않는다")
  void allowsLoginForDifferentEmail() {
    // given
    String email = prepareLocalMember();

    String otherEmail = "other-" + memberId + "@test.com";
    String otherKey = "auth:login:in-progress:" + otherEmail;

    redisTemplate.opsForValue().set(otherKey, UUID.randomUUID().toString(), Duration.ofMinutes(5));

    try {
      // when
      LoginResult result =
          loginRequestService.login(new LoginCommand(email, "CurrentPassword123!"));

      // then
      assertThat(result.accessToken()).isNotBlank();
      assertThat(result.refreshToken()).isNotBlank();

      assertThat(redisTemplate.hasKey(otherKey)).isTrue();

      assertThat(redisTemplate.hasKey("auth:login:in-progress:" + email)).isFalse();

    } finally {
      redisTemplate.delete(otherKey);
    }
  }

  @Test
  @DisplayName("로그인에 실패해도 요청 선점 상태를 해제하고 실패 횟수는 유지한다")
  void releasesLoginRequestAfterAuthenticationFailure() {
    // given
    String email = prepareLocalMember();
    String key = "auth:login:in-progress:" + email;
    String attemptKey = "auth:login:attempt:" + email;

    try {
      // when
      LoginFailedException exception =
          assertThrows(
              LoginFailedException.class,
              () -> loginRequestService.login(new LoginCommand(email, "wrong-password")));

      // then
      assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.LOGIN_FAILED);

      assertThat(redisTemplate.hasKey(key)).isFalse();

      assertThat(redisTemplate.opsForValue().get(attemptKey)).isEqualTo("1");

      // 선점 해제 이후에는 올바른 비밀번호로 다시 로그인할 수 있다.
      LoginResult result =
          loginRequestService.login(new LoginCommand(email, "CurrentPassword123!"));

      assertThat(result.accessToken()).isNotBlank();

      assertThat(redisTemplate.hasKey(attemptKey)).isFalse();

    } finally {
      redisTemplate.delete(List.of(key, attemptKey));
    }
  }

  @Test
  @DisplayName("이전 로그인 요청은 새로 선점된 요청의 상태를 삭제하지 않는다")
  void preservesNewLoginRequestOwnership() {
    // given
    String email = prepareLocalMember();
    String key = "auth:login:in-progress:" + email;
    String newRequestId = UUID.randomUUID().toString();

    doAnswer(
            invocation -> {
              // 기존 선점 상태의 만료와 새로운 요청의 선점을 재현한다.
              redisTemplate.delete(key);

              assertThat(
                      redisTemplate
                          .opsForValue()
                          .setIfAbsent(key, newRequestId, Duration.ofMinutes(5)))
                  .isTrue();

              return invocation.callRealMethod();
            })
        .when(refreshTokenService)
        .create(memberId);

    try {
      // when
      LoginResult result =
          loginRequestService.login(new LoginCommand(email, "CurrentPassword123!"));

      // then
      assertThat(result.accessToken()).isNotBlank();

      assertThat(redisTemplate.opsForValue().get(key)).isEqualTo(newRequestId);

    } finally {
      redisTemplate.delete(key);
    }
  }

  @Test
  @DisplayName("이미 시작된 DB 트랜잭션에서는 로그인 요청 선점을 수행하지 않는다")
  void rejectsLoginRequestInsideTransaction() {
    // given
    String email = prepareLocalMember();
    String key = "auth:login:in-progress:" + email;

    LoginCommand command = new LoginCommand(email, "CurrentPassword123!");

    TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);

    // when & then
    assertThrows(
        IllegalTransactionStateException.class,
        () ->
            transactionTemplate.executeWithoutResult(
                transaction -> loginRequestService.login(command)));

    assertThat(redisTemplate.hasKey(key)).isFalse();

    verify(memberLoginService, never()).login(command);
  }
}
