package com.todayit.place.raw.config;

import com.todayit.place.ingestion.service.PlaceJobLock;
import com.todayit.place.raw.service.RedtableRawCollectionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 명시적으로 활성화했을 때 레드테이블 원본 수집을 한 번 실행한다. */
@Component
@ConditionalOnProperty(name = "todayit.place.redtable.collection.enabled", havingValue = "true")
public class RedtableRawCollectionRunner implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(RedtableRawCollectionRunner.class);
  private final RedtableRawCollectionService collection;
  private final PlaceJobLock lock;

  /**
   * @param collection 레드테이블 목록 수집
   * @param lock 수동·정기 장소 작업의 공용 잠금
   * @param tourApiCollectionEnabled TourAPI 수동 수집 여부
   * @param upsertEnabled 수동 적재 실행 여부
   * @param scheduleEnabled 장소 스케줄러 활성 여부
   * @throws IllegalArgumentException 같은 프로세스의 장소 작업 실행 설정이 겹칠 때
   */
  public RedtableRawCollectionRunner(
      RedtableRawCollectionService collection,
      PlaceJobLock lock,
      @Value("${todayit.place.collection.enabled:false}") boolean tourApiCollectionEnabled,
      @Value("${todayit.place.upsert.run-enabled:false}") boolean upsertEnabled,
      @Value("${todayit.place.schedule.enabled:false}") boolean scheduleEnabled) {
    if (tourApiCollectionEnabled || upsertEnabled || scheduleEnabled) {
      throw new IllegalArgumentException("레드테이블 수집은 다른 장소 작업과 함께 시작할 수 없습니다.");
    }
    this.collection = collection;
    this.lock = lock;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!lock.runIfAvailable(
        () -> LOG.info("PLACE_RAW_COLLECTION 공급원=REDTABLE 성공={}", collection.collect()))) {
      LOG.info("PLACE_JOB_SKIPPED 레드테이블 수집 중복 생략");
    }
  }
}
