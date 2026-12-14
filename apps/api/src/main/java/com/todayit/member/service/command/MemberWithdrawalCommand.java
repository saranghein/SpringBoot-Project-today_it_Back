package com.todayit.member.service.command;

/**
 * 회원 탈퇴 시 본인 확인에 사용하는 정보이다.
 *
 * <p>LOCAL 회원은 현재 비밀번호를 사용하고, 소셜 회원은 OAuth 인가 코드와 Redirect URI를 사용한다.
 *
 * @param password LOCAL 회원의 현재 비밀번호
 * @param authorizationCode GOOGLE·KAKAO OAuth 인가 코드
 * @param redirectUri OAuth 인증 요청에 사용한 Redirect URI
 */
public record MemberWithdrawalCommand(
    String password, String authorizationCode, String redirectUri) {}
