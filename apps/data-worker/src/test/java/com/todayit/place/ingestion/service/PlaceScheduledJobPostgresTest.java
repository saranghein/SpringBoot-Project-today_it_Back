package com.todayit.place.ingestion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.todayit.dataworker.DataWorkerApplication;
import com.todayit.place.client.external.PlaceDataSource;
import com.todayit.place.client.external.PlaceDataSource.Component;
import com.todayit.place.client.external.PlaceDataSource.SourceComponent;
import com.todayit.place.client.external.PlaceDataSource.SourceComponentRequest;
import com.todayit.place.client.external.PlaceDataSource.SourceItem;
import com.todayit.place.client.external.PlaceDataSource.SourceKey;
import com.todayit.place.client.external.PlaceDataSource.SourcePage;
import com.todayit.place.client.external.PlaceDataSource.SourcePageRequest;
import com.todayit.place.client.external.PlaceDataSourceRegistry;
import com.todayit.place.client.external.PlaceSourceException;
import com.todayit.place.client.external.PlaceSourceException.Reason;
import com.todayit.place.client.external.tourapi.TourApiRequestBudget;
import com.todayit.place.ingestion.batch.PlaceCollectionBatchService;
import com.todayit.place.ingestion.batch.PlaceCollectionBatchService.Result;
import com.todayit.place.ingestion.service.PlaceScheduledJobFacade.JobType;
import com.todayit.place.ingestion.service.model.PlaceIngestionResult;
import com.todayit.place.raw.config.RawCollectionProperties;
import com.todayit.place.raw.config.TourApiRawCollectionRunner;
import com.todayit.place.raw.service.PlaceNormalizationQueryService;
import com.todayit.place.raw.service.TourApiCollectionPlanService;
import com.todayit.place.raw.service.TourApiRawCollectionService;
import com.todayit.place.raw.service.command.TourApiCollectionScope;
import com.todayit.place.raw.service.model.RawCollectionResult;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 실제 사용자 DB·공급원 없이 스케줄 구성·실행 이력·PostgreSQL 세션 잠금을 검증합니다. */
@Testcontainers
@SpringBootTest(
    classes = DataWorkerApplication.class,
    properties = {
      "spring.flyway.enabled=true",
      "spring.flyway.locations=classpath:place-service-migration",
      "spring.jpa.hibernate.ddl-auto=validate",
      "todayit.place.schedule.enabled=true",
      "todayit.place.schedule.collect-cron=0 0 0 1 1 *",
      "todayit.place.schedule.retry-cron=-",
      "todayit.place.collection.enabled=false",
      "todayit.place.upsert.enabled=true",
      "todayit.place.upsert.run-enabled=false",
      "todayit.place.sources.tourapi.enabled=true",
      "todayit.place.sources.redtable.enabled=false",
      "todayit.place.sources.culture.enabled=false",
      "todayit.place.sources.tourapi.service-key=budget-fixture",
      "todayit.place.sources.tourapi.budget.daily-limit=2",
      "todayit.place.sources.tourapi.budget.zone=Pacific/Honolulu"
    })
class PlaceScheduledJobPostgresTest {

  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

  @MockitoSpyBean private TourApiRawCollectionService collection;
  @MockitoBean private PlaceDataSourceRegistry sources;
  @MockitoBean private PlaceIngestionService ingestion;

  @MockitoBean(name = "tourApiBudgetClock", enforceOverride = true)
  private Clock budgetClock;

  @Autowired private PlaceScheduledJobFacade jobs;
  @Autowired private PlaceCollectionBatchService batch;
  @Autowired private TourApiRequestBudget budget;
  @Autowired private TourApiCollectionPlanService plan;
  @Autowired private PlaceNormalizationQueryService normalization;
  @Autowired private PlaceJobLock lock;
  @Autowired private PlaceJobHistoryService history;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactionManager;

