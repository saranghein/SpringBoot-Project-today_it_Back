package com.todayit.common.auth.token;

/**
 * Refresh Token에 연결된 로그인 세션 정보를 나타낸다.
 *
 * @param memberId 세션 소유 회원 식별자
 * @param sessionId 로그인 세션 식별자
 */
public record RefreshTokenSession(String memberId, String sessionId) {}
