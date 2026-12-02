package com.todayit.place.ingestion.batch;

import com.todayit.place.client.external.PlaceSourceException;
import com.todayit.place.client.external.PlaceSourceException.Reason;
import com.todayit.place.ingestion.service.PlaceIngestionService;
import com.todayit.place.raw.service.TourApiRawCollectionService;
import com.todayit.place.raw.service.command.TourApiCollectionScope;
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

/** 전체 수집의 단계와 PostgreSQL 배치 이력을 구성한다. */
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

  @Bean
  Job placeCollectionJob(
      JobRepository jobs,
      PlatformTransactionManager transactions,
      TourApiRawCollectionService collection,
      ObjectProvider<PlaceIngestionService> ingestion,
      JsonMapper json) {
    Step list =
        step(
            "preparePlaceTargets",
            jobs,
            transactions,
            (contribution, context) -> {
              var stepExecution = contribution.getStepExecution();
              JobParameters parameters = stepExecution.getJobParameters();
              try {
                collection.prepareTargets(
                    stepExecution.getJobExecution().getJobInstanceId(),
                    parameters.getLong(COLLECTION_SIZE).intValue(),
                    scopes(parameters));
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
              var execution = contribution.getStepExecution();
              var result =
                  collection.collectPending(
                      execution.getJobExecution().getJobInstanceId(),
                      execution.getJobParameters().getLong(COLLECTION_SIZE).intValue());
              if (result.stoppedEarly()) {
                execution.setTerminateOnly();
              }
              return RepeatStatus.FINISHED;
            });
    Step load =
        step(
            INGEST_STEP,
            jobs,
            transactions,
            (contribution, context) -> {
              var execution = contribution.getStepExecution();
              Long size = execution.getJobParameters().getLong(INGESTION_SIZE);
              if (size != null) {
                var result = ingestion.getObject().ingestAllTourApi(size.intValue());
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
      JsonMapper json) {
    return new PlaceCollectionBatchService(placeCollectionJob, jobs, operator, collection, json);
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