  /**
   * 테스트 전용 PostgreSQL 접속 정보를 등록합니다.
   *
   * @param registry 테스트 속성 Registry
   */
  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
  }

  /** 실행 이력을 테스트마다 정리합니다. */
  @BeforeEach
  void clearRuns() {
    jdbc.update("DELETE FROM place_job_run");
    jdbc.execute("TRUNCATE TABLE batch_job_instance CASCADE");
    jdbc.update("DELETE FROM external_place_raw");
    jdbc.update("DELETE FROM place_collection_checkpoint");
    jdbc.update("DELETE FROM tour_api_daily_usage");
  }

  @ParameterizedTest
  @CsvSource({"TRANSIENT,PARTIAL_FAILURE,FAILED", "BUDGET_EXHAUSTED,COLLECTION_STOPPED,STOPPED"})
  @DisplayName("증분 상세 실패는 기준점을 유지하고 같은 날짜 범위에서 실패 건만 재개한다")
  void resumesFailedIncrementalDetailsWithoutRecollectingCompletedPlaces(
      Reason failure, String expectedError, String initialStatus) {
    // given
    LocalDate date = LocalDate.of(2026, 11, 30);
    Instant time = Instant.parse("2026-11-30T00:00:00Z");
    TourApiCollectionScope scope = new TourApiCollectionScope("11", "110", "12");
    PlaceDataSource source = mock(PlaceDataSource.class);
    when(sources.get(new SourceKey("TOUR_API", "kor-service2"))).thenReturn(source);
    List<SourceItem> items =
        List.of(
            new SourceItem(
                "001",
                "{\"contentid\":\"001\",\"contenttypeid\":\"12\",\"title\":\"장소\",\"modifiedtime\":\"20261130120000\"}"),
            new SourceItem(
                "002",
                "{\"contentid\":\"002\",\"contenttypeid\":\"12\",\"title\":\"장소\",\"modifiedtime\":\"20261130120000\"}"));
    when(source.fetchPage(any())).thenReturn(new SourcePage(items, "", items.size(), time));
    AtomicBoolean failing = new AtomicBoolean(true);
    when(source.fetchComponent(any()))
        .thenAnswer(
            call -> {
              SourceComponentRequest request = call.getArgument(0);
              if (request.sourceId().equals("002") && failing.get()) {
                throw new PlaceSourceException(failure);
              }
              String payload =
                  request.component() == Component.IMAGES
                      ? "[]"
                      : "[{\"contentid\":\"%s\",\"title\":\"장소\"}]".formatted(request.sourceId());
              return new SourceComponent(request.sourceId(), request.component(), payload, time);
            });
    when(ingestion.ingestChangedTourApi(10)).thenReturn(new PlaceIngestionResult(2, 2, 0, 0, 0, 0));

    // when
    Result failed = batch.runIncremental(List.of(scope), 10, 10, date, date, 1);
    List<LocalDate> before = checkpointDates();
    failing.set(false);
    Result resumed = batch.runIncremental(List.of(scope), 10, 10, date, date.plusDays(1), 1);
    List<LocalDate> afterResume = checkpointDates();
    Result nextRun = batch.runIncremental(List.of(scope), 10, 10, date, date.plusDays(1), 1);

    // then
    assertThat(failed.errorCode()).isEqualTo(expectedError);
    assertThat(before).isEmpty();
    assertThat(resumed.collection()).isEqualTo(new RawCollectionResult(2, 2, 0));
    assertThat(afterResume).containsExactly(date);
    assertThat(nextRun.collection()).isEqualTo(new RawCollectionResult(0, 0, 0));
    assertThat(checkpointDates()).containsExactly(date.plusDays(1));
    assertThat(
            jdbc.queryForList(
                "SELECT status FROM batch_job_execution ORDER BY job_execution_id", String.class))
        .containsExactly(initialStatus, "COMPLETED", "COMPLETED");
    verify(source, times(2))
        .fetchPage(argThat(request -> request.filters().get("modifiedtime").equals("20261129")));
    verify(source, times(Component.values().length))
        .fetchComponent(argThat(request -> request.sourceId().equals("001")));
    verify(ingestion, times(2)).ingestChangedTourApi(10);
  }

  private List<LocalDate> checkpointDates() {
    return jdbc.query(
        "SELECT collected_through FROM place_collection_checkpoint",
        (row, index) -> row.getObject("collected_through", LocalDate.class));
  }

  @Test
  @DisplayName("영구 상세 실패를 기록하고 수집 기준점과 성공 원본 적재를 진행한다")
  void terminalDetailFailureDoesNotBlockCheckpointOrIngestion() {
    // given
    LocalDate date = LocalDate.of(2026, 11, 30);
    Instant time = Instant.parse("2026-11-30T00:00:00Z");
    TourApiCollectionScope scope = new TourApiCollectionScope("11", "110", "12");
    PlaceDataSource source = mock(PlaceDataSource.class);
    when(sources.get(new SourceKey("TOUR_API", "kor-service2"))).thenReturn(source);
    when(source.fetchPage(any()))
        .thenReturn(
            new SourcePage(List.of(incrementalItem("001"), incrementalItem("002")), "", 2, time));
    when(source.fetchComponent(any()))
        .thenAnswer(
            call -> {
              SourceComponentRequest request = call.getArgument(0);
              if (request.sourceId().equals("002")) {
                throw new PlaceSourceException(Reason.INVALID_RESPONSE);
              }
              return detail(request, time);
            });
    PlaceIngestionResult ingested = new PlaceIngestionResult(1, 1, 0, 0, 0, 0);
    when(ingestion.ingestChangedTourApi(10)).thenReturn(ingested);

    // when
    Result result = batch.runIncremental(List.of(scope), 10, 10, date, date, 1);
    Long instanceId =
        jdbc.queryForObject("SELECT job_instance_id FROM batch_job_instance", Long.class);
    collection.restoreIncrementalTargets(instanceId);

    // then
    assertThat(result.collection()).isEqualTo(new RawCollectionResult(2, 1, 1));
    assertThat(result.ingestion()).isEqualTo(ingested);
    assertThat(result.errorCode()).isEqualTo("PARTIAL_FAILURE");
    assertThat(checkpointDates()).containsExactly(date);
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM place_collection_target WHERE source_id = '002'", String.class))
        .isEqualTo("TERMINAL_FAILED");
    assertThat(jdbc.queryForObject("SELECT status FROM batch_job_execution", String.class))
        .isEqualTo("COMPLETED");
  }

  @Test
  @DisplayName("날짜별 목록 응답에서 예산이 소진되면 다음 날 마지막 커밋 페이지 뒤에서 재개한다")
  void resumesIncrementalListingAtUncommittedPageOnNextBudgetDay() {
    // given
    LocalDate date = LocalDate.of(2026, 11, 30);
    Instant time = Instant.parse("2026-11-30T00:00:00Z");
    TourApiCollectionScope scope = new TourApiCollectionScope("11", "110", "12");
    PlaceDataSource source = mock(PlaceDataSource.class);
    when(sources.get(new SourceKey("TOUR_API", "kor-service2"))).thenReturn(source);
    when(budgetClock.instant()).thenReturn(Instant.parse("2026-12-01T09:59:59Z"));
    when(source.fetchPage(any()))
        .thenAnswer(
            call -> {
              SourcePageRequest request = call.getArgument(0);
              budget.reserve();
              if (request.filters().get("modifiedtime").equals("20261129")) {
                return new SourcePage(List.of(), "", 0, time);
              }
              return request.cursor().isEmpty()
                  ? new SourcePage(List.of(incrementalItem("001")), "2", 2, time)
                  : new SourcePage(List.of(incrementalItem("002")), "", 2, time);
            });
    when(source.fetchComponent(any())).thenAnswer(call -> detail(call.getArgument(0), time));
    when(ingestion.ingestChangedTourApi(10)).thenReturn(new PlaceIngestionResult(2, 2, 0, 0, 0, 0));

    // when
    Result stopped = batch.runIncremental(List.of(scope), 1, 10, date, date, 1);
    Long committedPages =
        jdbc.queryForObject("SELECT count(*) FROM place_collection_list_page", Long.class);
    when(budgetClock.instant()).thenReturn(Instant.parse("2026-12-01T10:00:00Z"));
    Result resumed = batch.runIncremental(List.of(scope), 1, 10, date, date, 1);

    // then
    assertThat(stopped.errorCode()).isEqualTo("COLLECTION_STOPPED");
    assertThat(stopped.ingestion()).isNull();
    assertThat(committedPages).isEqualTo(2L);
    assertThat(resumed.errorCode()).isNull();
    assertThat(resumed.collection()).isEqualTo(new RawCollectionResult(2, 2, 0));
    assertThat(checkpointDates()).containsExactly(date);
    verify(source, times(2)).fetchPage(argThat(request -> request.cursor().isEmpty()));
    verify(source, times(2)).fetchPage(argThat(request -> request.cursor().equals("2")));
    verify(ingestion).ingestChangedTourApi(10);
  }

  private SourceItem incrementalItem(String sourceId) {
    return new SourceItem(
        sourceId,
        "{\"contentid\":\"%s\",\"contenttypeid\":\"12\",\"title\":\"장소\",\"modifiedtime\":\"20261130120000\"}"
            .formatted(sourceId));
  }

  private SourceComponent detail(SourceComponentRequest request, Instant time) {
    String payload =
        request.component() == Component.IMAGES
            ? "[]"
            : "[{\"contentid\":\"%s\",\"title\":\"장소\"}]".formatted(request.sourceId());
    return new SourceComponent(request.sourceId(), request.component(), payload, time);
  }

  @Test
  @DisplayName("설정한 시간대 날짜와 일일 예산으로 같은 인증키의 동시 요청을 제한한다")
  void limitsConcurrentReservationsInConfiguredBudgetDay() throws Exception {
    // given
    when(budgetClock.instant()).thenReturn(Instant.parse("2026-12-01T09:59:59Z"));
    budget.reserve();
    when(budgetClock.instant()).thenReturn(Instant.parse("2026-12-01T10:00:00Z"));

    // when
    List<Boolean> allowed;
    try (ExecutorService executor = Executors.newFixedThreadPool(4)) {
      Callable<Boolean> attempt =
          () -> {
            try {
              budget.reserve();
              return true;
            } catch (PlaceSourceException exception) {
              assertThat(exception.getReason()).isEqualTo(Reason.BUDGET_EXHAUSTED);
              return false;
            }
          };
      allowed = new java.util.ArrayList<>();
      for (Future<Boolean> result : executor.invokeAll(Collections.nCopies(5, attempt))) {
        allowed.add(result.get());
      }
    }

    // then
    assertThat(allowed).containsExactlyInAnyOrder(true, true, false, false, false);
    assertThat(
            jdbc.queryForList(
                "SELECT budget_date FROM tour_api_daily_usage ORDER BY budget_date",
                LocalDate.class))
        .containsExactly(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 1));
    assertThat(
            jdbc.queryForList(
                "SELECT request_count FROM tour_api_daily_usage ORDER BY budget_date",
                Integer.class))
        .containsExactly(1, 2);
    assertThat(
            jdbc.queryForObject(
                "SELECT length(min(service_key_hash)) FROM tour_api_daily_usage", Integer.class))
        .isEqualTo(64);
  }

  @Test
  @DisplayName("목록 확보에서 설정 예산이 소진되면 배치가 대기하고 적재를 시작하지 않는다")
  void stopsBatchBeforeIngestionWhenBudgetIsExhaustedDuringListing() {
    // given
    doThrow(new PlaceSourceException(Reason.BUDGET_EXHAUSTED))
        .when(collection)
        .prepareTargets(anyLong(), anyInt(), anyList());

    // when
    jobs.execute(JobType.COLLECT_AND_INGEST);

    // then
    verifyNoInteractions(ingestion);
    assertThat(jdbc.queryForObject("SELECT status FROM batch_job_execution", String.class))
        .isEqualTo("STOPPED");
    assertThat(jdbc.queryForObject("SELECT error_code FROM place_job_run", String.class))
        .isEqualTo("COLLECTION_STOPPED");
  }

  @Test
  @DisplayName("정기 실행은 상세 수집을 끝낸 뒤 적재하고 집계를 기록한다")
  void collectionThenIngestionAreOrderedAndRecorded() {
    // given
    stubCollection(new RawCollectionResult(3, 3, 0));
    when(ingestion.ingestAllTourApi(10)).thenReturn(new PlaceIngestionResult(3, 2, 0, 1, 0, 0));

    // when
    boolean ran = jobs.execute(JobType.COLLECT_AND_INGEST);

    // then
    assertThat(ran).isTrue();
    InOrder order = inOrder(collection, ingestion);
    order.verify(collection).prepareTargets(anyLong(), anyInt(), anyList());
    order.verify(collection).collectPending(anyLong(), anyInt());
    order.verify(ingestion).ingestAllTourApi(10);
    Map<String, Object> row =
        jdbc.queryForMap(
            "SELECT status, error_code, finished_at, collection_result->>'succeeded' AS collected, ingestion_result->>'stored' AS stored FROM place_job_run");
    assertThat(row)
        .containsEntry("status", "SUCCESS")
        .containsEntry("error_code", null)
        .containsEntry("collected", "3")
        .containsEntry("stored", "2");
    assertThat(row.get("finished_at")).isNotNull();
  }

  @Test
  @DisplayName("장소 상세 수집이 일부 실패해도 성공 원본을 적재하고 부분 실패를 기록한다")
  void individualCollectionFailureStillIngestsSuccessesAndRecordsFailedRun() {
    // given
    stubCollection(new RawCollectionResult(3, 2, 1));
    when(ingestion.ingestAllTourApi(10)).thenReturn(new PlaceIngestionResult(2, 2, 0, 0, 0, 0));

    // when
    jobs.execute(JobType.COLLECT_AND_INGEST);

    // then
    assertThat(
            jdbc.queryForMap(
                "SELECT status, error_code, ingestion_result->>'stored' AS stored FROM place_job_run"))
        .containsEntry("status", "FAILED")
        .containsEntry("error_code", "PARTIAL_FAILURE")
        .containsEntry("stored", "2");
  }

  @Test
  @DisplayName("수동 전체 수집은 배치로 원본만 처리하고 적재를 호출하지 않는다")
  void manualFullRunsBatchWithoutIngestion() {
    // given
    stubCollection(new RawCollectionResult(3, 3, 0));
    RawCollectionProperties properties =
        new RawCollectionProperties(
            true, 10, RawCollectionProperties.Mode.FULL, "11", "", "12", List.of());
    TourApiRawCollectionRunner runner =
        new TourApiRawCollectionRunner(
            collection, properties, normalization, plan, lock, Optional.of(batch));

    // when
    runner.run(new DefaultApplicationArguments());

    // then
    verify(collection).prepareTargets(anyLong(), anyInt(), anyList());
    verify(collection).collectPending(anyLong(), anyInt());
    verifyNoInteractions(ingestion);
    assertThat(jdbc.queryForObject("SELECT status FROM batch_job_execution", String.class))
        .isEqualTo("COMPLETED");
  }

  @ParameterizedTest
  @CsvSource({"RATE_LIMIT,false", "RATE_LIMIT,true", "BUDGET_EXHAUSTED,false"})
  @DisplayName("중단된 상세 수집을 재개해 남은 대상만 처리한 뒤 적재한다")
  void resumesDetailCollectionBeforeIngestion(
      Reason stopReason, boolean recoverAbandonedExecution) {
    // given
    PlaceDataSource source = mock(PlaceDataSource.class);
    when(sources.get(new SourceKey("TOUR_API", "kor-service2"))).thenReturn(source);
    Instant time = Instant.parse("2026-10-25T00:00:00Z");
    when(source.fetchPage(any()))
        .thenReturn(new SourcePage(List.of(item("001"), item("002")), "", 2, time));
    AtomicBoolean limited = new AtomicBoolean(true);
    when(source.fetchComponent(any()))
        .thenAnswer(
            call -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              SourceComponentRequest request = call.getArgument(0);
              String id = request.sourceId();
              if (id.equals("002") && limited.get()) {
                throw new PlaceSourceException(stopReason);
              }
              String payload =
                  request.component() == Component.IMAGES
                      ? "[]"
                      : "[{\"contentid\":\"%s\",\"title\":\"장소\"}]".formatted(id);
              return new SourceComponent(id, request.component(), payload, time);
            });
    when(ingestion.ingestAllTourApi(10))
        .thenAnswer(
            call -> {
              assertThat(
                      jdbc.queryForObject(
                          "SELECT COUNT(*) FROM external_place_raw WHERE status = 'SUCCESS'",
                          Integer.class))
                  .isEqualTo(2);
              return new PlaceIngestionResult(2, 2, 0, 0, 0, 0);
            });

    // when
    jobs.execute(JobType.COLLECT_AND_INGEST);
    verifyNoInteractions(ingestion);
    Map<String, Object> interrupted =
        jdbc.queryForMap("SELECT status, error_code, ingestion_result FROM place_job_run");
    if (recoverAbandonedExecution) {
      jdbc.update("UPDATE batch_job_execution SET status = 'STARTED', end_time = NULL");
      jdbc.update(
          "UPDATE batch_step_execution SET status = 'STARTED', end_time = NULL WHERE status = 'STOPPED'");
    }
    limited.set(false);
    jobs.execute(JobType.COLLECT_AND_INGEST);

    // then
    assertThat(interrupted)
        .containsEntry("status", "FAILED")
        .containsEntry("error_code", "COLLECTION_STOPPED")
        .containsEntry("ingestion_result", null);
    verify(source).fetchPage(any());
    verify(source, times(Component.values().length))
        .fetchComponent(argThat(request -> request.sourceId().equals("001")));
    verify(ingestion).ingestAllTourApi(10);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM batch_job_instance", Integer.class))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForList(
                "SELECT status FROM batch_job_execution ORDER BY job_execution_id", String.class))
        .containsExactly(recoverAbandonedExecution ? "FAILED" : "STOPPED", "COMPLETED");
    assertThat(
            jdbc.queryForMap(
                "SELECT status, collection_result->>'succeeded' AS collected FROM place_job_run ORDER BY place_job_run_id DESC LIMIT 1"))
        .containsEntry("status", "SUCCESS")
        .containsEntry("collected", "2");
  }

  @Test
  @DisplayName("목록 오류로 적재를 생략하고 별도 실패 재적재는 실행한다")
  void collectionExceptionIsRecordedAndNextJobCanRun() {
    // given
    doThrow(new IllegalStateException("fixture"))
        .when(collection)
        .prepareTargets(anyLong(), anyInt(), anyList());
    when(ingestion.retryFailed("TOUR_API", 10))
        .thenReturn(new PlaceIngestionResult(0, 0, 0, 0, 0, 0));

    // when
    jobs.execute(JobType.COLLECT_AND_INGEST);
    boolean retried = jobs.execute(JobType.RETRY_FAILED);

    // then
    verify(ingestion).retryFailed("TOUR_API", 10);
    org.mockito.Mockito.verifyNoMoreInteractions(ingestion);
    assertThat(
            jdbc.queryForObject(
                "SELECT error_code FROM place_job_run WHERE job_type = 'COLLECT_AND_INGEST'",
                String.class))
        .isEqualTo("COLLECTION_ERROR");
    assertThat(retried).isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM place_job_run WHERE status = 'SUCCESS'", Integer.class))
        .isEqualTo(1);
  }

  private void stubCollection(RawCollectionResult result) {
    doNothing().when(collection).prepareTargets(anyLong(), anyInt(), anyList());
    doReturn(result).when(collection).collectPending(anyLong(), anyInt());
    doReturn(result).when(collection).summarizeTargets(anyLong());
  }

  private SourceItem item(String id) {
    return new SourceItem(
        id, "{\"contentid\":\"%s\",\"title\":\"장소\",\"contenttypeid\":\"12\"}".formatted(id));
  }

  /** 재처리는 외부 수집 없이 실패 원본만 처리하는지 확인합니다. */
  @Test
  void retryJobDoesNotCallExternalCollection() {
    when(ingestion.retryFailed("TOUR_API", 10))
        .thenReturn(new PlaceIngestionResult(2, 1, 0, 0, 0, 1));
    jobs.execute(JobType.RETRY_FAILED);
    verifyNoInteractions(collection);
    assertThat(jdbc.queryForMap("SELECT job_type, status, error_code FROM place_job_run"))
        .containsEntry("job_type", "RETRY_FAILED")
        .containsEntry("status", "FAILED")
        .containsEntry("error_code", "PARTIAL_FAILURE");
  }

  /**
   * 서로 다른 실행 인스턴스가 같은 잠금을 공유하고 HTTP 대기 중 DB 트랜잭션을 유지하지 않는지 확인합니다.
   *
   * @throws Exception 비동기 테스트 실행에 실패할 때
   */
  @Test
  void lockPreventsOverlapWithoutKeepingDatabaseTransactionOpen() throws Exception {
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    PlaceJobLock outsider = independentLock();
    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      Future<Boolean> running =
          executor.submit(
              () ->
                  lock.runIfAvailable(
                      () -> {
                        entered.countDown();
                        try {
                          if (!release.await(20, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("test timeout");
                          }
                        } catch (InterruptedException exception) {
                          Thread.currentThread().interrupt();
                          throw new IllegalStateException("test interrupted");
                        }
                      }));
      try {
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(
                outsider.runIfAvailable(
                    () -> {
                      throw new AssertionError("must skip");
                    }))
            .isFalse();
        assertThat(
                jdbc.queryForObject(
                    "SELECT bool_and(a.xact_start IS NULL) FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid WHERE l.locktype = 'advisory' AND l.granted AND a.datname = current_database()",
                    Boolean.class))
            .isTrue();
      } finally {
        release.countDown();
      }
      assertThat(running.get(10, TimeUnit.SECONDS)).isTrue();
    }
    assertThat(outsider.runIfAvailable(() -> {})).isTrue();
  }

  /** 예외 종료 뒤에도 풀에 잠금이 남지 않고 독립 연결이 다시 획득하는지 확인합니다. */
  @Test
  void thrownJobAlwaysReleasesSessionLock() {
    assertThatThrownBy(
            () ->
                lock.runIfAvailable(
                    () -> {
                      throw new IllegalStateException("fixture");
                    }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(independentLock().runIfAvailable(() -> {})).isTrue();
  }

  /** 이력 시작은 바깥 트랜잭션 롤백과 독립적으로 남는지 확인합니다. */
  @Test
  void runHistoryIsCommittedIndependently() {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              history.start(JobType.RETRY_FAILED.name(), "TOUR_API");
              status.setRollbackOnly();
            });
    assertThat(jdbc.queryForObject("SELECT status FROM place_job_run", String.class))
        .isEqualTo("RUNNING");
  }

  /**
   * 풀에서 같은 물리 연결을 재사용하지 않는 독립 잠금 인스턴스를 만듭니다.
   *
   * @return 독립 연결의 잠금 서비스
   */
  private PlaceJobLock independentLock() {
    return new PlaceJobLock(
        new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
  }
}
