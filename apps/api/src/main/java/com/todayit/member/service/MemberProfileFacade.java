package com.todayit.member.service;

import com.todayit.common.auth.token.RefreshTokenService;
import com.todayit.common.exception.BusinessException;
import com.todayit.common.exception.InvalidRequestException;
import com.todayit.common.file.entity.FileRelatedType;
import com.todayit.common.file.exception.FileException;
import com.todayit.common.file.service.FileManagementService;
import com.todayit.common.file.service.model.FileResult;
import com.todayit.member.entity.Member;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.service.command.LoginCommand;
import com.todayit.member.service.model.MemberLoginResult;
import com.todayit.member.service.model.MemberProfileResult;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/** 회원 프로필 변경과 회원 탈퇴 후처리를 연결하는 Facade이다. */
@Service
public class MemberProfileFacade {
  private static final Logger LOG = LoggerFactory.getLogger(MemberProfileFacade.class);
  private static final int PROFILE_IMAGE_LOCK_COUNT = 64;

  private final ReentrantLock[] profileImageLocks =
      IntStream.range(0, PROFILE_IMAGE_LOCK_COUNT)
          .mapToObj(index -> new ReentrantLock())
          .toArray(ReentrantLock[]::new);

  private final MemberProfileService memberProfileService;
  private final FileManagementService fileManagementService;
  private final RefreshTokenService refreshTokenService;
  private final MemberLoginService memberLoginService;

  /**
   * 회원 프로필 관리와 탈퇴 처리에 필요한 서비스를 주입받는다.
   *
   * @param memberProfileService 회원 프로필 변경 및 탈퇴 처리 서비스
   * @param fileManagementService 공용 파일 관리 서비스
   * @param refreshTokenService 로그인 세션 관리 서비스
   * @param memberLoginService LOCAL 회원 인증 서비스
   */
  public MemberProfileFacade(
      MemberProfileService memberProfileService,
      FileManagementService fileManagementService,
      RefreshTokenService refreshTokenService,
      MemberLoginService memberLoginService) {

    this.memberProfileService = memberProfileService;
    this.fileManagementService = fileManagementService;
    this.refreshTokenService = refreshTokenService;
    this.memberLoginService = memberLoginService;
  }

  /**
   * 회원의 프로필 이미지를 등록하거나 교체한다.
   *
   * <p>파일 메타데이터 등록과 회원 프로필 이미지 변경을 동일한 DB 트랜잭션에서 처리한다. 외부 파일 업로드는 DB 트랜잭션 밖에서 수행한다.
   *
   * @param memberId 인증된 회원 식별자
   * @param file 업로드할 프로필 이미지
   * @return 변경된 회원 프로필 정보
   * @throws InvalidRequestException 업로드할 파일이 없는 경우
   * @throws BusinessException 회원이 없거나 비활성 상태이거나 프로필 이미지 약관에 동의하지 않은 경우
   * @throws FileException 파일 검증, 읽기 또는 외부 저장소 작업에 실패한 경우
   */
  public MemberProfileResult uploadProfileImage(String memberId, MultipartFile file) {
    ReentrantLock lock = getProfileImageLock(memberId);
    lock.lock();

    try {
      if (file == null) {
        throw new InvalidRequestException("프로필 이미지는 필수입니다.");
      }

      memberProfileService.validateActiveMember(memberId);

      memberProfileService.validateProfileImageConsent(memberId);

      AtomicReference<MemberProfileResult> profileResult = new AtomicReference<>();

      fileManagementService.uploadWithReferenceUpdate(
          FileRelatedType.MEMBER_PROFILE,
          memberId,
          List.of(file),
          urls ->
              profileResult.set(memberProfileService.changeProfileImage(memberId, urls.get(0))));
      LOG.info("프로필 이미지 등록 처리 완료: memberId={}", memberId);
      return profileResult.get();

    } finally {
      lock.unlock();
    }
  }

  /**
   * 회원의 프로필 이미지를 삭제하고 기본 이미지로 복원한다.
   *
   * <p>프로필 URL을 먼저 초기화하고 외부 파일을 정리한다. 외부 삭제에 실패하면 초기화된 프로필은 유지될 수 있다.
   *
   * @param memberId 회원 식별자
   * @return 초기화된 프로필 이미지 정보
   * @throws BusinessException 회원이 없거나 비활성 상태인 경우
   * @throws FileException 삭제할 파일이 없거나 외부 저장소 작업에 실패한 경우
   */
  public MemberProfileResult deleteProfileImage(String memberId) {
    ReentrantLock lock = getProfileImageLock(memberId);
    lock.lock();

    try {
      memberProfileService.validateActiveMember(memberId);

      List<Long> fileIds = findProfileFileIds(memberId);

      MemberProfileResult result = memberProfileService.resetProfileImage(memberId);

      deleteProfileFiles(memberId, fileIds);
      LOG.info("프로필 이미지 삭제 처리 완료: memberId={}, fileCount={}", memberId, fileIds.size());

      return result;

    } finally {
      lock.unlock();
    }
  }

  /**
   * 회원의 프로필 파일 식별자를 조회한다.
   *
   * @param memberId 회원 식별자
   * @return 프로필 파일 식별자 목록
   */
  private List<Long> findProfileFileIds(String memberId) {
    return fileManagementService.findAll(FileRelatedType.MEMBER_PROFILE, memberId).stream()
        .map(FileResult::fileId)
        .toList();
  }

