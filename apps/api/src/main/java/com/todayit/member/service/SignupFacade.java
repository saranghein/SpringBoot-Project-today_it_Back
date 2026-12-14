package com.todayit.member.service;

import com.todayit.common.exception.BusinessException;
import com.todayit.common.exception.InvalidRequestException;
import com.todayit.common.file.entity.FileRelatedType;
import com.todayit.common.file.exception.FileException;
import com.todayit.common.file.service.FileValidationService;
import com.todayit.member.client.external.GoogleIdentity;
import com.todayit.member.client.external.KakaoIdentity;
import com.todayit.member.entity.Member;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.service.command.SignupCommand;
import com.todayit.member.service.model.LoginResult;
import com.todayit.member.service.model.MemberProfileResult;
import com.todayit.member.service.model.SignupResult;
import com.todayit.member.service.model.SignupResult.ProfileImageStatus;
import io.jsonwebtoken.JwtException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/** LOCAL·GOOGLE·KAKAO 회원가입과 프로필 이미지 등록 및 자동 로그인 과정을 조정한다. */
@Service
public class SignupFacade {
  private static final Logger LOG = LoggerFactory.getLogger(SignupFacade.class);

  private final SignupService signupService;
  private final GoogleSignupTokenService googleSignupTokenService;
  private final KakaoSignupTokenService kakaoSignupTokenService;
  private final MemberProfileFacade memberProfileFacade;
  private final MemberProfileService memberProfileService;
  private final FileValidationService fileValidationService;
  private final LoginFacade loginFacade;

  /**
   * 회원가입 처리에 필요한 서비스를 주입받는다.
   *
   * @param signupService 회원 생성 및 DB 저장 서비스
   * @param googleSignupTokenService Google 임시 가입 토큰 서비스
   * @param kakaoSignupTokenService Kakao 임시 가입 토큰 서비스
   * @param memberProfileFacade 프로필 이미지 등록 Facade
   * @param memberProfileService 프로필 이미지 약관 검증 서비스
   * @param fileValidationService 파일 검증 서비스
   * @param loginFacade 로그인 토큰 발급 Facade
   */
  public SignupFacade(
      SignupService signupService,
      GoogleSignupTokenService googleSignupTokenService,
      KakaoSignupTokenService kakaoSignupTokenService,
      MemberProfileFacade memberProfileFacade,
      MemberProfileService memberProfileService,
      FileValidationService fileValidationService,
      LoginFacade loginFacade) {
    this.signupService = signupService;
    this.googleSignupTokenService = googleSignupTokenService;
    this.kakaoSignupTokenService = kakaoSignupTokenService;
    this.memberProfileFacade = memberProfileFacade;
    this.memberProfileService = memberProfileService;
    this.fileValidationService = fileValidationService;
    this.loginFacade = loginFacade;
  }

