package com.todayit.place.client.external;

/** 레드테이블과 문화시설의 HTTP 전송 직전에 호출 예산을 예약한다. */
public interface PlaceSourceRequestBudget {
  /**
   * @param provider 공급원 코드
   * @throws PlaceSourceException 일일 예산을 소진했을 때
   */
  void reserve(String provider);
}
