package com.todayit.member.service;

import com.todayit.common.exception.BusinessException;
import com.todayit.common.exception.InvalidRequestException;
import com.todayit.member.client.external.GoogleIdentity;
import com.todayit.member.client.external.GoogleOAuthClient;
import com.todayit.member.client.external.GoogleOAuthException;
import com.todayit.member.client.external.KakaoIdentity;
import com.todayit.member.client.external.KakaoOAuthClient;
import com.todayit.member.client.external.KakaoOAuthException;
import com.todayit.member.entity.Member;
import com.todayit.member.entity.MemberProvider;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.repository.MemberRepository;
import com.todayit.member.service.command.MemberWithdrawalCommand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.stereotype.Service;

/** 회원 탈퇴 시 가입 방식에 따른 본인 확인과 소셜 연결 해제를 조정한다. */
@Service
public class MemberWithdrawalService {
  private static final Logger LOG = LoggerFactory.getLogger(MemberWithdrawalService.class);

  private final MemberRepository memberRepository;
  private final GoogleOAuthClient googleOAuthClient;
  private final KakaoOAuthClient kakaoOAuthClient;
  private final MemberProfileFacade memberProfileFacade;

  /**
   * 회원 탈퇴 처리에 필요한 기존 서비스와 OAuth 클라이언트를 주입받는다.
   *
   * @param memberRepository 회원 조회 Repository
   * @param googleOAuthClient Google OAuth 인증 및 권한 철회 클라이언트
   * @param kakaoOAuthClient Kakao OAuth 인증 및 연결 해제 클라이언트
   * @param memberProfileFacade 회원 비활성화 및 로그인 세션 삭제 Facade
   */
  public MemberWithdrawalService(
      MemberRepository memberRepository,
      GoogleOAuthClient googleOAuthClient,
      KakaoOAuthClient kakaoOAuthClient,
      MemberProfileFacade memberProfileFacade) {
    this.memberRepository = memberRepository;
    this.googleOAuthClient = googleOAuthClient;
    this.kakaoOAuthClient = kakaoOAuthClient;
    this.memberProfileFacade = memberProfileFacade;
  }

  /**
   * 활성 회원의 가입 방식에 따라 본인을 확인하고 탈퇴 처리한다.
   *
   * <p>LOCAL 회원은 회원 엔티티를 사전에 조회하지 않고, 현재 비밀번호 검증과 탈퇴를 동일한 DB 트랜잭션에서 처리한다.
   *
   * <p>GOOGLE·KAKAO 회원은 OAuth 인증으로 동일 계정인지 확인하고 외부 연결 해제에 성공한 뒤 자체 탈퇴를 처리한다.
   *
   * <p>자체 탈퇴가 완료된 이후 등록된 프로필 파일을 정리한다.
   *
   * @param memberId 인증된 회원 식별자
   * @param command 가입 방식에 따른 탈퇴 인증 정보
   * @throws InvalidRequestException 가입 방식에 맞는 인증 정보가 없는 경우
   * @throws BusinessException 회원 조회, 본인 확인 또는 소셜 연결 해제에 실패한 경우
   */
  public void withdraw(String memberId, MemberWithdrawalCommand command) {
    // 회원 엔티티를 적재하지 않고 활성 회원의 가입 방식만 조회한다.
    MemberProvider provider =
        memberRepository
            .findActiveProviderById(memberId)
            .orElseThrow(() -> new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND));

    if (provider == MemberProvider.LOCAL) {
      // 회원 행 잠금 이후 최신 비밀번호를 확인하고 탈퇴 처리한다.
      memberProfileFacade.withdrawLocal(memberId, command.password());

    } else {
      // 소셜 계정 식별자 확인에 필요한 회원 정보를 조회한다.
      Member member =
          memberRepository
              .findById(memberId)
              .filter(Member::isActive)
              .orElseThrow(() -> new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND));