  /**
   * 회원가입 후 선택한 프로필 이미지를 등록하고 로그인 토큰을 발급한다.
   *
   * <p>이미지 입력은 회원 생성 전에 검증한다. 회원 생성 커밋 이후 발생한 파일 또는 토큰 발급 장애는 회원가입 결과와 구분하여 반환한다.
   *
   * <p>회원, 권한 및 약관 저장이 커밋된 후에만 외부 파일 저장과 토큰 발급을 수행한다. 확인 가능한 후속 처리 장애가 발생해도 생성한 회원을 삭제하지 않는다.
   *
   * @param command 회원가입 요청 정보
   * @param files 선택한 프로필 이미지 파일 목록. 미첨부 시 null 또는 빈 목록
   * @return 생성된 회원, 이미지 처리 결과 및 로그인 토큰 발급 결과
   * @throws InvalidRequestException 회원가입 요청 정보가 유효하지 않은 경우
   * @throws FileException 첨부 파일이 유효하지 않거나 회원 생성 전에 읽을 수 없는 경우
   * @throws BusinessException 가입 인증, 중복 가입, 약관 동의 또는 활성 회원 상태 검증에 실패한 경우
   * @throws DataAccessException 회원 생성 중 또는 후속 처리 중 부분 성공 대상이 아닌 데이터 접근 오류가 발생한 경우
   * @throws TransactionException 호출 시 이미 트랜잭션이 존재하거나 회원 저장 또는 후속 처리 중 부분 성공 대상이 아닌 트랜잭션 오류가 발생한 경우
   * @throws IllegalStateException 회원가입 또는 권한 정보가 유효하게 구성되지 않은 경우
   */
  @Transactional(propagation = Propagation.NEVER)
  public SignupResult signup(SignupCommand command, List<MultipartFile> files) {
    boolean hasImage = files != null && !files.isEmpty();
    LOG.debug("회원가입 처리 시작: provider={}, hasImage={}", command.provider(), hasImage);

    if (hasImage) {
      memberProfileService.validateSignupProfileImageConsent(command.agreements());
      fileValidationService.validate(FileRelatedType.MEMBER_PROFILE, files);
    }

    // 회원 생성이 커밋된 뒤에만 이미지 등록과 토큰 발급을 진행한다.
    Member member;
    try {
      member = createMember(command);
    } catch (BusinessException exception) {
      LOG.debug(
          "회원 생성 거부: provider={}, code={}", command.provider(), exception.getErrorCode().code());
      throw exception;
    }
    LOG.info("회원 생성 완료: memberId={}, provider={}", member.getId(), command.provider());

    MemberProfileResult profileResult =
        hasImage ? uploadSignupProfileImage(member.getId(), files.getFirst()) : null;

    ProfileImageStatus imageStatus = ProfileImageStatus.NOT_REQUESTED;

    if (hasImage) {
      imageStatus = profileResult != null ? ProfileImageStatus.UPLOADED : ProfileImageStatus.FAILED;
    }

    // 이미지 등록 결과가 실패여도 활성 회원 확인 후 토큰 발급을 계속 진행한다.
    LoginResult loginResult = issueSignupTokens(member);

    return new SignupResult(
        member,
        profileResult != null ? profileResult.profileImage() : null,
        imageStatus,
        loginResult);
  }

  /**
   * 생성된 회원의 프로필 이미지를 기존 이미지 등록 기능을 사용하여 저장한다.
   *
   * <p>파일 오류, 동의 상태 변경, 저장소 접근 장애, 일시적 데이터 접근 오류 또는 트랜잭션 생성·시간 초과·시스템 오류는 등록 실패로 반환한다. 회원 상태 오류와
   * 잘못된 SQL 등 그 밖의 예외는 전파한다. 외부 파일 보상 처리는 기존 파일 서비스에 위임한다.
   *
   * @param memberId 생성된 회원 식별자
   * @param file 사전 검증한 프로필 이미지
   * @return 등록 결과. 등록 성공을 확인하지 못한 경우 null
   * @throws BusinessException 회원이 존재하지 않거나 비활성 상태인 경우 등 회원 상태 오류
   */
  private MemberProfileResult uploadSignupProfileImage(String memberId, MultipartFile file) {
    try {
      return memberProfileFacade.uploadProfileImage(memberId, file);
    } catch (BusinessException
        | DataAccessResourceFailureException
        | TransientDataAccessException
        | CannotCreateTransactionException
        | TransactionTimedOutException
        | TransactionSystemException exception) {
      // 탈퇴 등 회원 상태 오류는 이미지 등록 장애로 숨기지 않는다.
      if (exception instanceof BusinessException businessException
          && !(businessException instanceof FileException)
          && businessException.getErrorCode() != MemberErrorCode.PROFILE_IMAGE_CONSENT_REQUIRED) {
        throw exception;
      }

      LOG.error(
          "회원가입 후 프로필 이미지 등록 실패: memberId={}, error={}, code={}, cause={}",
          memberId,
          exception.getClass().getSimpleName(),
          exception instanceof BusinessException businessException
              ? businessException.getErrorCode().code()
              : null,
          NestedExceptionUtils.getMostSpecificCause(exception).getClass().getSimpleName());
      return null;
    }
  }

  /**
   * 이미 인증된 가입 회원에게 기존 로그인 토큰 발급 기능을 사용하여 토큰을 발급한다.
   *
   * <p>저장소 접근 장애, 일시적 데이터 접근 오류, Redis 명령 실행 오류, 트랜잭션 생성·시간 초과·시스템 오류 또는 JWT 발급 장애는 자동 로그인 실패로
   * 처리한다. 회원 상태나 권한 설정 오류, 잘못된 SQL과 트랜잭션 사용 오류는 부분 성공으로 숨기지 않는다.
   *
   * @param member 저장이 완료된 회원
   * @return 발급된 로그인 토큰. 자동 로그인 장애 시 null
   * @throws BusinessException 회원이 존재하지 않거나 비활성 상태인 경우
   * @throws IllegalStateException 회원에게 유효한 권한이 없는 경우
   */
  private LoginResult issueSignupTokens(Member member) {
    try {
      return loginFacade.issueTokensForMember(member);
    } catch (DataAccessResourceFailureException
        | TransientDataAccessException
        | CannotCreateTransactionException
        | TransactionTimedOutException
        | TransactionSystemException
        | RedisSystemException
        | JwtException exception) {
      LOG.error(
          "회원가입 후 로그인 토큰 발급 실패: memberId={}, error={}, cause={}",
          member.getId(),
          exception.getClass().getSimpleName(),
          NestedExceptionUtils.getMostSpecificCause(exception).getClass().getSimpleName());
      return null;
    }
  }

