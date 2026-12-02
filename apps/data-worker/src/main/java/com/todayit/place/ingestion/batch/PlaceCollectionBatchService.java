package com.todayit.place.ingestion.batch;

import static com.todayit.place.ingestion.batch.PlaceCollectionBatchConfiguration.COLLECTION_SIZE;
import static com.todayit.place.ingestion.batch.PlaceCollectionBatchConfiguration.DETAIL_STEP;
import static com.todayit.place.ingestion.batch.PlaceCollectionBatchConfiguration.FROM_PREFIX;
import static com.todayit.place.ingestion.batch.PlaceCollectionBatchConfiguration.INCREMENTAL;
import static com.todayit.place.ingestion.batch.PlaceCollectionBatchConfiguration.INGESTION_RESULT;
import static com.todayit.place.ingestion.batch.PlaceCollectionBatchConfiguration.INGESTION_SIZE;
import static com.todayit.place.ingestion.batch.PlaceCollectionBatchConfiguration.INGEST_STEP;
import static com.todayit.place.ingestion.batch.PlaceCollectionBatchConfiguration.SCOPE_COUNT;
import static com.todayit.place.ingestion.batch.PlaceCollectionBatchConfiguration.SCOPE_PREFIX;
import static com.todayit.place.ingestion.batch.PlaceCollectionBatchConfiguration.THROUGH;
import static com.todayit.place.ingestion.batch.PlaceCollectionBatchConfiguration.TOUR_API;

import com.todayit.place.ingestion.service.model.PlaceIngestionResult;
import com.todayit.place.raw.repository.PlaceCollectionCheckpointRepository;
import com.todayit.place.raw.service.TourApiRawCollectionService;
import com.todayit.place.raw.service.command.TourApiCollectionScope;
import com.todayit.place.raw.service.model.RawCollectionResult;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobExecutionException;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import tools.jackson.databind.json.JsonMapper;

/** 공유 작업 잠금 안에서 같은 설정의 배치 작업을 재개하거나 새 작업을 시작한다. */
public class PlaceCollectionBatchService {

  private static final int HISTORY_PAGE_SIZE = 20;
  private final Job job;
  private final JobRepository jobs;
  private final JobOperator operator;
  private final TourApiRawCollectionService collection;
  private final PlaceCollectionCheckpointRepository checkpoints;
  private final JsonMapper json;

  PlaceCollectionBatchService(
      Job job,
      JobRepository jobs,
      JobOperator operator,
      TourApiRawCollectionService collection,
      PlaceCollectionCheckpointRepository checkpoints,
      JsonMapper json) {
    this.job = job;
    this.jobs = jobs;
    this.operator = operator;
    this.collection = collection;
    this.checkpoints = checkpoints;
    this.json = json;
  }

  /**
   * 같은 범위·묶음 크기·적재 설정의 최근 작업이 미완료면 같은 인스턴스를 재개한다. 호출자가 장소 작업 잠금을 보유한다.
   *
   * @param scopes 순서가 확정된 수집 범위
   * @param collectionSize 목록 페이지와 상세 조회 묶음 크기
   * @param ingestionSize 적재 묶음 크기, 수집 전용은 null
   * @return 재시작 전 커밋을 포함한 수집 집계와 이번 적재 결과
   * @throws IllegalStateException 배치 실행을 시작하거나 재개할 수 없을 때
   */
  public Result run(
      List<TourApiCollectionScope> scopes, int collectionSize, Integer ingestionSize) {
    JobParameters settings = settings(scopes, collectionSize, ingestionSize).toJobParameters();
    return run(settings, () -> new JobParametersBuilder(settings));
  }

  /**
   * 미완료 증분 작업을 먼저 재개하거나 범위별 날짜를 고정해 새 작업을 시작한다.
   *
   * @param scopes 정기 수집 범위
   * @param collectionSize 목록 페이지와 상세 묶음 크기
   * @param ingestionSize 적재 묶음 크기
   * @param firstDate 초기 전체 수집을 시작한 날짜
   * @param through 이번 작업의 마지막 수정일
   * @param overlapDays 이미 완료한 날짜를 다시 읽을 일수
   * @return 수집·적재 결과와 실패 분류
   */
  public Result runIncremental(
      List<TourApiCollectionScope> scopes,
      int collectionSize,
      int ingestionSize,
      LocalDate firstDate,
      LocalDate through,
      int overlapDays) {
    JobParameters settings =
        settings(scopes, collectionSize, ingestionSize)
            .addString(INCREMENTAL, "true")
            .toJobParameters();
    return run(
        settings,
        () -> {
          JobParametersBuilder parameters =
              new JobParametersBuilder(settings).addString(THROUGH, through.toString());
          for (int index = 0; index < scopes.size(); index++) {
            LocalDate from =
                checkpoints
                    .findCollectedThrough(TOUR_API, scopes.get(index))
                    .map(date -> date.minusDays(overlapDays - 1L))
                    .orElse(firstDate);
            parameters.addString(FROM_PREFIX + index, from.toString());
          }
          return parameters;
        });
  }