      // 외부 OAuth 연동은 DB 트랜잭션 밖에서 수행한다.
      if (provider == MemberProvider.KAKAO) {
        verifyAndUnlinkKakao(member, command);

      } else if (provider == MemberProvider.GOOGLE) {
        verifyAndRevokeGoogle(member, command);

      } else {
        throw new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND);
      }

      try {
        memberProfileFacade.withdraw(memberId);

      } catch (RuntimeException exception) {
        // 외부 소셜 연결 해제는 DB 트랜잭션 롤백으로 복구할 수 없다.
        LOG.error(
            "소셜 연결 해제 후 자체 회원 탈퇴 실패: memberId={}, provider={}, error={}, code={}, cause={}",
            memberId,
            provider,
            exception.getClass().getSimpleName(),
            exception instanceof BusinessException businessException
                ? businessException.getErrorCode().code()
                : null,
            NestedExceptionUtils.getMostSpecificCause(exception).getClass().getSimpleName());

        throw exception;
      }
    }

    // DB 탈퇴 트랜잭션이 완료된 이후 외부 파일을 정리한다.
    memberProfileFacade.cleanupWithdrawnProfileImages(memberId);
  }

  /**
   * Kakao 계정 고유 ID를 확인한 뒤 소셜 연결을 해제한다.
   *
   * @param member 현재 로그인한 KAKAO 회원
   * @param command Kakao 인가 코드 및 Redirect URI
   */
  private void verifyAndUnlinkKakao(Member member, MemberWithdrawalCommand command) {
    validateSocialRequest(command);

    String accessToken;
    KakaoIdentity identity;

    try {
      // 기존 카카오 로그인과 동일한 인증 단계만 재사용한다.
      accessToken =
          kakaoOAuthClient.exchangeCode(command.authorizationCode(), command.redirectUri());

      identity = kakaoOAuthClient.getUserInfo(accessToken);
    } catch (KakaoOAuthException exception) {
      throw KakaoLoginService.convertKakaoError(exception);
    }

    // 다른 카카오 계정이면 연결 해제 API를 호출하지 않는다.
    if (member.getProviderUserId() == null
        || identity == null
        || !member.getProviderUserId().equals(identity.providerUserId())) {
      LOG.warn(
          "회원 탈퇴 본인 확인 실패: provider={}, code={}",
          member.getProvider(),
          MemberErrorCode.WITHDRAWAL_ACCOUNT_MISMATCH.code());
      throw new BusinessException(MemberErrorCode.WITHDRAWAL_ACCOUNT_MISMATCH);
    }

    try {
      // 새로 발급받은 Access Token으로 해당 카카오 연결을 끊는다.
      String unlinkedUserId = kakaoOAuthClient.unlink(accessToken);

      if (!member.getProviderUserId().equals(unlinkedUserId)) {
        LOG.error("카카오 연결 해제 응답의 회원 식별자 불일치: memberId={}", member.getId());

        throw new BusinessException(MemberErrorCode.KAKAO_UNLINK_FAILED);
      }
      LOG.info("Kakao 계정 연결 해제 완료: memberId={}", member.getId());
    } catch (KakaoOAuthException exception) {
      // 타임아웃 등에서는 카카오 측 연결 해제 여부가 불확실할 수 있다.
      // Access Token 등 인증 정보는 로그에 기록하지 않는다.
      LOG.error(
          "카카오 연결 해제 결과 확인 필요: memberId={}, reason={}", member.getId(), exception.getReason());

      throw new BusinessException(MemberErrorCode.KAKAO_UNLINK_FAILED);
    }
  }

  /**
   * Google ID Token으로 계정 고유 ID를 확인한 뒤 OAuth 권한을 철회한다.
   *
   * @param member 현재 로그인한 GOOGLE 회원
   * @param command Google 인가 코드 및 Redirect URI
   */
  private void verifyAndRevokeGoogle(Member member, MemberWithdrawalCommand command) {
    validateSocialRequest(command);

    GoogleOAuthClient.AuthenticatedGoogleUser authenticated;

    try {
      // 기존 ID Token 서명·발급자·대상 클라이언트 검증을 재사용한다.
      // 탈퇴에서는 권한 철회에 필요한 Google Access Token도 반환받는다.
      authenticated =
          googleOAuthClient.authenticateForWithdrawal(
              command.authorizationCode(), command.redirectUri());
    } catch (GoogleOAuthException exception) {
      throw GoogleLoginService.convertGoogleError(exception);
    }

    GoogleIdentity identity = authenticated == null ? null : authenticated.identity();

    // 이메일이 아닌 Google sub를 기준으로 현재 회원과 비교한다.
    if (member.getProviderUserId() == null
        || identity == null
        || !member.getProviderUserId().equals(identity.providerUserId())) {
      LOG.warn(
          "회원 탈퇴 본인 확인 실패: provider={}, code={}",
          member.getProvider(),
          MemberErrorCode.WITHDRAWAL_ACCOUNT_MISMATCH.code());
      throw new BusinessException(MemberErrorCode.WITHDRAWAL_ACCOUNT_MISMATCH);
    }

    try {
      googleOAuthClient.revoke(authenticated.accessToken());
      LOG.info("Google OAuth 권한 철회 완료: memberId={}", member.getId());
    } catch (GoogleOAuthException exception) {
      // 응답을 받지 못한 경우 Google 측 권한 철회 여부를 확인해야 한다.
      // Google Access Token은 로그에 기록하지 않는다.
      LOG.error("구글 권한 철회 결과 확인 필요: memberId={}, reason={}", member.getId(), exception.getReason());

      throw new BusinessException(MemberErrorCode.GOOGLE_REVOKE_FAILED);
    }
  }

  /**
   * 소셜 회원의 탈퇴 요청에 필요한 입력값을 확인한다.
   *
   * @param command 탈퇴 인증 정보
   * @throws InvalidRequestException 소셜 인증 정보가 없는 경우
   */
  private void validateSocialRequest(MemberWithdrawalCommand command) {
    if (command.authorizationCode() == null || command.redirectUri() == null) {
      throw new InvalidRequestException("소셜 회원은 인가 코드와 Redirect URI를 전달해 주세요.");
    }
  }
}