  /**
   * 회원의 프로필 파일을 삭제한다.
   *
   * @param memberId 회원 식별자
   * @param fileIds 삭제 대상 파일 식별자 목록
   */
  private void deleteProfileFiles(String memberId, List<Long> fileIds) {
    if (!fileIds.isEmpty()) {
      fileManagementService.delete(FileRelatedType.MEMBER_PROFILE, memberId, fileIds);
    }
  }

  /**
   * 탈퇴 완료 후 회원의 프로필 파일을 삭제한다.
   *
   * <p>외부 저장소 삭제에 실패한 경우 기존 파일 메타데이터를 기준으로 이후 정리 작업에서 재시도한다.
   *
   * @param memberId 탈퇴 회원 식별자
   */
  public void cleanupWithdrawnProfileImages(String memberId) {
    ReentrantLock lock = getProfileImageLock(memberId);
    lock.lock();

    try {
      if (!memberProfileService.isWithdrawn(memberId)) {
        return;
      }

      deleteProfileFiles(memberId, findProfileFileIds(memberId));
      LOG.info("탈퇴 회원 프로필 파일 정리 완료: memberId={}", memberId);

    } catch (RuntimeException exception) {
      LOG.error(
          "탈퇴 회원 프로필 파일 삭제 실패: memberId={}, error={}, code={}, cause={}",
          memberId,
          exception.getClass().getSimpleName(),
          exception instanceof BusinessException businessException
              ? businessException.getErrorCode().code()
              : null,
          NestedExceptionUtils.getMostSpecificCause(exception).getClass().getSimpleName());

    } finally {
      lock.unlock();
    }
  }

  /**
   * 탈퇴 처리 이후 남아 있는 프로필 파일의 삭제를 재시도한다.
   *
   * <p>기본 실행 간격은 1시간이며, 마지막 처리 회원 식별자를 기준으로 다음 정리 대상 회원을 조회한다. 외부 파일 삭제에 실패한 회원은 다음 정리 작업에서 다시
   * 처리한다.
   */
  @Scheduled(
      fixedDelayString = "${todayit.member.withdrawal-image-cleanup-interval:PT1H}",
      initialDelayString = "${todayit.member.withdrawal-image-cleanup-interval:PT1H}")
  public void retryWithdrawnProfileImageCleanup() {
    String afterId = "";

    while (true) {
      List<String> memberIds = memberProfileService.findWithdrawnMembersWithProfileFiles(afterId);

      if (memberIds.isEmpty()) {
        return;
      }

      LOG.info("탈퇴 회원 프로필 파일 정리 재시도: count={}", memberIds.size());
      for (String memberId : memberIds) {
        cleanupWithdrawnProfileImages(memberId);
      }

      afterId = memberIds.getLast();
    }
  }

  /**
   * LOCAL 회원의 현재 비밀번호를 확인하고 탈퇴 처리한다.
   *
   * <p>회원 행을 잠근 상태에서 기존 로그인 인증을 수행하고 탈퇴까지 완료한다. 인증 이후 비밀번호가 변경되거나 다른 계정이 동일 이메일을 사용하는 상황을 방지한다.
   *
   * @param memberId 탈퇴할 회원 식별자
   * @param password 현재 비밀번호
   * @throws InvalidRequestException 현재 비밀번호가 누락된 경우
   * @throws BusinessException 회원 조회 또는 본인 확인에 실패한 경우
   */
  @Transactional
  public void withdrawLocal(String memberId, String password) {
    if (password == null) {
      throw new InvalidRequestException("LOCAL 회원은 현재 비밀번호를 입력해 주세요.");
    }

    Member member = memberProfileService.findActiveMemberForUpdate(memberId);

    if (member.getProvider() != MemberProvider.LOCAL) {
      throw new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND);
    }

    // 기존 비밀번호 검증과 로그인 실패 횟수 관리 로직을 재사용한다.
    MemberLoginResult authenticated =
        memberLoginService.login(new LoginCommand(member.getEmail(), password));

    if (!memberId.equals(authenticated.memberId())) {
      throw new BusinessException(MemberErrorCode.WITHDRAWAL_ACCOUNT_MISMATCH);
    }

    withdrawMember(memberId);
  }

  /**
   * 회원 개인정보와 이용 권한을 제거하고 모든 로그인 세션을 종료한다.
   *
   * <p>외부 OAuth 인증 및 연결 해제가 완료된 소셜 회원의 탈퇴 처리에 사용한다.
   *
   * <p>기존 코스 및 반응 데이터의 참조 관계는 유지한다. Redis 처리에 실패하면 DB 변경은 롤백되지만, 이미 제거된 Redis 정보는 복구되지 않는다.
   *
   * @param memberId 탈퇴할 회원 식별자
   * @throws BusinessException 회원이 존재하지 않거나 비활성 상태인 경우
   */
  @Transactional
  public void withdraw(String memberId) {
    withdrawMember(memberId);
  }

  /**
   * 가입 방식에 관계없이 공통 회원 탈퇴 처리를 수행한다.
   *
   * @param memberId 탈퇴할 회원 식별자
   */
  private void withdrawMember(String memberId) {
    memberProfileService.withdraw(memberId);

    // 탈퇴 회원의 모든 로그인 세션을 종료한다.
    refreshTokenService.deleteAll(memberId);
  }

  private ReentrantLock getProfileImageLock(String memberId) {
    int index = Math.floorMod(memberId.hashCode(), PROFILE_IMAGE_LOCK_COUNT);
    return profileImageLocks[index];
  }
}
