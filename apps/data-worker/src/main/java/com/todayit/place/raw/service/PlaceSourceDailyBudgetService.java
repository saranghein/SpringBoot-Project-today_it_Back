package com.todayit.place.raw.service;

import com.todayit.place.client.external.PlaceSourceException;
import com.todayit.place.client.external.PlaceSourceProperties;
import com.todayit.place.client.external.PlaceSourceRequestBudget;
import com.todayit.place.raw.repository.PlaceSourceDailyUsageRepository;
import com.todayit.place.service.model.PlaceProvider;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 레드테이블·문화시설의 요청 횟수를 공급원·발급키·현지 날짜별로 제한한다. */
@Service
public class PlaceSourceDailyBudgetService implements PlaceSourceRequestBudget {
  private final PlaceSourceDailyUsageRepository repository;
  private final Clock clock;
  private final Map<String, Budget> budgets;

  /**
   * @param repository 일일 사용량 저장소
   * @param clock 요청 시각
   * @param sources 공급원별 인증 설정
   * @param redtableLimit 레드테이블 일일 예산
   * @param redtableZone 레드테이블 집계 시간대
   * @param cultureLimit 문화시설 일일 예산
   * @param cultureZone 문화시설 집계 시간대
   */
  public PlaceSourceDailyBudgetService(
      PlaceSourceDailyUsageRepository repository,
      Clock clock,
      PlaceSourceProperties sources,
      @Value("${todayit.place.sources.redtable.budget.daily-limit:1000}") int redtableLimit,
      @Value("${todayit.place.sources.redtable.budget.zone:Asia/Seoul}") ZoneId redtableZone,
      @Value("${todayit.place.sources.culture.budget.daily-limit:1000}") int cultureLimit,
      @Value("${todayit.place.sources.culture.budget.zone:Asia/Seoul}") ZoneId cultureZone) {
    this.repository = repository;
    this.clock = clock;
    budgets =
        Map.of(
            PlaceProvider.REDTABLE.name(),
                new Budget(
                    TourApiDailyBudgetService.hash(sources.redtable().serviceKey()),
                    redtableLimit,
                    redtableZone),
            PlaceProvider.CULTURE.name(),
                new Budget(
                    TourApiDailyBudgetService.hash(sources.culture().serviceKey()),
                    cultureLimit,
                    cultureZone));
  }

  @Override
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void reserve(String provider) {
    Budget budget = budgets.get(provider);
    LocalDate date = LocalDate.ofInstant(clock.instant(), budget.zone());
    if (!repository.tryReserve(provider, budget.hash(), date, budget.limit())) {
      throw new PlaceSourceException(PlaceSourceException.Reason.BUDGET_EXHAUSTED);
    }
  }

  private record Budget(String hash, int limit, ZoneId zone) {
    private Budget {
      if (limit < 1) {
        throw new IllegalArgumentException("일일 호출 예산은 양수여야 합니다.");
      }
    }
  }
}
