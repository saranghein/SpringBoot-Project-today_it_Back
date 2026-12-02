package com.todayit.place.ingestion.batch;

import com.todayit.place.client.external.PlaceSourceException;
import com.todayit.place.client.external.PlaceSourceException.Reason;
import com.todayit.place.ingestion.service.PlaceIngestionService;
import com.todayit.place.ingestion.service.model.PlaceIngestionResult;
import com.todayit.place.raw.service.ExternalPlaceRawCommandService;
import com.todayit.place.raw.service.ExternalPlaceRawQueryService;
import com.todayit.place.raw.service.TourApiRawCollectionService;
import com.todayit.place.raw.service.command.TourApiCollectionScope;
import com.todayit.place.raw.service.model.RawCollectionResult;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;
import org.springframework.batch.core.configuration.annotation.EnableBatchProcessing;
import org.springframework.batch.core.configuration.annotation.EnableJdbcJobRepository;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.DefaultTransactionAttribute;
import tools.jackson.databind.json.JsonMapper;

/** 전체·증분 수집의 공통 단계와 PostgreSQL 배치 이력을 구성한다. */
@Configuration(proxyBeanMethods = false)
@EnableBatchProcessing
@EnableJdbcJobRepository
@ConditionalOnExpression(
    "${todayit.place.schedule.enabled:false} or (${todayit.place.collection.enabled:false} and 'FULL'.equalsIgnoreCase('${todayit.place.collection.mode:SAMPLE}'))")
class PlaceCollectionBatchConfiguration {

  static final String DETAIL_STEP = "collectPlaceDetails";
  static final String INGEST_STEP = "ingestCollectedPlaces";
  static final String COLLECTION_SIZE = "collectionSize";
  static final String INGESTION_SIZE = "ingestionSize";
  static final String SCOPE_COUNT = "scopeCount";
  static final String SCOPE_PREFIX = "scope.";
  static final String INGESTION_RESULT = "ingestionResult";
  static final String INCREMENTAL = "incremental";
  static final String THROUGH = "through";
  static final String FROM_PREFIX = "from.";
  static final String TOUR_API = "TOUR_API";

  @Bean
  Job placeCollectionJob(
      JobRepository jobs,
      PlatformTransactionManager transactions,
      TourApiRawCollectionService collection,
      ExternalPlaceRawCommandService rawCommand,
      ObjectProvider<PlaceIngestionService> ingestion,
      JsonMapper json) {
    Step list =
        step(
            "preparePlaceTargets",
            jobs,
            transactions,
            (contribution, context) -> {
              StepExecution stepExecution = contribution.getStepExecution();
              JobParameters parameters = stepExecution.getJobParameters();
              long instanceId = stepExecution.getJobExecution().getJobInstanceId();
              int size = parameters.getLong(COLLECTION_SIZE).intValue();
              try {
                if (isIncremental(parameters)) {
                  collection.prepareIncrementalTargets(
                      instanceId,
                      size,
                      scopes(parameters),
                      fromDates(parameters),
                      LocalDate.parse(parameters.getString(THROUGH)));
                } else {
                  collection.prepareTargets(instanceId, size, scopes(parameters));
                }
              } catch (PlaceSourceException exception) {
                if (exception.getReason() != Reason.BUDGET_EXHAUSTED) {
                  throw exception;
                }
                stepExecution.setTerminateOnly();
              }
              return RepeatStatus.FINISHED;
            });
    Step details =
        step(
            DETAIL_STEP,
            jobs,
            transactions,
            (contribution, context) -> {
              StepExecution execution = contribution.getStepExecution();
              JobParameters parameters = execution.getJobParameters();
              long instanceId = execution.getJobExecution().getJobInstanceId();
              boolean incremental = isIncremental(parameters);
              if (incremental) {
                collection.restoreIncrementalTargets(instanceId);
              }
              RawCollectionResult result =
                  collection.collectPending(
                      instanceId, parameters.getLong(COLLECTION_SIZE).intValue());
              if (result.stoppedEarly()) {
                execution.setTerminateOnly();
              } else if (incremental) {
                if (collection.summarizeTargets(instanceId).failed() > 0) {
                  throw new IllegalStateException("증분 상세 수집에 실패한 대상이 남아 있습니다.");
                }
                advanceCheckpoints(rawCommand, parameters);
              }
              return RepeatStatus.FINISHED;
            });
    Step load =
        step(
            INGEST_STEP,
            jobs,
            transactions,
            (contribution, context) -> {
              StepExecution execution = contribution.getStepExecution();
              Long size = execution.getJobParameters().getLong(INGESTION_SIZE);
              if (size != null) {
                PlaceIngestionService service = ingestion.getObject();
                PlaceIngestionResult result =
                    isIncremental(execution.getJobParameters())
                        ? service.ingestChangedTourApi(size.intValue())
                        : service.ingestAllTourApi(size.intValue());
                execution
                    .getExecutionContext()
                    .putString(INGESTION_RESULT, json.writeValueAsString(result));
              }
              return RepeatStatus.FINISHED;
            });
    return new JobBuilder("placeCollection", jobs).start(list).next(details).next(load).build();
  }

