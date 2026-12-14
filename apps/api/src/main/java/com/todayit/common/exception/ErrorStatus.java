package com.todayit.common.exception;

/** API 오류를 HTTP 상태로 변환하기 위한 상태 구분이다. */
public enum ErrorStatus {
  BAD_REQUEST,
  UNAUTHORIZED,
  NOT_FOUND,
  CONFLICT,
  PAYLOAD_TOO_LARGE,
  UNSUPPORTED_MEDIA_TYPE,
  INTERNAL_SERVER_ERROR
}
