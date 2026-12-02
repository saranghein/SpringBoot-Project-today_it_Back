package com.todayit.place.ingestion.service;

import com.todayit.place.ingestion.batch.PlaceCollectionBatchService;
import com.todayit.place.ingestion.batch.PlaceCollectionBatchService.Result;
import com.todayit.place.ingestion.config.PlaceScheduleProperties;
import com.todayit.place.ingestion.config.PlaceUpsertProperties;
import com.todayit.place.ingestion.service.model.PlaceIngestionResult;
import com.todayit.place.raw.config.RawCollectionProperties;
import com.todayit.place.raw.service.TourApiCollectionPlanService;
import com.todayit.place.raw.service.command.TourApiCollectionScope;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 정기 수집·적재와 저장 실패 재처리를 한 실행 흐름으로 조정합니다. */
@Service
@ConditionalOnProperty(name = "todayit.place.schedule.enabled", havingValue = "true")
public class PlaceScheduledJobService {

  private static final Logger LOG = LoggerFactory.getLogger(PlaceScheduledJobService.class);
  private final PlaceJobLock lock;
  private final PlaceJobHistoryService history;
  private final TourApiCollectionPlanService collection;
  private final PlaceIngestionService ingestion;
  private final PlaceCollectionBatchService batch;
  private final RawCollectionProperties collectionProperties;
  private final PlaceUpsertProperties upsertProperties;
  private final PlaceScheduleProperties schedule;

  /** 정기 실행할 작업의 종류입니다. 두 작업은 같은 세션 잠금을 공유합니다. */
  public enum JobType {
    COLLECT_AND_INGEST,
    RETRY_FAILED
  }

  /**
   * @param lock 정기 실행 잠금
   * @param history 실행 이력
   * @param collection 목록 순차 수집
   * @param ingestion 장소 적재
   * @param batch 재개 가능한 수집·적재 작업
   * @param collectionProperties 수집 대상과 페이지 크기
   * @param upsertProperties 적재 묶음 크기
   * @param schedule 증분 시작일과 실행 시간대
   */
  public PlaceScheduledJobService(
      PlaceJobLock lock,
      PlaceJobHistoryService history,
      TourApiCollectionPlanService collection,
      PlaceIngestionService ingestion,
      PlaceCollectionBatchService batch,
      RawCollectionProperties collectionProperties,
      PlaceUpsertProperties upsertProperties,
      PlaceScheduleProperties schedule) {
    this.lock = lock;
    this.history = history;
    this.collection = collection;
    this.ingestion = ingestion;
    this.batch = batch;
    this.collectionProperties = collectionProperties;
    this.upsertProperties = upsertProperties;
    this.schedule = schedule;
  }

  /**
   * 잠금을 획득한 작업만 실행합니다. 이미 다른 정기 작업이 실행 중이면 이력을 만들지 않고 건너뜁니다.
   *
   * @param type 실행할 작업
   * @return 실제로 실행했는지 여부
   */
  @Transactional(propagation = Propagation.NEVER)
  public boolean execute(JobType type) {
    boolean ran = lock.runIfAvailable(() -> runJob(type));
    if (!ran) {
      LOG.info("PLACE_JOB_SKIPPED 정기 작업 중복 생략 작업={}", type);
    }
    return ran;
  }

  /**
   * 수집과 적재를 실행하고 반환된 결과와 실패를 이력에 기록한다.
   *
   * @param type 잠금을 획득한 작업
   */
  private void runJob(JobType type) {
    long id = history.start(type.name());
    PlaceIngestionResult ingested = null;
    String errorCode = null;
    String stage = type == JobType.COLLECT_AND_INGEST ? "COLLECTION_ERROR" : "INGESTION_ERROR";
    try {
      if (type == JobType.COLLECT_AND_INGEST) {
        List<TourApiCollectionScope> scopes = collection.findScopes(collectionProperties);
        Result result =
            schedule.incrementalStartDate() == null
                ? batch.run(scopes, collectionProperties.limit(), upsertProperties.limit())
                : batch.runIncremental(
                    scopes,
                    collectionProperties.limit(),
                    upsertProperties.limit(),
                    schedule.incrementalStartDate(),
                    LocalDate.now(ZoneId.of(schedule.zone())).minusDays(1),
                    schedule.incrementalOverlapDays());
        ingested = result.ingestion();
        errorCode = result.errorCode();
        stage = "HISTORY_ERROR";
        if (result.collection() != null) {
          history.collected(id, result.collection());
        }
      } else {
        ingested = ingestion.retryFailedTourApi(upsertProperties.limit());
        if (ingested.failed() > 0) {
          errorCode = "PARTIAL_FAILURE";
        }
      }
    } catch (RuntimeException exception) {
      errorCode = stage;
      LOG.warn(
          "PLACE_JOB_FAILED 정기 작업 실패 실행번호={} 작업={} 단계={} 오류유형={}",
          id,
          type,
          stage,
          exception.getClass().getSimpleName());
    }
    String status = errorCode == null ? "SUCCESS" : "FAILED";
    history.finish(id, status, errorCode, ingested);
    LOG.info("PLACE_JOB_RESULT 정기 작업 완료 실행번호={} 작업={} 상태={} 오류={}", id, type, status, errorCode);
  }
}
