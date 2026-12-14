package com.todayit.member.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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
import com.todayit.member.exception.LoginFailedException;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.repository.MemberRepository;
import com.todayit.member.service.command.MemberWithdrawalCommand;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class MemberWithdrawalServiceTest {

  private static final String MEMBER_ID = "member-1";
  private static final String REDIRECT_URI = "http://localhost:3000/oauth/google/callback";

  @Mock private MemberRepository memberRepository;
  @Mock private GoogleOAuthClient googleOAuthClient;
  @Mock private KakaoOAuthClient kakaoOAuthClient;
  @Mock private MemberProfileFacade memberProfileFacade;
  @Mock private Member member;

  private MemberWithdrawalService service;

  @BeforeEach
  void setUp() {
    service =
        new MemberWithdrawalService(
            memberRepository, googleOAuthClient, kakaoOAuthClient, memberProfileFacade);
  }

  @Test
  @DisplayName("LOCAL 회원은 비밀번호 인증과 탈퇴를 Facade에 위임한다")
  void withdrawsLocalMember() {
    // given
    givenActiveMember(MemberProvider.LOCAL);

    // when
    service.withdraw(MEMBER_ID, new MemberWithdrawalCommand("password123!", null, null));

    // then
    verify(memberProfileFacade).withdrawLocal(MEMBER_ID, "password123!");
    verify(memberProfileFacade).cleanupWithdrawnProfileImages(MEMBER_ID);
    verify(memberProfileFacade, never()).withdraw(MEMBER_ID);
    verify(memberRepository).findActiveProviderById(MEMBER_ID);
    verify(memberRepository, never()).findById(MEMBER_ID);
    verifyNoInteractions(googleOAuthClient, kakaoOAuthClient);
  }

  @Test
  @DisplayName("LOCAL 탈퇴 인증 실패를 전파한다")
  void rejectsInvalidLocalPassword() {
    // given
    givenActiveMember(MemberProvider.LOCAL);
    doThrow(new LoginFailedException())
        .when(memberProfileFacade)
        .withdrawLocal(MEMBER_ID, "wrong-password");

    // when & then
    assertThrows(
        LoginFailedException.class,
        () ->
            service.withdraw(MEMBER_ID, new MemberWithdrawalCommand("wrong-password", null, null)));

    verify(memberProfileFacade).withdrawLocal(MEMBER_ID, "wrong-password");
    verify(memberProfileFacade, never()).withdraw(MEMBER_ID);
    verifyNoInteractions(googleOAuthClient, kakaoOAuthClient);
    verify(memberProfileFacade, never()).cleanupWithdrawnProfileImages(any());
  }

  @Test
  @DisplayName("LOCAL 회원에게 비밀번호가 없으면 Facade의 요청 오류를 전파한다")
  void rejectsSocialAuthenticationForLocalMember() {
    // given
    givenActiveMember(MemberProvider.LOCAL);
    doThrow(new InvalidRequestException("LOCAL 회원은 현재 비밀번호를 입력해 주세요."))
        .when(memberProfileFacade)
        .withdrawLocal(MEMBER_ID, null);

    // when & then
    InvalidRequestException exception =
        assertThrows(
            InvalidRequestException.class,
            () ->
                service.withdraw(
                    MEMBER_ID, new MemberWithdrawalCommand(null, "code", REDIRECT_URI)));

    assertEquals("LOCAL 회원은 현재 비밀번호를 입력해 주세요.", exception.getMessage());
    verify(memberProfileFacade).withdrawLocal(MEMBER_ID, null);
    verify(memberProfileFacade, never()).withdraw(MEMBER_ID);
    verifyNoInteractions(googleOAuthClient, kakaoOAuthClient);
    verify(memberProfileFacade, never()).cleanupWithdrawnProfileImages(any());
  }

  @Test
  @DisplayName("Kakao 회원은 동일 계정 확인 및 연결 해제 후 탈퇴한다")
  void withdrawsKakaoMember() {
    // given
    givenActiveMember(MemberProvider.KAKAO);

    when(member.getProviderUserId()).thenReturn("123456789");
    when(kakaoOAuthClient.exchangeCode("code", REDIRECT_URI)).thenReturn("kakao-access");
    when(kakaoOAuthClient.getUserInfo("kakao-access"))
        .thenReturn(new KakaoIdentity("123456789", null, false));
    when(kakaoOAuthClient.unlink("kakao-access")).thenReturn("123456789");

    // when
    service.withdraw(MEMBER_ID, new MemberWithdrawalCommand(null, "code", REDIRECT_URI));

    // then
    InOrder order = inOrder(kakaoOAuthClient, memberProfileFacade);

    order.verify(kakaoOAuthClient).exchangeCode("code", REDIRECT_URI);
    order.verify(kakaoOAuthClient).getUserInfo("kakao-access");
    order.verify(kakaoOAuthClient).unlink("kakao-access");
    order.verify(memberProfileFacade).withdraw(MEMBER_ID);
    order.verify(memberProfileFacade).cleanupWithdrawnProfileImages(MEMBER_ID);

    verify(memberProfileFacade, never()).withdrawLocal(any(), any());
  }

  @Test
  @DisplayName("Kakao에서 다른 계정으로 인증하면 연결 해제와 탈퇴를 수행하지 않는다")
  void rejectsDifferentKakaoAccount() {
    // given
    givenActiveMember(MemberProvider.KAKAO);

    when(member.getProviderUserId()).thenReturn("123456789");
    when(kakaoOAuthClient.exchangeCode("code", REDIRECT_URI)).thenReturn("kakao-access");
    when(kakaoOAuthClient.getUserInfo("kakao-access"))
        .thenReturn(new KakaoIdentity("987654321", null, false));

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () ->
                service.withdraw(
                    MEMBER_ID, new MemberWithdrawalCommand(null, "code", REDIRECT_URI)));

    // then
    assertEquals(MemberErrorCode.WITHDRAWAL_ACCOUNT_MISMATCH, exception.getErrorCode());

    verify(kakaoOAuthClient, never()).unlink(any());
    verifyNoInteractions(memberProfileFacade);
  }

  @Test
  @DisplayName("Kakao 연결 해제에 실패하면 자체 회원 탈퇴를 진행하지 않는다")
  void rejectsKakaoWithdrawalWhenUnlinkFails() {
    // given
    givenActiveMember(MemberProvider.KAKAO);

    when(member.getProviderUserId()).thenReturn("123456789");
    when(kakaoOAuthClient.exchangeCode("code", REDIRECT_URI)).thenReturn("kakao-access");
    when(kakaoOAuthClient.getUserInfo("kakao-access"))
        .thenReturn(new KakaoIdentity("123456789", null, false));

    when(kakaoOAuthClient.unlink("kakao-access"))
        .thenThrow(new KakaoOAuthException(KakaoOAuthException.Reason.PROVIDER_UNAVAILABLE));

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () ->
                service.withdraw(
                    MEMBER_ID, new MemberWithdrawalCommand(null, "code", REDIRECT_URI)));

    // then
    assertEquals(MemberErrorCode.KAKAO_UNLINK_FAILED, exception.getErrorCode());
    verifyNoInteractions(memberProfileFacade);
  }

  @Test
  @DisplayName("Google 회원은 동일 계정 확인 및 권한 철회 후 탈퇴한다")
  void withdrawsGoogleMember() {
    // given
    givenActiveMember(MemberProvider.GOOGLE);

    when(member.getProviderUserId()).thenReturn("google-123");

    when(googleOAuthClient.authenticateForWithdrawal("code", REDIRECT_URI))
        .thenReturn(
            new GoogleOAuthClient.AuthenticatedGoogleUser(
                new GoogleIdentity("google-123", null, false), "google-access"));

    // when
    service.withdraw(MEMBER_ID, new MemberWithdrawalCommand(null, "code", REDIRECT_URI));

    // then
    InOrder order = inOrder(googleOAuthClient, memberProfileFacade);

    order.verify(googleOAuthClient).authenticateForWithdrawal("code", REDIRECT_URI);
    order.verify(googleOAuthClient).revoke("google-access");
    order.verify(memberProfileFacade).withdraw(MEMBER_ID);
    order.verify(memberProfileFacade).cleanupWithdrawnProfileImages(MEMBER_ID);

    verify(memberProfileFacade, never()).withdrawLocal(any(), any());
  }

  @Test
  @DisplayName("Google에서 다른 계정으로 인증하면 권한 철회와 탈퇴를 수행하지 않는다")
  void rejectsDifferentGoogleAccount() {
    // given
    givenActiveMember(MemberProvider.GOOGLE);

    when(member.getProviderUserId()).thenReturn("google-123");

    when(googleOAuthClient.authenticateForWithdrawal("code", REDIRECT_URI))
        .thenReturn(
            new GoogleOAuthClient.AuthenticatedGoogleUser(
                new GoogleIdentity("other-account", null, false), "google-access"));

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () ->
                service.withdraw(
                    MEMBER_ID, new MemberWithdrawalCommand(null, "code", REDIRECT_URI)));

    // then
    assertEquals(MemberErrorCode.WITHDRAWAL_ACCOUNT_MISMATCH, exception.getErrorCode());

    verify(googleOAuthClient, never()).revoke(any());
    verifyNoInteractions(memberProfileFacade);
  }

  @Test
  @DisplayName("Google 권한 철회에 실패하면 자체 회원 탈퇴를 진행하지 않는다")
  void rejectsGoogleWithdrawalWhenRevokeFails() {
    // given
    givenActiveMember(MemberProvider.GOOGLE);

    when(member.getProviderUserId()).thenReturn("google-123");

    when(googleOAuthClient.authenticateForWithdrawal("code", REDIRECT_URI))
        .thenReturn(
            new GoogleOAuthClient.AuthenticatedGoogleUser(
                new GoogleIdentity("google-123", null, false), "google-access"));

    doThrow(new GoogleOAuthException(GoogleOAuthException.Reason.PROVIDER_UNAVAILABLE))
        .when(googleOAuthClient)
        .revoke("google-access");

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () ->
                service.withdraw(
                    MEMBER_ID, new MemberWithdrawalCommand(null, "code", REDIRECT_URI)));

    // then
    assertEquals(MemberErrorCode.GOOGLE_REVOKE_FAILED, exception.getErrorCode());
    verifyNoInteractions(memberProfileFacade);
  }

  @Test
  @DisplayName("Google OAuth 인증이 실패하면 권한 철회와 회원 탈퇴를 진행하지 않는다")
  void rejectsGoogleWithdrawalWhenAuthenticationFails() {
    // given
    givenActiveMember(MemberProvider.GOOGLE);

    when(googleOAuthClient.authenticateForWithdrawal("code", REDIRECT_URI))
        .thenThrow(
            new GoogleOAuthException(GoogleOAuthException.Reason.INVALID_AUTHORIZATION_CODE));

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () ->
                service.withdraw(
                    MEMBER_ID, new MemberWithdrawalCommand(null, "code", REDIRECT_URI)));

    // then
    assertEquals(MemberErrorCode.GOOGLE_AUTHENTICATION_FAILED, exception.getErrorCode());

    verify(googleOAuthClient, never()).revoke(any());
    verifyNoInteractions(memberProfileFacade);
  }

  @Test
  @DisplayName("존재하지 않거나 비활성화된 회원은 탈퇴를 처리하지 않는다")
  void rejectsMissingMember() {
    // given
    when(memberRepository.findActiveProviderById(MEMBER_ID)).thenReturn(Optional.empty());

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () ->
                service.withdraw(
                    MEMBER_ID, new MemberWithdrawalCommand("password123!", null, null)));

    // then
    assertEquals(MemberErrorCode.MEMBER_NOT_FOUND, exception.getErrorCode());
    verify(memberRepository, never()).findById(MEMBER_ID);
    verifyNoInteractions(googleOAuthClient, kakaoOAuthClient, memberProfileFacade);
  }

  @Test
  @DisplayName("LOCAL 탈퇴 인증의 회원 식별자 불일치 오류를 전파한다")
  void rejectsDifferentLocalMember() {
    // given
    givenActiveMember(MemberProvider.LOCAL);
    doThrow(new BusinessException(MemberErrorCode.WITHDRAWAL_ACCOUNT_MISMATCH))
        .when(memberProfileFacade)
        .withdrawLocal(MEMBER_ID, "password123!");

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () ->
                service.withdraw(
                    MEMBER_ID, new MemberWithdrawalCommand("password123!", null, null)));

    // then
    assertEquals(MemberErrorCode.WITHDRAWAL_ACCOUNT_MISMATCH, exception.getErrorCode());
    verify(memberProfileFacade).withdrawLocal(MEMBER_ID, "password123!");
    verify(memberProfileFacade, never()).withdraw(MEMBER_ID);
    verifyNoInteractions(googleOAuthClient, kakaoOAuthClient);
    verify(memberProfileFacade, never()).cleanupWithdrawnProfileImages(any());
  }

  @Test
  @DisplayName("Kakao 연결 해제 응답 ID가 현재 회원과 다르면 자체 탈퇴를 거부한다")
  void rejectsDifferentKakaoUnlinkResult() {
    // given
    givenActiveMember(MemberProvider.KAKAO);

    when(member.getProviderUserId()).thenReturn("123456789");
    when(kakaoOAuthClient.exchangeCode("code", REDIRECT_URI)).thenReturn("kakao-access");
    when(kakaoOAuthClient.getUserInfo("kakao-access"))
        .thenReturn(new KakaoIdentity("123456789", null, false));
    when(kakaoOAuthClient.unlink("kakao-access")).thenReturn("987654321");

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () ->
                service.withdraw(
                    MEMBER_ID, new MemberWithdrawalCommand(null, "code", REDIRECT_URI)));

    // then
    assertEquals(MemberErrorCode.KAKAO_UNLINK_FAILED, exception.getErrorCode());
    verifyNoInteractions(memberProfileFacade);
  }

  @Test
  @DisplayName("소셜 연결 해제 후 자체 탈퇴가 실패하면 예외를 전파한다")
  void propagatesFailureAfterSocialUnlink() {
    // given
    givenActiveMember(MemberProvider.KAKAO);

    when(member.getProviderUserId()).thenReturn("123456789");
    when(kakaoOAuthClient.exchangeCode("code", REDIRECT_URI)).thenReturn("kakao-access");
    when(kakaoOAuthClient.getUserInfo("kakao-access"))
        .thenReturn(new KakaoIdentity("123456789", null, false));
    when(kakaoOAuthClient.unlink("kakao-access")).thenReturn("123456789");

    doThrow(new IllegalStateException("DB 처리 실패")).when(memberProfileFacade).withdraw(MEMBER_ID);

    // when
    assertThrows(
        IllegalStateException.class,
        () -> service.withdraw(MEMBER_ID, new MemberWithdrawalCommand(null, "code", REDIRECT_URI)));

    // then
    verify(kakaoOAuthClient).unlink("kakao-access");
    verify(memberProfileFacade).withdraw(MEMBER_ID);
    verify(memberProfileFacade, never()).cleanupWithdrawnProfileImages(any());
  }

  @Test
  @DisplayName("가입 방식 조회 이후 회원이 비활성화되면 OAuth 인증을 수행하지 않는다")
  void rejectsMemberDeactivatedAfterProviderLookup() {
    // given
    when(memberRepository.findActiveProviderById(MEMBER_ID))
        .thenReturn(Optional.of(MemberProvider.GOOGLE));

    when(memberRepository.findById(MEMBER_ID)).thenReturn(Optional.of(member));

    when(member.isActive()).thenReturn(false);

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () ->
                service.withdraw(
                    MEMBER_ID, new MemberWithdrawalCommand(null, "code", REDIRECT_URI)));

    // then
    assertEquals(MemberErrorCode.MEMBER_NOT_FOUND, exception.getErrorCode());
    verifyNoInteractions(googleOAuthClient, kakaoOAuthClient, memberProfileFacade);
  }

  private void givenActiveMember(MemberProvider provider) {
    when(memberRepository.findActiveProviderById(MEMBER_ID)).thenReturn(Optional.of(provider));

    if (provider != MemberProvider.LOCAL) {
      when(memberRepository.findById(MEMBER_ID)).thenReturn(Optional.of(member));

      when(member.isActive()).thenReturn(true);
    }
  }
}
