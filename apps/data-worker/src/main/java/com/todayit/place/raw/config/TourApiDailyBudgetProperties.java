package com.todayit.place.raw.config;

import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * TourAPI 요청 한도와 날짜 경계를 설정한다.
 *
 * @param dailyLimit 하루에 예약할 수 있는 최대 요청 수
 * @param zone 현지 자정을 기준으로 날짜를 계산할 시간대
 */
@ConfigurationProperties("todayit.place.sources.tourapi.budget")
public record TourApiDailyBudgetProperties(int dailyLimit, String zone) {

  /**
   * 요청 한도와 시간대를 시작 시 검증한다.
   *
   * @param dailyLimit 양수인 하루 호출 예산
   * @param zone Java의 시간대 ID
   * @throws IllegalArgumentException 한도가 양수가 아니거나 시간대가 비어 있을 때
   * @throws java.time.DateTimeException 시간대 ID가 유효하지 않을 때
   */
  public TourApiDailyBudgetProperties {
    if (dailyLimit <= 0 || zone == null || zone.isBlank()) {
      throw new IllegalArgumentException("TourAPI 일일 호출 예산과 시간대를 확인해야 합니다.");
    }
    ZoneId.of(zone);
  }
}
