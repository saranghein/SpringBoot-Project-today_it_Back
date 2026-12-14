package com.todayit.member.exception;

import com.todayit.common.exception.ErrorCode;
import com.todayit.common.exception.ErrorStatus;

/** 회원 기능에서 사용하는 오류 코드이다. */
public enum MemberErrorCode implements ErrorCode {
  /** 이메일 또는 비밀번호가 올바르지 않은 경우이다. */
  LOGIN_FAILED("LOGIN_FAILED", "이메일 또는 비밀번호가 올바르지 않습니다.", ErrorStatus.UNAUTHORIZED),

  /** 로그인 실패 횟수 제한에 도달하여 로그인이 잠긴 경우이다. */
  LOGIN_LOCKED("LOGIN_LOCKED", "로그인 시도 횟수를 초과했습니다. 비밀번호를 변경해주세요.", ErrorStatus.UNAUTHORIZED),

  /** 인증번호가 만료되었거나 존재하지 않는 경우이다. */
  EMAIL_VERIFICATION_CODE_EXPIRED(
      "EMAIL_VERIFICATION_CODE_EXPIRED", "인증번호가 만료되었거나 존재하지 않습니다.", ErrorStatus.BAD_REQUEST),

  /** 입력한 이메일 인증번호가 올바르지 않은 경우이다. */
  EMAIL_VERIFICATION_CODE_INVALID(
      "EMAIL_VERIFICATION_CODE_INVALID", "인증번호가 올바르지 않습니다.", ErrorStatus.BAD_REQUEST),

  /** 인증번호 재발송 대기 시간이 지나지 않은 경우이다. */
  EMAIL_VERIFICATION_RESEND_TOO_SOON(
      "EMAIL_VERIFICATION_RESEND_TOO_SOON", "인증번호는 1분 후 다시 요청할 수 있습니다.", ErrorStatus.BAD_REQUEST),

  /** 이메일 인증 완료 토큰 또는 비밀번호 재설정 토큰이 유효하지 않은 경우이다. */
  EMAIL_VERIFICATION_TOKEN_INVALID(
      "EMAIL_VERIFICATION_TOKEN_INVALID", "이메일 인증 정보가 유효하지 않습니다.", ErrorStatus.BAD_REQUEST),

  /** 이미 등록된 LOCAL 이메일로 가입하려는 경우이다. */
  EMAIL_ALREADY_EXISTS("EMAIL_ALREADY_EXISTS", "이미 사용 중인 이메일입니다.", ErrorStatus.CONFLICT),

  /** 이미 사용 중인 닉네임을 요청한 경우이다. */
  NICKNAME_ALREADY_EXISTS("NICKNAME_ALREADY_EXISTS", "이미 사용 중인 닉네임입니다.", ErrorStatus.CONFLICT),

  /** 마지막 닉네임 변경 후 90일이 지나지 않은 경우이다. */
  NICKNAME_CHANGE_TOO_SOON(
      "NICKNAME_CHANGE_TOO_SOON", "닉네임은 마지막 변경 후 90일이 지나야 다시 변경할 수 있습니다.", ErrorStatus.BAD_REQUEST),

  /** 이메일 인증번호 발송에 실패한 경우이다. */
  EMAIL_DELIVERY_FAILED(
      "EMAIL_DELIVERY_FAILED", "인증 이메일 발송에 실패했습니다.", ErrorStatus.INTERNAL_SERVER_ERROR),

  /** 이메일 인증번호 발송 횟수 제한에 도달한 경우이다. */
  EMAIL_VERIFICATION_SEND_LIMIT_EXCEEDED(
      "EMAIL_VERIFICATION_SEND_LIMIT_EXCEEDED",
      "이메일 인증 요청 횟수를 초과했습니다. 30분 후 다시 시도해 주세요.",
      ErrorStatus.BAD_REQUEST),

  /** 토큰 갱신에 사용할 Refresh Token 또는 해당 회원의 상태가 유효하지 않은 경우이다. */
  REFRESH_TOKEN_INVALID(
      "REFRESH_TOKEN_INVALID", "Refresh Token이 유효하지 않습니다.", ErrorStatus.UNAUTHORIZED),

  /** Google 회원가입 인증 정보가 만료되었거나 유효하지 않은 경우이다. */
  GOOGLE_SIGNUP_TOKEN_INVALID(
      "GOOGLE_SIGNUP_TOKEN_INVALID",
      "Google 회원가입 인증 정보가 만료되었거나 유효하지 않습니다.",
      ErrorStatus.BAD_REQUEST),

  /** 이미 가입된 Google 계정으로 다시 가입하려는 경우이다. */
  GOOGLE_ACCOUNT_ALREADY_EXISTS(
      "GOOGLE_ACCOUNT_ALREADY_EXISTS", "이미 가입된 Google 계정입니다.", ErrorStatus.CONFLICT),

  /** Google 인증 또는 인증한 회원의 상태 검증에 실패한 경우이다. */
  GOOGLE_AUTHENTICATION_FAILED(
      "GOOGLE_AUTHENTICATION_FAILED", "Google 인증에 실패했습니다.", ErrorStatus.UNAUTHORIZED),

  /** Google 인증 서버와 통신하는 중 장애가 발생한 경우이다. */
  GOOGLE_AUTH_SERVER_ERROR(
      "GOOGLE_AUTH_SERVER_ERROR", "Google 인증 서버에 연결할 수 없습니다.", ErrorStatus.INTERNAL_SERVER_ERROR),

