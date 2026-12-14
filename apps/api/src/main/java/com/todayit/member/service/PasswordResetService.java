package com.todayit.member.service;

import com.todayit.common.auth.service.LoginAttemptService;
import com.todayit.common.exception.BusinessException;
import com.todayit.common.exception.InvalidRequestException;
import com.todayit.member.entity.BlocklistMatchType;
import com.todayit.member.entity.EmailVerificationPurpose;
import com.todayit.member.entity.Member;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.EmailVerificationCodeExpiredException;
import com.todayit.member.exception.EmailVerificationResendTooSoonException;
import com.todayit.member.exception.InvalidEmailVerificationCodeException;
import com.todayit.member.exception.InvalidEmailVerificationTokenException;
import com.todayit.member.repository.MemberRepository;
import com.todayit.member.repository.PasswordBlocklistRepository;
import com.todayit.member.service.model.EmailVerificationConfirmResult;
import com.todayit.member.util.EmailNormalizer;
import com.todayit.member.util.PasswordValidator;
import java.time.LocalDateTime;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** LOCAL 회원의 비밀번호 재설정을 처리한다. */
@Service
public class PasswordResetService {

  private static final Logger LOG = LoggerFactory.getLogger(PasswordResetService.class);

  private final MemberRepository memberRepository;
  private final PasswordBlocklistRepository passwordBlocklistRepository;
  private final EmailVerificationService emailVerificationService;
  private final PasswordEncoder passwordEncoder;
  private final LoginAttemptService loginAttemptService;

  /**
   * 비밀번호 재설정에 필요한 기존 서비스를 주입받는다.
   *
   * @param memberRepository 회원 Repository
   * @param passwordBlocklistRepository 비밀번호 금칙어 Repository
   * @param emailVerificationService 이메일 인증 Service
   * @param passwordEncoder 비밀번호 암호화 도구
   * @param loginAttemptService 로그인 실패 횟수 관리 Service
   */
  public PasswordResetService(
      MemberRepository memberRepository,
      PasswordBlocklistRepository passwordBlocklistRepository,
      EmailVerificationService emailVerificationService,
      PasswordEncoder passwordEncoder,
      LoginAttemptService loginAttemptService) {

    this.memberRepository = memberRepository;
    this.passwordBlocklistRepository = passwordBlocklistRepository;
    this.emailVerificationService = emailVerificationService;
    this.passwordEncoder = passwordEncoder;
    this.loginAttemptService = loginAttemptService;
  }

  /**
   * 비밀번호 재설정 인증번호 발송 요청을 처리한다.
   *
   * <p>활성 LOCAL 회원에게만 인증번호를 발급하며, 발급 당시 회원 식별자를 인증번호에 연결한다.
   *
   * <p>재설정 대상이 아닌 이메일에도 동일한 발송 제한을 적용하여 응답만으로 회원 존재 여부를 구분하기 어렵게 한다.
   *
   * <p>외부 이메일 발송은 DB 트랜잭션 밖에서 수행한다.
   *
   * @param email 인증번호 발송을 요청한 이메일
   * @throws EmailVerificationResendTooSoonException 발급 중이거나 재발송 대기 시간이 지나지 않은 경우
   * @throws BusinessException 발송 제한 초과, 이메일 발송 또는 인증번호 활성화 실패
   * @throws IllegalStateException Redis에서 인증번호 발급 상태를 확인할 수 없는 경우
   */
  public void requestVerificationCode(String email) {
    String normalizedEmail = EmailNormalizer.normalize(email);

    Optional<Member> member = findActiveLocalMember(normalizedEmail);

    if (member.isEmpty()) {
      emailVerificationService.recordSkippedPasswordResetRequest(normalizedEmail);
      return;
    }

    emailVerificationService.issueCode(
        normalizedEmail, EmailVerificationPurpose.PASSWORD_RESET, member.get().getId());
  }

  /**
   * 비밀번호 재설정 인증번호를 확인한다.
   *
   * <p>현재 활성 LOCAL 회원과 인증번호 발급 당시 회원이 일치하는 경우에만 재설정 토큰을 발급한다.
   *
   * <p>최대 실패 횟수 도달 시 기존 이메일 인증 서비스의 자동 재발급 로직을 재사용한다.
   *
   * @param email 인증 대상 이메일
   * @param verificationCode 사용자가 입력한 인증번호
   * @return 인증 완료 또는 자동 재발급 결과
   * @throws EmailVerificationCodeExpiredException 재설정 대상 회원이 없거나 인증번호가 만료·교체되었거나 발급 대상 회원이 일치하지 않는
   *     경우
   * @throws InvalidEmailVerificationCodeException 인증번호가 올바르지 않은 경우
   * @throws EmailVerificationResendTooSoonException 다른 인증번호 발급 요청이 진행 중인 경우
   * @throws BusinessException 발송 제한 초과, 이메일 발송 또는 인증번호 활성화 실패
   * @throws IllegalStateException Redis 인증번호 검증 결과를 확인할 수 없는 경우
   */
  public EmailVerificationConfirmResult confirmVerificationCode(
      String email, String verificationCode) {

    String normalizedEmail = EmailNormalizer.normalize(email);

    Member member =
        findActiveLocalMember(normalizedEmail)
            .orElseThrow(EmailVerificationCodeExpiredException::new);

    return emailVerificationService.confirmCode(
        normalizedEmail, EmailVerificationPurpose.PASSWORD_RESET, verificationCode, member.getId());
  }