  @Bean
  PlaceCollectionBatchService placeCollectionBatchService(
      Job placeCollectionJob,
      JobRepository jobs,
      JobOperator operator,
      TourApiRawCollectionService collection,
      ExternalPlaceRawQueryService rawQuery,
      JsonMapper json) {
    return new PlaceCollectionBatchService(
        placeCollectionJob, jobs, operator, collection, rawQuery, json);
  }

  /**
   * 배치에 증분 모드 표지가 기록됐는지 확인한다.
   *
   * @param parameters 저장된 배치 작업 파라미터
   * @return 증분 모드 표지가 있으면 true
   */
  private boolean isIncremental(JobParameters parameters) {
    return parameters.getString(INCREMENTAL) != null;
  }

  /**
   * 작업 접수 때 고정한 시작일을 수집 범위와 같은 순서로 복원한다.
   *
   * @param parameters 범위별 시작일을 포함한 증분 배치 파라미터
   * @return 수집 범위별 시작일 목록
   */
  private List<LocalDate> fromDates(JobParameters parameters) {
    return IntStream.range(0, parameters.getLong(SCOPE_COUNT).intValue())
        .mapToObj(index -> LocalDate.parse(parameters.getString(FROM_PREFIX + index)))
        .toList();
  }

  /**
   * 상세 수집을 완료한 뒤, 이번 실행에서 날짜 범위가 유효했던 수집 범위만 기준점을 갱신한다.
   *
   * @param rawCommand 수집 기준점을 저장할 원본 서비스
   * @param parameters 범위별 시작일과 공통 종료일을 기록한 증분 배치 파라미터
   */
  private void advanceCheckpoints(
      ExternalPlaceRawCommandService rawCommand, JobParameters parameters) {
    LocalDate through = LocalDate.parse(parameters.getString(THROUGH));
    List<TourApiCollectionScope> scopes = scopes(parameters);
    List<LocalDate> fromDates = fromDates(parameters);
    List<TourApiCollectionScope> completed =
        IntStream.range(0, scopes.size())
            .filter(index -> !fromDates.get(index).isAfter(through))
            .mapToObj(scopes::get)
            .toList();
    rawCommand.advanceCheckpoints(TOUR_API, completed, through);
  }

  /**
   * 외부 호출을 트랜잭션 밖에서 수행하도록 단계를 구성하고 각 저장 서비스가 커밋 경계를 관리하게 한다.
   *
   * @param name 배치 이력에 기록할 단계 이름
   * @param jobs 배치 메타데이터 저장소
   * @param transactions 단계의 트랜잭션 전파를 적용할 관리자
   * @param tasklet 이 단계에서 실행할 작업
   * @return 외부 호출을 포함할 수 있는 배치 단계
   */
  private Step step(
      String name, JobRepository jobs, PlatformTransactionManager transactions, Tasklet tasklet) {
    // 외부 호출은 트랜잭션 밖에서 수행하고 각 저장 서비스가 커밋 경계를 관리한다.
    return new StepBuilder(name, jobs)
        .tasklet(tasklet, transactions)
        .transactionAttribute(
            new DefaultTransactionAttribute(TransactionDefinition.PROPAGATION_NOT_SUPPORTED))
        .build();
  }

  /**
   * 배치 파라미터에서 수집 범위와 순서를 복원한다. 빈 시군구 코드는 시도 전체 범위로 유지한다.
   *
   * @param parameters 인덱스별 수집 범위를 저장한 배치 파라미터
   * @return 작업 접수 때 지정한 순서의 수집 범위
   */
  private List<TourApiCollectionScope> scopes(JobParameters parameters) {
    return IntStream.range(0, parameters.getLong(SCOPE_COUNT).intValue())
        .mapToObj(
            index -> {
              String[] fields = parameters.getString(SCOPE_PREFIX + index).split(":", -1);
              return new TourApiCollectionScope(fields[0], fields[1], fields[2]);
            })
        .toList();
  }
}
