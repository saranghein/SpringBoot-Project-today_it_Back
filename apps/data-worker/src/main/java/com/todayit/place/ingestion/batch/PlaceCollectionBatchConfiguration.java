package com.todayit.place.ingestion.batch;

import com.todayit.place.client.external.PlaceSourceException;
import com.todayit.place.client.external.PlaceSourceException.Reason;
import com.todayit.place.ingestion.service.PlaceIngestionService;
import com.todayit.place.ingestion.service.model.PlaceIngestionResult;
import com.todayit.place.raw.repository.PlaceCollectionCheckpointRepository;
import com.todayit.place.raw.service.ExternalPlaceRawCommandService;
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
      PlaceCollectionCheckpointRepository checkpoints,
      JsonMapper json) {
    return new PlaceCollectionBatchService(
        placeCollectionJob, jobs, operator, collection, checkpoints, json);
  }

  private boolean isIncremental(JobParameters parameters) {
    return parameters.getString(INCREMENTAL) != null;
  }

  private List<LocalDate> fromDates(JobParameters parameters) {
    return IntStream.range(0, parameters.getLong(SCOPE_COUNT).intValue())
        .mapToObj(index -> LocalDate.parse(parameters.getString(FROM_PREFIX + index)))
        .toList();
  }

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

  private Step step(
      String name, JobRepository jobs, PlatformTransactionManager transactions, Tasklet tasklet) {
    // 외부 호출은 트랜잭션 밖에서 수행하고 각 저장 서비스가 커밋 경계를 관리한다.
    return new StepBuilder(name, jobs)
        .tasklet(tasklet, transactions)
        .transactionAttribute(
            new DefaultTransactionAttribute(TransactionDefinition.PROPAGATION_NOT_SUPPORTED))
        .build();
  }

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
