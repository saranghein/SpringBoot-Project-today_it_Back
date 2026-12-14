package com.todayit.member.controller;

import com.todayit.common.exception.BusinessException;
import com.todayit.common.exception.InvalidRequestException;
import com.todayit.common.response.CommonResponse;
import com.todayit.member.controller.docs.AuthApiDocs;
import com.todayit.member.dto.request.EmailVerificationConfirmRequest;
import com.todayit.member.dto.request.EmailVerificationRequest;
import com.todayit.member.dto.request.GoogleLoginRequest;
import com.todayit.member.dto.request.KakaoLoginRequest;
import com.todayit.member.dto.request.LoginRequest;
import com.todayit.member.dto.request.LogoutRequest;
import com.todayit.member.dto.request.PasswordResetRequest;
import com.todayit.member.dto.request.SignupRequest;
import com.todayit.member.dto.request.TokenRefreshRequest;
import com.todayit.member.dto.response.EmailAvailabilityResponse;
import com.todayit.member.dto.response.EmailVerificationConfirmResponse;
import com.todayit.member.dto.response.EmailVerificationResponse;
import com.todayit.member.dto.response.GoogleLoginResponse;
import com.todayit.member.dto.response.KakaoLoginResponse;
import com.todayit.member.dto.response.LoginResponse;
import com.todayit.member.dto.response.SignupResponse;
import com.todayit.member.dto.response.TokenRefreshResponse;
import com.todayit.member.entity.EmailVerificationPurpose;
import com.todayit.member.exception.EmailVerificationCodeExpiredException;
import com.todayit.member.exception.InvalidEmailVerificationCodeException;
import com.todayit.member.exception.InvalidEmailVerificationTokenException;
import com.todayit.member.exception.LoginFailedException;
import com.todayit.member.exception.LoginLockedException;
import com.todayit.member.service.EmailVerificationService;
import com.todayit.member.service.GoogleLoginService;
import com.todayit.member.service.KakaoLoginService;
import com.todayit.member.service.LoginRequestService;
import com.todayit.member.service.LogoutService;
import com.todayit.member.service.PasswordResetService;
import com.todayit.member.service.SignupFacade;
import com.todayit.member.service.SignupService;
import com.todayit.member.service.TokenRefreshService;
import com.todayit.member.service.model.EmailVerificationConfirmResult;
import com.todayit.member.service.model.GoogleLoginResult;
import com.todayit.member.service.model.KakaoLoginResult;
import com.todayit.member.service.model.LoginResult;
import com.todayit.member.service.model.SignupResult;
import com.todayit.member.service.model.TokenRefreshResult;
import com.todayit.member.util.EmailNormalizer;
import io.swagger.v3.oas.annotations.Hidden;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 인증과 회원가입 관련 API를 처리한다. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController implements AuthApiDocs {

  private static final Logger LOG = LoggerFactory.getLogger(AuthController.class);

  private final LoginRequestService loginRequestService;
  private final LogoutService logoutService;
  private final SignupService signupService;
  private final EmailVerificationService emailVerificationService;
  private final TokenRefreshService tokenRefreshService;
  private final GoogleLoginService googleLoginService;
  private final KakaoLoginService kakaoLoginService;
  private final SignupFacade signupFacade;
  private final PasswordResetService passwordResetService;

  /**
   * 인증과 회원가입 처리에 필요한 서비스를 받는다.
   *
   * @param loginRequestService 동시 로그인 요청 제한 및 로그인 처리 Service
   * @param logoutService 로그아웃 처리 Service
   * @param signupService 회원가입 처리 Service
   * @param emailVerificationService 이메일 인증 처리 Service
   * @param tokenRefreshService 토큰 갱신 처리 Service
   * @param googleLoginService Google 로그인 처리 Service
   * @param kakaoLoginService Kakao 로그인 처리 Service
   * @param signupFacade LOCAL·GOOGLE·KAKAO 통합 회원가입 Facade
   * @param passwordResetService 비밀번호 재설정 Service
   */
  public AuthController(
      LoginRequestService loginRequestService,
      LogoutService logoutService,
      SignupService signupService,
      EmailVerificationService emailVerificationService,
      TokenRefreshService tokenRefreshService,
      GoogleLoginService googleLoginService,
      KakaoLoginService kakaoLoginService,
      SignupFacade signupFacade,
      PasswordResetService passwordResetService) {

    this.loginRequestService = loginRequestService;
    this.logoutService = logoutService;
    this.signupService = signupService;
    this.emailVerificationService = emailVerificationService;
    this.tokenRefreshService = tokenRefreshService;
    this.googleLoginService = googleLoginService;
    this.kakaoLoginService = kakaoLoginService;
    this.signupFacade = signupFacade;
    this.passwordResetService = passwordResetService;
  }

  /**
   * 이메일과 비밀번호로 로그인한다.
   *
   * <p>동일 이메일의 로그인 요청이 진행 중이면 중복 요청을 제한한다.
   *
   * @param request 로그인 요청
   * @return 로그인 성공 정보와 토큰
   * @throws InvalidRequestException 필수 입력값이 누락되거나 비밀번호 길이가 올바르지 않은 경우
   * @throws LoginFailedException 이메일 또는 비밀번호가 올바르지 않은 경우
   * @throws LoginLockedException 로그인 실패 횟수가 5회 이상인 경우
   * @throws BusinessException 동일 이메일의 로그인 요청이 진행 중이거나 인증 이후 회원이 비활성화된 경우
   * @throws IllegalStateException 로그인 요청 처리 상태를 확인할 수 없거나 회원 권한 정보가 없는 경우
   */
  @Override
  @PostMapping("/login")
  public ResponseEntity<CommonResponse<LoginResponse>> login(@RequestBody LoginRequest request) {
    request.validate();

    LoginResult result = loginRequestService.login(request.toCommand());

    LOG.info("LOCAL 로그인 완료: memberId={}", result.member().memberId());
    return ResponseEntity.ok(CommonResponse.success(LoginResponse.from(result)));
  }

  /**
   * Google 인가 코드를 검증하고 회원 상태에 맞는 인증 결과를 반환한다.
   *
   * <p>기존 회원은 Today-it 로그인 토큰을 발급하고, 신규 사용자는 기본 프로필 등록에 필요한 임시 가입 토큰을 발급한다.
   *
   * @param request Google 인가 코드와 Redirect URI
   * @return 기존 회원 로그인 정보 또는 신규 회원 임시 가입 토큰
   */
  @Override
  @PostMapping(value = "/oauth/google", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<CommonResponse<GoogleLoginResponse>> googleLogin(
      @RequestBody GoogleLoginRequest request) {

    // 인가 코드와 Redirect URI가 정상적으로 입력됐는지 확인
    request.validate();

    // Google 인증 후 GOOGLE 회원 존재 여부에 따라 로그인 또는 가입 준비
    GoogleLoginResult result =
        googleLoginService.login(request.authorizationCode(), request.redirectUri());

    // 신규 회원 여부에 맞게 응답 필드를 구성하고 공통 성공 형식으로 반환
    LOG.info("Google 인증 처리 완료: isNewMember={}", result.isNewMember());
    return ResponseEntity.ok(CommonResponse.success(GoogleLoginResponse.from(result)));
  }

  /**
   * Kakao 인가 코드를 검증하고 회원 상태에 맞는 인증 결과를 반환한다.
   *
   * <p>기존 회원은 Today-it 로그인 토큰을 발급하고, 신규 회원은 기본 프로필 등록에 필요한 임시 가입 토큰을 발급한다.
   *
   * @param request Kakao 인가 코드와 Redirect URI
   * @return 기존 회원 로그인 정보 또는 신규 회원 임시 가입 토큰
   */
  @Override
  @PostMapping(value = "/oauth/kakao", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<CommonResponse<KakaoLoginResponse>> kakaoLogin(
      @RequestBody KakaoLoginRequest request) {
    // 인가 코드와 Redirect URI 필수 입력값 검증
    request.validate();

    // Kakao 인증 및 기존 회원 조회
    KakaoLoginResult result =
        kakaoLoginService.login(request.authorizationCode(), request.redirectUri());

    // 기존 회원 또는 신규 회원에 맞는 응답 반환
    LOG.info("Kakao 인증 처리 완료: isNewMember={}", result.isNewMember());
    return ResponseEntity.ok(CommonResponse.success(KakaoLoginResponse.from(result)));
  }

  /**
   * 현재 기기의 로그인 세션을 종료한다.
   *
   * @param authentication 로그인한 회원 인증 정보
   * @param request 로그아웃 요청
   * @return 응답 본문 없음
   */
  @Override
  @PostMapping("/logout")
  public ResponseEntity<Void> logout(
      Authentication authentication, @RequestBody LogoutRequest request) {

    // Refresh Token이 입력됐는지 확인
    request.validate();

    // Access Token 인증으로 확인된 회원 ID 가져오기
    String memberId = authentication.getName();

    // 현재 기기의 로그인 세션만 종료
    logoutService.logout(memberId, request.refreshToken());

    LOG.info("로그아웃 요청 처리 완료: memberId={}", memberId);
    return ResponseEntity.noContent().build();
  }

  /**
   * 로컬 회원가입에 사용할 이메일의 중복 여부를 확인한다.
   *
   * @param email 확인할 이메일
   * @return 이메일과 사용 가능 여부
   * @throws InvalidRequestException 이메일이 없거나 공백일 때
   */
  @Override
  @GetMapping("/emails/check")
  public ResponseEntity<CommonResponse<EmailAvailabilityResponse>> checkEmail(
      @RequestParam(required = false) String email) {

    if (email == null || email.isBlank()) {
      throw new InvalidRequestException("이메일은 필수입니다.");
    }

    if (email.length() > 100) {
      throw new InvalidRequestException("이메일은 100자 이하로 입력해 주세요.");
    }

    String normalizedEmail = EmailNormalizer.normalize(email);

    boolean available = signupService.isEmailAvailable(normalizedEmail);

    LOG.info("이메일 중복 확인 완료: available={}", available);
    return ResponseEntity.ok(
        CommonResponse.success(new EmailAvailabilityResponse(normalizedEmail, available)));
  }

  /**
   * 이미지 없는 JSON 회원가입을 처리한다.
   *
   * @param request 회원가입 요청
   * @return HTTP 201과 생성된 회원 정보 및 로그인 토큰 발급 결과
   * @throws InvalidRequestException 회원가입 입력값이 유효하지 않은 경우
   * @throws BusinessException 가입 인증, 약관, 중복 또는 회원 상태 검증에 실패한 경우
   */
  @Override
  @PostMapping(value = "/signup", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<CommonResponse<SignupResponse>> signup(@RequestBody SignupRequest request) {
    return signup(request, List.of());
  }

  /**
   * 프로필 이미지가 포함된 회원가입을 처리한다.
   *
   * <p>request 파트는 application/json이며 파일 파트는 선택 사항이다. 두 요청 형식은 AuthApiDocs의 동일한 회원가입 명세로 제공한다.
   *
   * @param request 회원가입 요청
   * @param files 선택한 프로필 이미지 파일 목록. 최대 1개이며 미첨부 시 null
   * @return HTTP 201과 생성된 회원 정보, 이미지 등록 및 로그인 토큰 발급 결과
   * @throws InvalidRequestException 회원가입 입력값이 유효하지 않은 경우
   * @throws BusinessException 가입 인증, 중복, 약관, 파일 또는 회원 상태 검증에 실패한 경우
   */
  @Hidden
  @PostMapping(value = "/signup", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<CommonResponse<SignupResponse>> signupMultipart(
      @RequestPart("request") SignupRequest request,
      @RequestPart(value = "file", required = false) List<MultipartFile> files) {
    return signup(request, files);
  }

  /**
   * JSON과 Multipart 회원가입의 공통 요청 검증 및 응답 변환을 수행한다.
   *
   * @param request 회원가입 요청
   * @param files 선택한 프로필 이미지 파일 목록
   * @return HTTP 201과 공통 회원가입 응답
   * @throws InvalidRequestException 회원가입 입력값이 유효하지 않은 경우
   * @throws BusinessException 회원가입 또는 후속 회원 상태 검증에 실패한 경우
   */
  private ResponseEntity<CommonResponse<SignupResponse>> signup(
      SignupRequest request, List<MultipartFile> files) {
    request.validate();

    SignupResult result = signupFacade.signup(request.toCommand(), files);

    LOG.info(
        "회원가입 처리 완료: memberId={}, provider={}, profileImageStatus={}, automaticLogin={}",
        result.member().getId(),
        request.provider(),
        result.profileImageStatus(),
        result.loginResult() != null);
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(CommonResponse.success(SignupResponse.from(result)));
  }

  /**
   * 회원가입 또는 비밀번호 재설정을 위한 이메일 인증번호를 발급한다.
   *
   * <p>비밀번호 재설정은 활성 LOCAL 회원을 대상으로 하며, 재설정 대상 회원이 없는 경우에도 동일한 성공 응답을 반환한다.
   *
   * @param request 이메일 인증번호 발급 요청
   * @return 인증번호 유효 시간과 재발송 대기 시간
   * @throws InvalidRequestException 필수 요청값이 없거나 올바르지 않은 경우
   * @throws BusinessException 인증번호 발송 제한, 이메일 발송 또는 활성화에 실패한 경우
   */
  @Override
  @PostMapping("/emails/verification")
  public ResponseEntity<CommonResponse<EmailVerificationResponse>> issueEmailVerification(
      @RequestBody EmailVerificationRequest request) {

    // 이메일과 인증 목적 입력값 확인
    request.validate();

    if (request.purpose() == EmailVerificationPurpose.PASSWORD_RESET) {
      // 대상 회원 확인 후 기존 인증번호 발송 기능 사용
      passwordResetService.requestVerificationCode(request.email());
    } else {
      // 회원가입은 기존 발송 로직 유지
      emailVerificationService.issueCode(request.email(), request.purpose());
    }

    EmailVerificationResponse response =
        new EmailVerificationResponse(
            request.email(),
            request.purpose(),
            emailVerificationService.getCodeExpirationSeconds(),
            emailVerificationService.getResendCooldownSeconds());

    LOG.info("이메일 인증번호 발급 요청 처리 완료: purpose={}", request.purpose());
    return ResponseEntity.ok(CommonResponse.success(response));
  }

  /**
   * 이메일 인증번호를 확인하고 인증 목적에 따른 완료 토큰을 발급한다.
   *
   * <p>회원가입은 verificationToken을, 비밀번호 재설정은 resetToken을 반환한다.
   *
   * @param request 이메일 인증번호 확인 요청
   * @return 인증 완료 토큰과 유효 시간
   * @throws InvalidRequestException 필수 요청값 또는 인증번호 형식이 잘못된 경우
   * @throws InvalidEmailVerificationCodeException 인증번호가 올바르지 않거나 최대 실패 횟수에 도달한 경우
   * @throws EmailVerificationCodeExpiredException 인증번호가 없거나 만료·교체되었거나 인증 대상이 다른 경우
   * @throws BusinessException 인증번호 자동 재발급 또는 이메일 발송에 실패한 경우
   */
  @Override
  @PostMapping("/emails/verification/confirm")
  public ResponseEntity<CommonResponse<EmailVerificationConfirmResponse>> confirmEmailVerification(
      @RequestBody EmailVerificationConfirmRequest request) {

    request.validate();

    // 비밀번호 재설정은 현재 회원과 인증번호의 발급 대상을 함께 검증한다.
    EmailVerificationConfirmResult result =
        request.purpose() == EmailVerificationPurpose.PASSWORD_RESET
            ? passwordResetService.confirmVerificationCode(
                request.email(), request.verificationCode())
            : emailVerificationService.confirmCode(
                request.email(), request.purpose(), request.verificationCode());

    // 최대 실패 횟수 도달 시 Service에서 새 인증번호를 재발급한 상태
    if (!result.verified()) {
      long maxFailureCount = emailVerificationService.getMaxFailureCount();

      throw new InvalidEmailVerificationCodeException(maxFailureCount, maxFailureCount);
    }

    EmailVerificationConfirmResponse response =
        EmailVerificationConfirmResponse.from(
            result.verificationToken(),
            request.purpose(),
            emailVerificationService.getVerificationTokenExpirationSeconds());

    LOG.info("이메일 인증 완료: purpose={}", request.purpose());
    return ResponseEntity.ok(CommonResponse.success(response));
  }

  /**
   * 로그인하지 않은 LOCAL 회원의 비밀번호 재설정을 처리한다.
   *
   * <p>PASSWORD_RESET 이메일 인증 완료 토큰으로 권한을 검증하며, 성공 시 응답 본문 없이 HTTP 204를 반환한다.
   *
   * @param request 재설정 토큰과 새 비밀번호
   * @return 응답 본문 없음
   * @throws InvalidRequestException 필수 요청값이 누락되거나 비밀번호 정책을 위반하거나 기존 비밀번호와 동일한 경우
   * @throws InvalidEmailVerificationTokenException 인증 토큰이 유효하지 않은 경우
   */
  @Override
  @PatchMapping("/password")
  public ResponseEntity<Void> resetPassword(@RequestBody PasswordResetRequest request) {

    request.validate();

    passwordResetService.resetPassword(request.resetToken(), request.newPassword());

    LOG.info("비밀번호 재설정 완료");
    return ResponseEntity.noContent().build();
  }

  /**
   * Refresh Token으로 Access Token을 갱신한다.
   *
   * @param request 토큰 갱신 요청
   * @return 갱신된 Access Token과 Refresh Token
   */
  @Override
  @PostMapping("/refresh")
  public ResponseEntity<CommonResponse<TokenRefreshResponse>> refresh(
      @RequestBody TokenRefreshRequest request) {

    request.validate();

    TokenRefreshResult result = tokenRefreshService.refresh(request.refreshToken());

    LOG.info("로그인 토큰 갱신 완료");
    return ResponseEntity.ok(CommonResponse.success(TokenRefreshResponse.from(result)));
  }
}
