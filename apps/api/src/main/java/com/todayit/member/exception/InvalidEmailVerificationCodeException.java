package com.todayit.member.exception;

import com.todayit.common.exception.BusinessException;
import java.util.Map;

/** 입력한 이메일 인증번호가 올바르지 않은 경우 발생하는 예외이다. */
public class InvalidEmailVerificationCodeException extends BusinessException {

  /**
   * 인증번호 불일치 예외를 생성한다.
   *
   * @param failureCount 현재 실패 횟수
   * @param maxFailureCount 인증번호 입력 최대 실패 횟수
   */
  public InvalidEmailVerificationCodeException(long failureCount, long maxFailureCount) {
    super(
        MemberErrorCode.EMAIL_VERIFICATION_CODE_INVALID,
        Map.of("failureCount", failureCount, "maxFailureCount", maxFailureCount));
  }
}