  private Result run(JobParameters settings, Supplier<JobParametersBuilder> newParameters) {
    JobExecution previous = latestMatchingExecution(settings);
    try {
      if (previous != null
          && (previous.getStatus() == BatchStatus.STOPPED
              || previous.getStatus() == BatchStatus.FAILED)) {
        return result(operator.restart(previous));
      }
      if (previous != null && previous.isRunning()) {
        return result(operator.restart(operator.recover(previous)));
      }
      if (previous != null && previous.getStatus() == BatchStatus.UNKNOWN) {
        throw new IllegalStateException("이전 장소 수집 배치의 실행 상태를 확인해야 합니다.");
      }
      return result(
          operator.start(
              job,
              newParameters
                  .get()
                  .addString("runId", UUID.randomUUID().toString())
                  .toJobParameters()));
    } catch (JobExecutionException exception) {
      throw new IllegalStateException("장소 수집 배치를 실행할 수 없습니다.", exception);
    }
  }

  private JobExecution latestMatchingExecution(JobParameters settings) {
    for (int offset = 0; ; offset += HISTORY_PAGE_SIZE) {
      List<JobInstance> instances = jobs.getJobInstances(job.getName(), offset, HISTORY_PAGE_SIZE);
      for (JobInstance instance : instances) {
        JobExecution execution = jobs.getLastJobExecution(instance);
        if (execution != null
            && execution.getJobParameters().parameters().containsAll(settings.parameters())
            && (settings.getString(INCREMENTAL) != null
                || execution.getJobParameters().parameters().size()
                    == settings.parameters().size() + 1)) {
          return execution;
        }
      }
      if (instances.size() < HISTORY_PAGE_SIZE) {
        return null;
      }
    }
  }

  private JobParametersBuilder settings(
      List<TourApiCollectionScope> scopes, int collectionSize, Integer ingestionSize) {
    JobParametersBuilder parameters =
        new JobParametersBuilder()
            .addLong(COLLECTION_SIZE, (long) collectionSize)
            .addLong(SCOPE_COUNT, (long) scopes.size());
    if (ingestionSize != null) {
      parameters.addLong(INGESTION_SIZE, ingestionSize.longValue());
    }
    for (int index = 0; index < scopes.size(); index++) {
      TourApiCollectionScope scope = scopes.get(index);
      parameters.addString(
          SCOPE_PREFIX + index,
          String.join(":", scope.sidoCode(), scope.sigunguCode(), scope.contentTypeId()));
    }
    return parameters;
  }

  private Result result(JobExecution execution) {
    JobInstance instance = execution.getJobInstance();
    StepExecution detail = jobs.getLastStepExecution(instance, DETAIL_STEP);
    StepExecution load = jobs.getLastStepExecution(instance, INGEST_STEP);
    RawCollectionResult collected =
        detail == null ? null : collection.summarizeTargets(instance.getId());
    if (detail != null && detail.getStatus() == BatchStatus.STOPPED) {
      collected =
          new RawCollectionResult(
              collected.attempted() + 1, collected.succeeded(), collected.failed() + 1, true);
    }
    PlaceIngestionResult ingested = null;
    if (load != null && load.getExecutionContext().containsKey(INGESTION_RESULT)) {
      ingested =
          json.readValue(
              load.getExecutionContext().getString(INGESTION_RESULT), PlaceIngestionResult.class);
    }
    String error = null;
    if (execution.getStatus() == BatchStatus.FAILED
        && execution.getJobParameters().getString(INCREMENTAL) != null
        && detail != null
        && detail.getStatus() == BatchStatus.FAILED
        && collected.failed() > 0) {
      error = "PARTIAL_FAILURE";
    } else if (execution.getStatus() != BatchStatus.COMPLETED) {
      error =
          load != null
              ? "INGESTION_ERROR"
              : (execution.getStatus() == BatchStatus.STOPPED
                  ? "COLLECTION_STOPPED"
                  : "COLLECTION_ERROR");
    } else if ((collected != null && collected.failed() > 0)
        || (ingested != null && ingested.failed() > 0)) {
      error = "PARTIAL_FAILURE";
    }
    return new Result(collected, ingested, error);
  }

  /**
   * 기존 수동 종료 상태와 정기 실행 이력에 전달할 배치 집계다.
   *
   * @param collection 상세 수집 집계, 상세 단계에 도달하지 못했으면 null
   * @param ingestion 적재 집계, 적재하지 않았거나 중단됐으면 null
   * @param errorCode 실패 분류, 정상 완료면 null
   */
  public record Result(
      RawCollectionResult collection, PlaceIngestionResult ingestion, String errorCode) {}
}
