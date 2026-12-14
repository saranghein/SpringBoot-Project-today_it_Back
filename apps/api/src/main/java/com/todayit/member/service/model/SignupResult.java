package com.todayit.member.service.model;

import com.todayit.member.entity.Member;

/**
 * 회원가입 및 후속 처리 결과를 나타낸다.
 *
 * <p>회원 생성 커밋 이후의 이미지 처리 결과와 자동 로그인 결과를 구분하여 전달한다.
 *
 * @param member 생성된 회원
 * @param profileImage 등록한 프로필 이미지 URL. 미첨부 또는 등록 성공 미확인 시 null
 * @param profileImageStatus 이미지 등록 결과
 * @param loginResult 로그인 토큰 발급 결과. 자동 로그인 장애 시 null
 */
public record SignupResult(
    Member member,
    String profileImage,
    ProfileImageStatus profileImageStatus,
    LoginResult loginResult) {

  /** 회원가입 요청에 포함된 프로필 이미지의 처리 결과이다. */
  public enum ProfileImageStatus {
    /** 이미지를 첨부하지 않은 경우이다. */
    NOT_REQUESTED,
    /** 이미지 등록이 완료된 경우이다. */
    UPLOADED,
    /** 이미지 등록 성공을 확인하지 못한 경우이다. 프로필 조회 후 필요하면 재등록한다. */
    FAILED
  }
}
