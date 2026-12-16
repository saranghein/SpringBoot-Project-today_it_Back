package com.todayit.place.raw.repository;

import java.time.LocalDate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 공급원과 인증키별 하루 사용량을 원자적으로 차감한다. */
@Repository
public class PlaceSourceDailyUsageRepository {
  private final JdbcTemplate jdbc;

  /**
   * @param jdbc 워커 DB 접근 도구
   */
  public PlaceSourceDailyUsageRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * @param provider 공급원 코드
   * @param hash 발급키 해시
   * @param date 집계 기준 날짜
   * @param limit 하루 최대 요청 수
   * @return 요청을 예약했으면 true
   */
  public boolean tryReserve(String provider, String hash, LocalDate date, int limit) {
    return jdbc.update(
            """
        INSERT INTO place_source_daily_usage (provider, service_key_hash, budget_date, request_count)
        VALUES (?, ?, ?, 1)
        ON CONFLICT (provider, service_key_hash, budget_date) DO UPDATE
        SET request_count = place_source_daily_usage.request_count + 1
        WHERE place_source_daily_usage.request_count < ?
        """,
            provider,
            hash,
            date,
            limit)
        > 0;
  }
}
