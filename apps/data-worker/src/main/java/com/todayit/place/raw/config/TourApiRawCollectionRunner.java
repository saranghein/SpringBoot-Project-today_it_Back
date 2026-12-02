package com.todayit.place.raw.config;

import com.todayit.place.ingestion.batch.PlaceCollectionBatchService;
import com.todayit.place.ingestion.service.PlaceJobLock;
import com.todayit.place.raw.config.RawCollectionProperties.Mode;
import com.todayit.place.raw.service.PlaceNormalizationQueryService;
import com.todayit.place.raw.service.TourApiCollectionPlanService;
import com.todayit.place.raw.service.TourApiRawCollectionService;
import com.todayit.place.raw.service.model.RawCollectionResult;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/** 명시적 실행 플래그로만 수집하며 실패가 있으면 프로세스 실행을 실패 처리합니다. */
@Component
@EnableConfigurationProperties(RawCollectionProperties.class)
@ConditionalOnProperty(name = "todayit.place.collection.enabled", havingValue = "true")
public class TourApiRawCollectionRunner implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(TourApiRawCollectionRunner.class);
  private final TourApiRawCollectionService collectionService;
  private final RawCollectionProperties properties;
  private final PlaceNormalizationQueryService normalizationQueryService;
  private final TourApiCollectionPlanService planService;
  private final PlaceJobLock lock;
  private final Optional<PlaceCollectionBatchService> batch;

  /**
   * @param collectionService 실패 원본 재수집 서비스
   * @param properties 수동 실행 설정
   * @param normalizationQueryService 저장 없는 정제 미리보기
   * @param planService 여러 수집 범위의 순차 실행 서비스
   * @param lock 수동·정기 변경 작업이 공유하는 DB 잠금
   * @param batch FULL 모드에서 사용하는 배치 실행 서비스
   */
  public TourApiRawCollectionRunner(
      TourApiRawCollectionService collectionService,
      RawCollectionProperties properties,
      PlaceNormalizationQueryService normalizationQueryService,
      TourApiCollectionPlanService planService,
      PlaceJobLock lock,
      Optional<PlaceCollectionBatchService> batch) {
    this.collectionService = collectionService;
    this.properties = properties;
    this.normalizationQueryService = normalizationQueryService;
    this.planService = planService;
    this.lock = lock;
    this.batch = batch;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (properties.mode() == Mode.NORMALIZE) {
      normalizationQueryService.previewTourApi(properties.limit());
      return;
    }
    if (!lock.runIfAvailable(this::collect)) {
      LOG.info("PLACE_JOB_SKIPPED 수동 수집 중복 생략 모드={}", properties.mode());
    }
  }

  /**
   * 장소 작업 잠금을 보유한 상태에서 수동 수집을 실행한다. 미리보기는 호출자가 별도로 처리한다.
   *
   * @throws IllegalStateException 수집에 실패하거나 중단됐거나 표본이 비어 있을 때
   */
  private void collect() {
    if (properties.mode() == Mode.FULL) {
      var result =
          batch.orElseThrow().run(planService.findScopes(properties), properties.limit(), null);
      if (result.errorCode() != null) {
        throw new IllegalStateException("장소 원본 배치 수집 미완료: " + result.errorCode());
      }
      return;
    }
    RawCollectionResult result =
        switch (properties.mode()) {
          case SAMPLE ->
              planService.collect(planService.findScopes(properties), properties.limit(), false);
          case RETRY_FAILED -> collectionService.retryFailed(properties.limit());
          case FULL, NORMALIZE -> throw new IllegalStateException("이 모드에는 별도의 수집 경로를 사용해야 합니다.");
        };
    if ((properties.mode() == Mode.SAMPLE && result.attempted() == 0)
        || result.failed() > 0
        || result.stoppedEarly()) {
      throw new IllegalStateException(
          "장소 원본 수집 미완료: succeeded=" + result.succeeded() + ", failed=" + result.failed());
    }
  }
}