  /**
   * 회원가입 방식에 따라 회원을 생성한다.
   *
   * <p>외부 회원가입 진입점에서 기존 트랜잭션의 존재를 금지한다. 회원 저장 커밋 후 소셜 가입 토큰을 정리한다.
   *
   * @param command 회원가입 요청 정보
   * @return 생성된 회원
   * @throws InvalidRequestException 지원하지 않는 회원가입 방식인 경우
   */
  private Member createMember(SignupCommand command) {
    // LOCAL 회원가입
    if (command.provider() == MemberProvider.LOCAL) {
      return signupService.createLocalMember(command);
    }

    // GOOGLE 회원가입
    if (command.provider() == MemberProvider.GOOGLE) {
      return signupGoogle(command);
    }

    // KAKAO 회원가입
    if (command.provider() == MemberProvider.KAKAO) {
      return signupKakao(command);
    }

    throw new InvalidRequestException("지원하지 않는 회원가입 방식입니다.");
  }

  /**
   * Google 임시 가입 토큰을 검증한 뒤 실제 회원을 생성한다.
   *
   * @param command GOOGLE 회원가입 정보
   * @return 생성된 Google 회원
   */
  private Member signupGoogle(SignupCommand command) {
    String signupToken = command.signupToken();

    // Redis에서 Google 인증 정보 조회
    // 여기서는 토큰을 삭제하지 않음
    GoogleIdentity identity = googleSignupTokenService.getVerifiedIdentity(signupToken);

    // GOOGLE 회원 + 기본 권한 + 약관 동의를 DB에 저장
    // @Transactional 메서드가 반환되면 DB 커밋까지 완료된 상태
    Member member = signupService.createGoogleMember(command, identity);

    // 회원가입에 성공했으므로 사용한 임시 토큰 삭제
    try {
      googleSignupTokenService.invalidate(signupToken);
    } catch (DataAccessException exception) {
      // DB 가입은 이미 성공했으므로 Redis 정리 실패 때문에
      // 클라이언트에 회원가입 실패를 반환하지 않음
      // 남은 토큰이 재사용되더라도 DB UNIQUE 제약으로 중복 가입 방어
      LOG.error(
          "Google 회원가입 완료 후 임시 토큰 삭제 실패: memberId={}, error={}, cause={}",
          member.getId(),
          exception.getClass().getSimpleName(),
          NestedExceptionUtils.getMostSpecificCause(exception).getClass().getSimpleName());
    }

    return member;
  }

  /**
   * Kakao 임시 가입 토큰을 검증한 뒤 회원을 생성한다.
   *
   * @param command KAKAO 회원가입 정보
   * @return 생성된 Kakao 회원
   */
  private Member signupKakao(SignupCommand command) {
    String signupToken = command.signupToken();

    // Redis에서 인증된 Kakao 사용자 정보 조회
    KakaoIdentity identity = kakaoSignupTokenService.getVerifiedIdentity(signupToken);

    // KAKAO 회원, USER 권한, 약관 동의를 DB에 저장
    // @Transactional 메서드 반환 후 DB 커밋 완료
    Member member = signupService.createKakaoMember(command, identity);

    // 회원가입이 성공한 경우에만 임시 토큰 삭제
    try {
      kakaoSignupTokenService.invalidate(signupToken);
    } catch (DataAccessException exception) {
      // 회원가입은 이미 완료되었으므로 Redis 정리 실패로
      // 사용자에게 회원가입 실패 응답을 반환하지 않음
      LOG.error(
          "Kakao 회원가입 완료 후 임시 토큰 삭제 실패: memberId={}, error={}, cause={}",
          member.getId(),
          exception.getClass().getSimpleName(),
          NestedExceptionUtils.getMostSpecificCause(exception).getClass().getSimpleName());
    }

    return member;
  }
}
