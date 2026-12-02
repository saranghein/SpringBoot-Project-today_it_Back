package com.todayit.place.raw.service;

import com.todayit.place.client.external.PlaceSourceException;
import com.todayit.place.client.external.PlaceSourceException.Reason;
import com.todayit.place.client.external.PlaceSourceProperties;
import com.todayit.place.client.external.tourapi.TourApiRequestBudget;
import com.todayit.place.raw.config.TourApiDailyBudgetProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 같은 인증키의 일일 요청 예산을 PostgreSQL에서 예약한다. */
@Service
@ConditionalOnProperty(name = "todayit.place.sources.tourapi.enabled", havingValue = "true")
@EnableConfigurationProperties(TourApiDailyBudgetProperties.class)
public class TourApiDailyBudgetService implements TourApiRequestBudget {

  private final JdbcTemplate jdbc;
  private final String keyHash;
  private final ZoneId zone;
  private final int dailyLimit;

  /**
   * @param jdbc 예산을 저장하는 worker DB
   * @param sources TourAPI 인증키 설정
   * @param budget 일일 호출 예산과 집계 시간대
   */
  public TourApiDailyBudgetService(
      JdbcTemplate jdbc, PlaceSourceProperties sources, TourApiDailyBudgetProperties budget) {
    this.jdbc = jdbc;
    this.keyHash = hash(sources.tourapi().serviceKey());
    this.zone = ZoneId.of(budget.zone());
    this.dailyLimit = budget.dailyLimit();
  }

  /**
   * HTTP 요청 전에 한 건을 커밋한다. 전송·응답 오류가 발생한 요청도 사용량에 포함한다.
   *
   * @throws PlaceSourceException 해당 날짜의 예산이 소진됐을 때
   */
  @Override
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void reserve() {
    int reserved =
        jdbc.update(
            """
            INSERT INTO tour_api_daily_usage (service_key_hash, budget_date, request_count)
            VALUES (?, ?, 1)
            ON CONFLICT (service_key_hash, budget_date) DO UPDATE
            SET request_count = tour_api_daily_usage.request_count + 1
            WHERE tour_api_daily_usage.request_count < ?
            """,
            keyHash,
            LocalDate.now(zone),
            dailyLimit);
    if (reserved == 0) {
      throw new PlaceSourceException(Reason.BUDGET_EXHAUSTED);
    }
  }

  private String hash(String key) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("TourAPI 인증키 식별자를 계산할 수 없습니다.", exception);
    }
  }
}
