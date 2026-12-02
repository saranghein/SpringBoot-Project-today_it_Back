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
import com.todayit.place.raw.service.ExternalPlaceRawQueryService;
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
  private final ExternalPlaceRawQueryService rawQuery;
  private final JsonMapper json;

  PlaceCollectionBatchService(
      Job job,
      JobRepository jobs,
      JobOperator operator,
      TourApiRawCollectionService collection,
      ExternalPlaceRawQueryService rawQuery,
      JsonMapper json) {
    this.job = job;
    this.jobs = jobs;
    this.operator = operator;
    this.collection = collection;
    this.rawQuery = rawQuery;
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
   * 미완료 증분 작업의 기존 날짜 범위로 재개하거나 범위별 날짜를 고정해 새 작업을 시작한다. 호출자가 장소 작업 잠금을 보유한다.
   *
   * @param scopes 정기 수집 범위
   * @param collectionSize 목록 페이지와 상세 조회 묶음 크기, 1~10
   * @param ingestionSize 적재 묶음 크기, 1~10
   * @param firstDate 기준점이 없는 수집 범위에 적용할 첫 증분 수집 시작일
   * @param through 새 작업의 마지막 수정일, 포함
   * @param overlapDays 마지막 수집 완료일을 포함해 다시 읽을 일수, 1 이상
   * @return 수집·적재 결과와 실패 분류
   * @throws IllegalStateException 배치 실행을 시작하거나 재개할 수 없을 때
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
                rawQuery
                    .findCollectedThrough(TOUR_API, scopes.get(index))
                    .map(date -> date.minusDays(overlapDays - 1L))
                    .orElse(firstDate);
            parameters.addString(FROM_PREFIX + index, from.toString());
          }
          return parameters;
        });
  }

  /**
   * 잠금을 보유한 호출에서 직전 실행을 재시작하거나 새로운 작업을 시작한다. 실행 중으로 남은 이력은 복구한 뒤 재시작한다.
   *
   * @param settings 이전 작업을 식별할 고정 수집 설정
   * @param newParameters 새 작업을 시작할 때만 계산할 파라미터 빌더
   * @return 수집·적재 집계와 배치 종료 상태에 따른 실패 분류
   * @throws IllegalStateException 이전 작업 상태가 불명확하거나 배치를 시작 또는 재개할 수 없을 때
   */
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

  /**
   * 배치 이력에서 설정이 일치하는 가장 최근 인스턴스의 마지막 실행을 찾는다. 증분 실행은 이전에 고정한 날짜 범위를 유지한다.
   *
   * @param settings 범위, 묶음 크기와 모드를 식별하는 고정 설정
   * @return 일치하는 마지막 실행, 이력이 없으면 null
   */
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

  /**
   * 재시작 여부를 비교하는 고정 설정을 구성한다. 범위 순서를 보존하고, 수집 전용 작업은 적재 크기를 생략한다.
   *
   * @param scopes 실행 순서가 확정된 수집 범위
   * @param collectionSize 목록 페이지와 상세 조회 묶음 크기
   * @param ingestionSize 적재 묶음 크기, 수집 전용이면 null
   * @return 배치 고정 설정을 담은 파라미터 빌더
   */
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

  /**
   * 이전 실행에서 커밋한 상세 결과와 배치 이력의 적재 집계를 합쳐 실행 결과를 구성한다. 상세 단계가 중단되면 중단을 일으킨 시도를 집계에 포함한다.
   *
   * @param execution 결과를 조회할 배치 실행
   * @return 해당 작업의 집계와 실행 상태에 따른 실패 분류
   */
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
