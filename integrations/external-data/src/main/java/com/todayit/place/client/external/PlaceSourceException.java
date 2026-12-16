package com.todayit.place.client.external;

/** 비밀키·요청 URL·응답 본문을 포함하지 않는 외부 수집 실패입니다. */
public final class PlaceSourceException extends RuntimeException {

  private final Reason reason;

  /**
   * 비밀정보를 포함하지 않는 분류로 예외를 생성합니다. 기술 예외 cause는 보존하지 않습니다.
   *
   * @param reason 실패 분류
   */
  public PlaceSourceException(Reason reason) {
    super("외부 장소 수집 실패: " + reason.name());
    this.reason = reason;
  }

  /**
   * @return 재시도 판단에 사용할 실패 분류
   */
  public Reason getReason() {
    return reason;
  }

  /** 호출자가 재시도 여부와 검수 필요성을 판단하는 데 사용한다. */
  public enum Reason {
    /** 인증 정보가 누락됐거나 공급원이 인증 요청을 거부한 경우를 나타낸다. */
    AUTHENTICATION,

    /** 공급원이 호출 제한에 도달했다는 응답을 반환한 경우를 나타낸다. */
    RATE_LIMIT,

    /** 애플리케이션에서 관리하는 일일 호출 예산을 소진한 경우를 나타낸다. */
    BUDGET_EXHAUSTED,

    /** 타임아웃이나 공급원 서버 장애로 다시 시도할 수 있는 경우를 나타낸다. */
    TRANSIENT,

    /** 요청 값이나 조회 조건이 허용 범위를 벗어난 경우를 나타낸다. */
    INVALID_REQUEST,

    /** 응답의 형식, 필수 필드 또는 건수가 연동 계약을 충족하지 못한 경우를 나타낸다. */
    INVALID_RESPONSE,

    /** 해당 공급원이 요청한 조회 방식이나 구성 요소를 지원하지 않는 경우를 나타낸다. */
    UNSUPPORTED
  }
}
