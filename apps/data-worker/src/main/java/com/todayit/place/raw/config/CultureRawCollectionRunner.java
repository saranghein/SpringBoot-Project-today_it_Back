package com.todayit.place.raw.config;

import com.todayit.place.ingestion.service.PlaceJobLock;
import com.todayit.place.raw.service.CultureRawCollectionService;
import com.todayit.place.raw.service.model.RawCollectionResult;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 활성화한 시설 유형의 원본 수집을 한 번 실행한다. */
@Component
@ConditionalOnProperty(name = "todayit.place.culture.collection.enabled", havingValue = "true")
public class CultureRawCollectionRunner implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(CultureRawCollectionRunner.class);
  private final CultureRawCollectionService collection;
  private final PlaceJobLock lock;
  private final List<String> facilities;

  /**
   * @param collection 문화시설 목록·상세 수집
   * @param lock 수동·정기 장소 작업 공용 잠금
   * @param facilities 조회할 시설 유형 목록
   * @param tourApiCollection TourAPI 수동 수집 여부
   * @param redtableCollection 레드테이블 수동 수집 여부
   * @param upsert 수동 적재 실행 여부
   * @param schedule 정기 실행 여부
   * @throws IllegalArgumentException 같은 프로세스의 장소 작업 실행 설정이 겹칠 때
   */
  public CultureRawCollectionRunner(
      CultureRawCollectionService collection,
      PlaceJobLock lock,
      @Value(CultureRawCollectionService.FACILITIES_PROPERTY) List<String> facilities,
      @Value("${todayit.place.collection.enabled:false}") boolean tourApiCollection,
      @Value("${todayit.place.redtable.collection.enabled:false}") boolean redtableCollection,
      @Value("${todayit.place.upsert.run-enabled:false}") boolean upsert,
      @Value("${todayit.place.schedule.enabled:false}") boolean schedule) {
    if (tourApiCollection || redtableCollection || upsert || schedule) {
      throw new IllegalArgumentException("문화시설 수집은 다른 장소 작업과 함께 시작할 수 없습니다.");
    }
    this.collection = collection;
    this.lock = lock;
    this.facilities = List.copyOf(facilities);
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!lock.runIfAvailable(this::collect)) {
      LOG.info("PLACE_JOB_SKIPPED 문화시설 수집 중복 생략");
    }
  }

  private void collect() {
    RawCollectionResult result = collection.collect(facilities);
    LOG.info(
        "PLACE_RAW_COLLECTION 공급원=CULTURE 성공={} 실패={} 조기중단={}",
        result.succeeded(),
        result.failed(),
        result.stoppedEarly());
    if (result.stoppedEarly() || result.failed() > 0) {
      throw new IllegalStateException("문화시설 상세 수집 일부 실패");
    }
  }
}