  /**
   * 이메일 인증을 완료한 LOCAL 회원의 비밀번호를 재설정한다.
   *
   * <p>기존 회원가입과 동일한 비밀번호 정책 및 금칙어 검증을 수행한다. 인증 토큰에 연결된 회원 행을 잠근 뒤 현재 비밀번호와 비교하고, 유효한 재설정 토큰을 원자적으로
   * 한 번만 소비한다.
   *
   * <p>새 비밀번호는 BCrypt로 암호화해 저장하고 로그인 실패 횟수를 초기화한다. 기존 로그인 세션은 유지하며 새 로그인 토큰을 발급하지 않는다.
   *
   * <p>Redis 오류로 DB 트랜잭션이 롤백되더라도 이미 소비한 재설정 토큰은 복구하지 않는다. 이 경우 이메일 인증을 다시 진행해야 한다.
   *
   * @param resetToken PASSWORD_RESET 목적으로 발급한 30분 유효 토큰
   * @param newPassword 변경할 새 비밀번호
   * @throws InvalidRequestException 비밀번호 정책 위반, 금칙어 또는 기존 비밀번호와 동일한 경우
   * @throws InvalidEmailVerificationTokenException 토큰이 무효하거나 회원이 비활성 상태인 경우
   */
  @Transactional
  public void resetPassword(String resetToken, String newPassword) {

    // 회원가입과 동일한 비밀번호 형식 검증
    PasswordValidator.validate(newPassword);

    // 기존 비밀번호 금칙어 검사
    if (passwordBlocklistRepository.existsByWordAndMatchTypeAndEnabledTrue(
        newPassword, BlocklistMatchType.EXACT)) {
      LOG.debug("비밀번호 재설정 거부: reason=blockedPassword");
      throw new InvalidRequestException("쉽게 추측되거나 유출된 비밀번호입니다. 다른 비밀번호를 입력해 주세요.");
    }

    // resetToken에 연결된 기존 회원을 직접 조회한다.
    String memberId = emailVerificationService.findPasswordResetMemberId(resetToken);

    // 회원 탈퇴와 비밀번호 재설정이 동시에 진행되지 않도록 회원 행을 잠근다.
    Member member =
        memberRepository
            .findByIdForUpdate(memberId)
            .filter(Member::isActive)
            .filter(m -> m.getProvider() == MemberProvider.LOCAL)
            .filter(m -> m.getEmail() != null)
            .orElseThrow(InvalidEmailVerificationTokenException::new);

    // 기존 비밀번호와 동일한 값은 거부
    if (passwordEncoder.matches(newPassword, member.getPassword())) {
      LOG.debug("비밀번호 재설정 거부: reason=samePassword");
      throw new InvalidRequestException("기존 비밀번호와 다른 비밀번호를 입력해 주세요.");
    }

    // 현재 유효한 resetToken을 한 번만 소비
    emailVerificationService.consumePasswordResetToken(memberId, resetToken);

    // 새 비밀번호를 기존 BCrypt 방식으로 암호화
    String encodedPassword = passwordEncoder.encode(newPassword);

    // 회원 비밀번호 UPDATE
    int updated =
        memberRepository.updatePassword(member.getId(), encodedPassword, LocalDateTime.now());

    if (updated != 1) {
      LOG.warn("비밀번호 변경 실패: memberId={}, updatedRows={}", memberId, updated);
      throw new InvalidEmailVerificationTokenException();
    }

    // 기존 로그인 실패 횟수 삭제 및 잠금 해제
    loginAttemptService.resetFailures(member.getEmail());
    LOG.info("비밀번호 변경 저장: memberId={}", memberId);
  }

  /**
   * 비밀번호 재설정이 가능한 LOCAL 회원을 조회한다.
   *
   * @param email 정규화된 이메일
   * @return 활성 LOCAL 회원, 재설정 대상이 아니면 empty
   */
  private Optional<Member> findActiveLocalMember(String email) {
    return memberRepository
        .findByEmailAndProvider(email, MemberProvider.LOCAL)
        .filter(Member::isActive);
  }
}
