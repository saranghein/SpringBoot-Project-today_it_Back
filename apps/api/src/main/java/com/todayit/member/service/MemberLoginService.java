package com.todayit.member.service;

import com.todayit.common.auth.service.LoginAttemptService;
import com.todayit.common.exception.BusinessException;
import com.todayit.member.entity.Member;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.LoginFailedException;
import com.todayit.member.exception.LoginLockedException;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.repository.MemberRepository;
import com.todayit.member.service.command.LoginCommand;
import com.todayit.member.service.model.MemberLoginResult;
import com.todayit.member.util.EmailNormalizer;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** LOCAL 회원 인증과 인증된 회원의 로그인 정보 및 활성 상태 검증을 처리한다. */
@Service
public class MemberLoginService {

  private static final Logger LOG = LoggerFactory.getLogger(MemberLoginService.class);

  private final MemberRepository memberRepository;
  private final PasswordEncoder passwordEncoder;
  private final LoginAttemptService loginAttemptService;

  private static final String DUMMY_PASSWORD_HASH =
      "$2a$10$6nCpOmOInixYvfnvy.pM7OZaJ4enUex4OpI4Z19SIcrSNxXJehyfm";

  /**
   * 로그인에 필요한 회원 저장소, 비밀번호 검증기, 로그인 시도 관리 서비스를 받는다.
   *
   * @param memberRepository 회원 조회 Repository
   * @param passwordEncoder 비밀번호 검증기
   * @param loginAttemptService 로그인 실패 횟수와 잠금 상태 관리 Service
   */
  public MemberLoginService(
      MemberRepository memberRepository,
      PasswordEncoder passwordEncoder,
      LoginAttemptService loginAttemptService) {
    this.memberRepository = memberRepository;
    this.passwordEncoder = passwordEncoder;
    this.loginAttemptService = loginAttemptService;
  }

  /**
   * 이메일과 비밀번호로 로컬 회원을 인증한다.
   *
   * <p>회원 행을 잠근 상태에서 인증하여 회원 탈퇴 및 비밀번호 재설정과 동시에 진행되는 경우에도 인증 정보의 일관성을 유지한다.
   *
   * @param command 로그인 서비스에 전달된 이메일과 비밀번호
   * @return 인증에 성공한 회원 정보
   * @throws LoginFailedException 로그인 정보가 올바르지 않을 때
   * @throws LoginLockedException 로그인 시도 횟수를 초과해 잠긴 상태일 때
   * @throws IllegalStateException 회원에게 유효한 권한이 없을 때
   */
  @Transactional
  public MemberLoginResult login(LoginCommand command) {
    // LoginCommand에서 이메일과 비밀번호 확인
    String email = EmailNormalizer.normalize(command.email());
    String password = command.password();

    // 탈퇴 및 비밀번호 재설정과 동시에 진행되지 않도록 회원 행을 잠근다.
    Member member =
        memberRepository.findByEmailAndProviderForUpdate(email, MemberProvider.LOCAL).orElse(null);

    if (member == null || !member.isActive()) {
      // 미가입·비활성 회원도 BCrypt 검증을 수행해 계정 상태에 따른 응답 시간 차이를 줄인다.
      performDummyPasswordCheck(password);
      LOG.debug("LOCAL 인증 거부: code={}", MemberErrorCode.LOGIN_FAILED.code());
      throw new LoginFailedException();
    }

    // 로그인 실패 횟수가 5회 이상이면 로그인 차단
    if (loginAttemptService.isLocked(email)) {
      LOG.debug("LOCAL 인증 거부: code={}", MemberErrorCode.LOGIN_LOCKED.code());
      throw new LoginLockedException();
    }

    // 비밀번호 확인
    // 틀릴 경우 실패 횟수+1 -> 5회가 되면 계정 잠금
    if (!passwordEncoder.matches(password, member.getPassword())) {
      long failureCount = loginAttemptService.recordFailure(email);

      if (failureCount >= 5) {
        LOG.warn("LOCAL 계정 로그인 잠금 적용: failureCount={}", failureCount);
        throw new LoginLockedException();
      }

      LOG.debug("LOCAL 인증 실패: failureCount={}", failureCount);
      throw new LoginFailedException(failureCount);
    }
    MemberLoginResult result = createLoginResult(member);

    // 로그인 성공 시 로그인 실패 횟수 초기화
    loginAttemptService.resetFailures(email);

    return result;
  }

  /**
   * 인증된 회원의 저장된 권한을 조회하여 로그인 결과를 구성한다.
   *
   * <p>비밀번호나 소셜 인증을 다시 수행하지 않는다. 신규 회원의 토큰 발급 시에는 회원 행을 잠근 호출자가 활성 상태 검증을 완료한 후 호출한다.
   *
   * @param member 인증 또는 회원가입이 완료된 회원
   * @return 로그인 토큰 발급에 필요한 회원 정보
   * @throws IllegalStateException 회원에게 유효한 권한이 없는 경우
   * @throws DataAccessException 회원 권한 조회에 실패한 경우
   */
  @Transactional(readOnly = true)
  public MemberLoginResult createLoginResult(Member member) {
    List<String> roles = memberRepository.findRoleNamesByMemberId(member.getId());

    if (roles.isEmpty()) {
      LOG.error("회원 권한 조회 결과가 비어 있습니다. memberId={}", member.getId());
      throw new IllegalStateException("회원 권한 정보가 없습니다.");
    }

    return new MemberLoginResult(member.getId(), member.getNickname(), false, roles);
  }

  /**
   * 로그인 토큰 발급 전 회원 행을 잠그고 최신 활성 상태를 확인한다.
   *
   * <p>토큰 발급이 완료될 때까지 회원 행 잠금을 유지하기 위해 호출자의 트랜잭션에 참여한다.
   *
   * @param memberId 로그인 토큰 발급 대상 회원 식별자
   * @throws BusinessException 회원이 없거나 비활성화된 경우
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void validateActiveMemberForTokenIssuance(String memberId) {
    boolean active = memberRepository.findActiveStatusForUpdate(memberId).orElse(false);

    if (!active) {
      LOG.debug("토큰 발급 거부: code={}", MemberErrorCode.MEMBER_NOT_FOUND.code());
      throw new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND);
    }
  }

  private void performDummyPasswordCheck(String password) {
    passwordEncoder.matches(password, DUMMY_PASSWORD_HASH);
  }
}
