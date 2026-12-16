package com.todayit.place.ingestion.service;

import com.todayit.place.client.external.PlaceSourceException;
import com.todayit.place.ingestion.batch.PlaceCollectionBatchService;
import com.todayit.place.ingestion.batch.PlaceCollectionBatchService.Result;
import com.todayit.place.ingestion.config.PlaceScheduleProperties;
import com.todayit.place.ingestion.config.PlaceUpsertProperties;
import com.todayit.place.ingestion.service.model.PlaceIngestionResult;
import com.todayit.place.raw.config.RawCollectionProperties;
import com.todayit.place.raw.service.CultureRawCollectionService;
import com.todayit.place.raw.service.RedtableRawCollectionService;
import com.todayit.place.raw.service.TourApiCollectionPlanService;
import com.todayit.place.raw.service.command.TourApiCollectionScope;
import com.todayit.place.raw.service.model.RawCollectionResult;
import com.todayit.place.service.model.PlaceProvider;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 공급원별 정기 수집·적재와 저장 실패 재처리를 조정한다. */
@Service
@ConditionalOnProperty(name = "todayit.place.schedule.enabled", havingValue = "true")
public class PlaceScheduledJobFacade {

  private static final Logger LOG = LoggerFactory.getLogger(PlaceScheduledJobFacade.class);
  private static final String COLLECTION_ERROR = "COLLECTION_ERROR";
  private static final String INGESTION_ERROR = "INGESTION_ERROR";
  private static final String HISTORY_ERROR = "HISTORY_ERROR";
  private static final String COLLECTION_STOPPED = "COLLECTION_STOPPED";
  private static final String PARTIAL_FAILURE = "PARTIAL_FAILURE";
  private static final String SUCCESS = "SUCCESS";
  private static final String FAILED = "FAILED";
  private final PlaceJobLock lock;
  private final PlaceJobHistoryService history;
  private final TourApiCollectionPlanService collection;
  private final PlaceIngestionService ingestion;
  private final PlaceCollectionBatchService batch;
  private final RawCollectionProperties collectionProperties;
  private final PlaceUpsertProperties upsertProperties;
  private final PlaceScheduleProperties schedule;
  private final boolean tourApiEnabled;
  private final Map<String, Supplier<RawCollectionResult>> collectors = new LinkedHashMap<>();

  /** 정기 실행할 작업의 종류다. 두 작업은 같은 세션 잠금을 공유한다. */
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
   * @param tourApiEnabled TourAPI 배치 활성 여부
   * @param redtable 활성화된 레드테이블 수집기
   * @param culture 활성화된 문화시설 수집기
   * @param facilities 문화시설 수집 유형
   */
  public PlaceScheduledJobFacade(
      PlaceJobLock lock,
      PlaceJobHistoryService history,
      TourApiCollectionPlanService collection,
      PlaceIngestionService ingestion,
      PlaceCollectionBatchService batch,
      RawCollectionProperties collectionProperties,
      PlaceUpsertProperties upsertProperties,
      PlaceScheduleProperties schedule,
      @Value("${todayit.place.sources.tourapi.enabled:false}") boolean tourApiEnabled,
      Optional<RedtableRawCollectionService> redtable,
      Optional<CultureRawCollectionService> culture,
      @Value(CultureRawCollectionService.FACILITIES_PROPERTY) List<String> facilities) {
    this.lock = lock;
    this.history = history;
    this.collection = collection;
    this.ingestion = ingestion;
    this.batch = batch;
    this.collectionProperties = collectionProperties;
    this.upsertProperties = upsertProperties;
    this.schedule = schedule;
    this.tourApiEnabled = tourApiEnabled;
    redtable.ifPresent(
        service ->
            collectors.put(
                PlaceProvider.REDTABLE.name(),
                () -> {
                  int count = service.collect();
                  return new RawCollectionResult(count, count, 0);
                }));
    culture.ifPresent(
        service -> collectors.put(PlaceProvider.CULTURE.name(), () -> service.collect(facilities)));
  }

  /**
   * 잠금을 획득한 작업만 실행한다. 이미 다른 정기 작업이 실행 중이면 이력을 만들지 않고 건너뛴다.
   *
   * @param type 실행할 작업
   * @return 실제로 실행했는지 여부
   */
  @Transactional(propagation = Propagation.NEVER)
  public boolean execute(JobType type) {
    boolean ran =
        lock.runIfAvailable(
            () -> {
              if (tourApiEnabled) {
                runJob(type, PlaceProvider.TOUR_API.name(), null);
              }
              collectors.forEach((provider, collector) -> runJob(type, provider, collector));
            });
    if (!ran) {
      LOG.info("PLACE_JOB_SKIPPED 정기 작업 중복 생략 작업={}", type);
    }
    return ran;
  }

  /**
   * 수집과 적재를 실행하고 반환된 결과와 실패를 이력에 기록한다.
   *
   * @param type 잠금을 획득한 작업
   * @param provider 실행할 공급원
   * @param collector 목록 전체를 수집하는 공급원 구현. TourAPI는 전용 배치를 사용한다.
   */
  private void runJob(JobType type, String provider, Supplier<RawCollectionResult> collector) {
    try {
      long id = history.start(type.name(), provider);
      process(id, type, provider, collector);
    } catch (RuntimeException exception) {
      LOG.error(
          "PLACE_JOB_BOUNDARY_FAILED 공급원={} 작업={} 오류유형={}",
          provider,
          type,
          exception.getClass().getSimpleName());
    }
  }

  private void process(
      long id, JobType type, String provider, Supplier<RawCollectionResult> collector) {
    PlaceIngestionResult ingested = null;
    String errorCode = null;
    String stage = type == JobType.COLLECT_AND_INGEST ? COLLECTION_ERROR : INGESTION_ERROR;
    try {
      if (type == JobType.RETRY_FAILED) {
        ingested = ingestion.retryFailed(provider, upsertProperties.limit());
      } else if (collector != null) {
        RawCollectionResult collected = collector.get();
        stage = HISTORY_ERROR;
        history.collected(id, collected);
        if (collected.stoppedEarly()) {
          errorCode = COLLECTION_STOPPED;
        } else {
          stage = INGESTION_ERROR;
          ingested = ingestion.ingestChanged(provider, upsertProperties.limit());
          if (collected.failed() > 0) {
            errorCode = PARTIAL_FAILURE;
          }
        }
      } else {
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
        stage = HISTORY_ERROR;
        if (result.collection() != null) {
          history.collected(id, result.collection());
        }
      }
      if (errorCode == null && ingested != null && ingested.failed() > 0) {
        errorCode = PARTIAL_FAILURE;
      }
    } catch (RuntimeException exception) {
      errorCode =
          exception instanceof PlaceSourceException sourceError
                  && collector != null
                  && switch (sourceError.getReason()) {
                    case BUDGET_EXHAUSTED, RATE_LIMIT, AUTHENTICATION -> true;
                    default -> false;
                  }
              ? COLLECTION_STOPPED
              : stage;
      LOG.warn(
          "PLACE_JOB_FAILED 정기 작업 실패 공급원={} 실행번호={} 작업={} 단계={} 오류유형={}",
          provider,
          id,
          type,
          stage,
          exception.getClass().getSimpleName());
    }
    String status = errorCode == null ? SUCCESS : FAILED;
    history.finish(id, status, errorCode, ingested);
    LOG.info(
        "PLACE_JOB_RESULT 정기 작업 완료 공급원={} 실행번호={} 작업={} 상태={} 오류={}",
        provider,
        id,
        type,
        status,
        errorCode);
  }
}