  /** Kakao 회원가입 인증 정보가 만료되었거나 유효하지 않은 경우이다. */
  KAKAO_SIGNUP_TOKEN_INVALID(
      "KAKAO_SIGNUP_TOKEN_INVALID", "Kakao 회원가입 인증 정보가 만료되었거나 유효하지 않습니다.", ErrorStatus.BAD_REQUEST),

  /** Kakao 인증 또는 인증한 회원의 상태 검증에 실패한 경우이다. */
  KAKAO_AUTHENTICATION_FAILED(
      "KAKAO_AUTHENTICATION_FAILED", "Kakao 인증에 실패했습니다.", ErrorStatus.UNAUTHORIZED),

  /** Kakao 인증 서버와 통신하는 중 장애가 발생한 경우이다. */
  KAKAO_AUTH_SERVER_ERROR(
      "KAKAO_AUTH_SERVER_ERROR", "Kakao 인증 서버에 연결할 수 없습니다.", ErrorStatus.INTERNAL_SERVER_ERROR),

  /** 이미 가입된 Kakao 계정으로 다시 가입하려는 경우이다. */
  KAKAO_ACCOUNT_ALREADY_EXISTS(
      "KAKAO_ACCOUNT_ALREADY_EXISTS", "이미 가입된 Kakao 계정입니다.", ErrorStatus.CONFLICT),

  /** 탈퇴를 요청한 회원과 재인증한 계정이 일치하지 않는 경우이다. */
  WITHDRAWAL_ACCOUNT_MISMATCH(
      "WITHDRAWAL_ACCOUNT_MISMATCH", "현재 로그인한 회원과 재인증한 계정이 일치하지 않습니다.", ErrorStatus.UNAUTHORIZED),

  /** Kakao 계정 연결 해제에 실패한 경우이다. */
  KAKAO_UNLINK_FAILED(
      "KAKAO_UNLINK_FAILED",
      "카카오 계정 연결 해제에 실패했습니다. 잠시 후 다시 시도해 주세요.",
      ErrorStatus.INTERNAL_SERVER_ERROR),

  /** Google OAuth 권한 철회에 실패한 경우이다. */
  GOOGLE_REVOKE_FAILED(
      "GOOGLE_REVOKE_FAILED",
      "구글 계정 연결 해제에 실패했습니다. 잠시 후 다시 시도해 주세요.",
      ErrorStatus.INTERNAL_SERVER_ERROR),

  /** 동일 이메일의 로그인 요청이 이미 처리 중인 경우이다. */
  LOGIN_IN_PROGRESS("LOGIN_IN_PROGRESS", "로그인 요청을 처리 중입니다. 잠시 후 다시 시도해 주세요.", ErrorStatus.CONFLICT),

  /** 요청 대상 회원을 찾을 수 없거나 활성 회원이 아닌 경우이다. */
  MEMBER_NOT_FOUND("MEMBER_NOT_FOUND", "회원을 찾을 수 없습니다.", ErrorStatus.NOT_FOUND),

  /** 프로필 이미지 등록에 필요한 약관에 동의하지 않은 경우이다. */
  PROFILE_IMAGE_CONSENT_REQUIRED(
      "PROFILE_IMAGE_CONSENT_REQUIRED", "프로필 이미지 등록을 위한 약관 동의가 필요합니다.", ErrorStatus.BAD_REQUEST),

  /** 선호정보 저장에 필요한 약관에 동의하지 않은 경우이다. */
  PREFERENCE_CONSENT_REQUIRED(
      "PREFERENCE_CONSENT_REQUIRED", "선호정보 저장을 위한 약관 동의가 필요합니다.", ErrorStatus.BAD_REQUEST),

  /** 인증번호 발송 후 인증 상태를 활성화하지 못한 경우이다. */
  EMAIL_VERIFICATION_ACTIVATION_FAILED(
      "EMAIL_VERIFICATION_ACTIVATION_FAILED",
      "인증번호 발송 후 인증 상태 저장에 실패했습니다. 잠시 후 다시 시도해 주세요.",
      ErrorStatus.INTERNAL_SERVER_ERROR);

  /** 클라이언트에 전달할 오류 코드이다. */
  private final String code;

  /** 클라이언트에 전달할 오류 메시지이다. */
  private final String message;

  /** 오류를 변환할 HTTP 상태이다. */
  private final ErrorStatus status;

  /**
   * 회원 오류 코드를 생성한다.
   *
   * @param code 클라이언트에 전달할 오류 코드
   * @param message 클라이언트에 전달할 오류 메시지
   * @param status 오류를 변환할 HTTP 상태
   */
  MemberErrorCode(String code, String message, ErrorStatus status) {
    this.code = code;
    this.message = message;
    this.status = status;
  }

  /**
   * 클라이언트에 전달할 오류 코드를 반환한다.
   *
   * @return 오류 코드
   */
  @Override
  public String code() {
    return code;
  }

  /**
   * 클라이언트에 전달할 오류 메시지를 반환한다.
   *
   * @return 오류 메시지
   */
  @Override
  public String message() {
    return message;
  }

  /**
   * 오류를 변환할 HTTP 상태를 반환한다.
   *
   * @return 오류 상태
   */
  @Override
  public ErrorStatus status() {
    return status;
  }
}
