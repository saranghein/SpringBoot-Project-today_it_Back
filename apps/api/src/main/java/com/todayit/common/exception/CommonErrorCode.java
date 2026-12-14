package com.todayit.common.exception;

/** 여러 기능에서 공통으로 사용하는 오류 코드이다. */
public enum CommonErrorCode implements ErrorCode {
  /** 일반적인 요청값이 올바르지 않은 경우이다. */
  INVALID_REQUEST("INVALID_REQUEST", "요청값이 올바르지 않습니다.", ErrorStatus.BAD_REQUEST),

  /** 페이지 번호 또는 크기가 올바르지 않은 경우이다. */
  INVALID_PAGINATION("INVALID_PAGINATION", "페이지 요청값이 올바르지 않습니다.", ErrorStatus.BAD_REQUEST),

  /** Multipart 파일 또는 요청 크기가 허용 범위를 초과한 경우이다. */
  PAYLOAD_TOO_LARGE("PAYLOAD_TOO_LARGE", "요청 크기가 허용 범위를 초과했습니다.", ErrorStatus.PAYLOAD_TOO_LARGE),

  /** 지원하지 않는 요청의 Content-Type이 전달된 경우이다. */
  UNSUPPORTED_MEDIA_TYPE(
      "UNSUPPORTED_MEDIA_TYPE", "지원하지 않는 요청 형식입니다.", ErrorStatus.UNSUPPORTED_MEDIA_TYPE);

  /** 클라이언트에 전달할 오류 코드이다. */
  private final String code;

  /** 클라이언트에 전달할 오류 메시지이다. */
  private final String message;

  /** 오류를 변환할 HTTP 상태이다. */
  private final ErrorStatus status;

  /**
   * 공통 오류 코드를 생성힌다.
   *
   * @param code 클라이언트에 전달할 오류 코드
   * @param message 클라이언트에 전달할 오류 메시지
   * @param status 오류를 변환할 HTTP 상태
   */
  CommonErrorCode(String code, String message, ErrorStatus status) {
    this.code = code;
    this.message = message;
    this.status = status;
  }

  /**
   * 클라이언트에 전달할 오류 코드를 반환힌다.
   *
   * @return 오류 코드
   */
  @Override
  public String code() {
    return code;
  }

  /**
   * 클라이언트에 전달할 오류 메시지를 반환힌다.
   *
   * @return 오류 메시지
   */
  @Override
  public String message() {
    return message;
  }

  /**
   * 오류를 변환할 HTTP 상태를 반환힌다.
   *
   * @return 오류 상태
   */
  @Override
  public ErrorStatus status() {
    return status;
  }
}
