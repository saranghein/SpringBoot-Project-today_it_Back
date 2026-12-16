package com.todayit.place.ingestion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.todayit.dataworker.DataWorkerApplication;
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
import com.todayit.place.client.external.PlaceSourceRequestBudget;
import com.todayit.place.client.external.culture.CulturePlaceDataSource;
import com.todayit.place.client.external.redtable.RedtablePlaceDataSource;
import com.todayit.place.ingestion.config.PlaceScheduleConfiguration;
import com.todayit.place.raw.service.CultureRawCollectionService;
import com.todayit.place.raw.service.RedtableRawCollectionService;
import com.todayit.place.raw.service.RedtableRawCommandService;
import com.todayit.place.raw.service.model.RawCollectionResult;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(
    classes = DataWorkerApplication.class,
    properties = {
      "spring.flyway.enabled=true",
      "spring.flyway.locations=classpath:place-service-migration",
      "todayit.place.schedule.enabled=true",
      "todayit.place.schedule.collect-cron=0 0 0 1 1 *",
      "todayit.place.schedule.retry-cron=-",
      "todayit.place.upsert.enabled=true",
      "todayit.place.sources.tourapi.enabled=false",
      "todayit.place.sources.redtable.enabled=true",
      "todayit.place.sources.culture.enabled=true",
      "todayit.place.sources.culture.budget.daily-limit=1",
      "todayit.place.sources.redtable.budget.daily-limit=1",
      "todayit.place.culture.collection.facilities=museum"
    })
class PlaceProviderSchedulePostgresTest {
  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private RedtableRawCommandService commands;
  @Autowired private PlaceScheduleConfiguration schedule;
  @MockitoBean private PlaceDataSourceRegistry registry;
  @MockitoBean private RedtablePlaceDataSource redtable;
  @MockitoBean private CulturePlaceDataSource culture;

  @MockitoBean(name = "tourApiBudgetClock", enforceOverride = true)
  private Clock budgetClock;

  @Autowired private PlaceSourceRequestBudget budget;
  @Autowired private RedtableRawCollectionService restaurants;
  @Autowired private CultureRawCollectionService facilities;

  @BeforeEach
  void prepare() {
    jdbc.execute(
        "TRUNCATE place_source_collection, place_source_daily_usage, place_job_run, external_place_raw, place, region CASCADE");
    jdbc.update(
        "INSERT INTO region (sido_code, sigungu_code, sido_name, sigungu_name) VALUES ('11','110','서울특별시','종로구')");
  }

  @Test
  @DisplayName("이전 TourAPI 워커가 공급원을 생략해도 작업 이력을 저장한다")
  void storesLegacyTourApiJobHistory() {
    // given
    String jobType = "COLLECT_AND_INGEST";

    // when
    Long runId =
        jdbc.queryForObject(
            "INSERT INTO place_job_run (job_type) VALUES (?) RETURNING place_job_run_id",
            Long.class,
            jobType);

    // then
    assertThat(
            jdbc.queryForObject(
                "SELECT provider FROM place_job_run WHERE place_job_run_id = ?",
                String.class,
                runId))
        .isEqualTo("TOUR_API");
  }

  @Test
  @DisplayName("TourAPI 없이 두 공급원을 순서대로 수집하고 다음 실행에서는 변경된 장소만 반영한다")
  void ingestsOnlyChangedPlaces() {
    // given
    String restaurant =
        """
        {"RSTR_ID":"1","RSTR_NM":"식당","RSTR_RDNMADR":"서울 종로구 예시로 1",
         "RSTR_LA":37.57,"RSTR_LO":126.98,"BSNS_LCNC_NM":"일반음식점"}
        """;
    when(redtable.sourceKey()).thenReturn(new SourceKey("REDTABLE", "seoul-restaurants"));
    when(redtable.fetchPage(new SourcePageRequest(Component.BASIC, "", 1, Map.of())))
        .thenReturn(page(restaurant), page(restaurant.replace("식당", "새 식당")));
    for (Component component : List.of(Component.IMAGES, Component.INTRODUCTION)) {
      when(redtable.fetchPage(new SourcePageRequest(component, "", 1, Map.of())))
          .thenReturn(new SourcePage(List.of(), "", 0, Instant.EPOCH));
    }
    museum();

    // when
    schedule.collectAndIngest();
    schedule.collectAndIngest();

    // then
    assertThat(
            jdbc.queryForList(
                "SELECT provider || ':' || (ingestion_result->>'stored') FROM place_job_run WHERE status='SUCCESS' ORDER BY place_job_run_id",
                String.class))
        .containsExactly("REDTABLE:1", "CULTURE:1", "REDTABLE:1", "CULTURE:0");
    assertThat(jdbc.queryForList("SELECT name FROM place", String.class))
        .containsExactlyInAnyOrder("새 식당", "박물관");
  }

  @Test
  @DisplayName("레드테이블 수집이 실패해도 문화시설 적재를 실행하고 공급원별 결과를 남긴다")
  void continuesAfterFailure() {
    // given
    when(redtable.fetchPage(any())).thenThrow(new PlaceSourceException(Reason.RATE_LIMIT));
    museum();

    // when
    schedule.collectAndIngest();

    // then
    assertThat(
            jdbc.queryForList(
                "SELECT provider || ':' || status FROM place_job_run ORDER BY place_job_run_id",
                String.class))
        .containsExactly("REDTABLE:FAILED", "CULTURE:SUCCESS");
    assertThat(jdbc.queryForObject("SELECT name FROM place", String.class)).isEqualTo("박물관");
  }

  @Test
  @DisplayName("정기 저장 실패 재처리는 각 공급원의 DB만 조회한다")
  void retriesWithoutNetwork() {
    // given
    String query =
        "SELECT provider FROM place_job_run WHERE job_type='RETRY_FAILED' AND status='SUCCESS'";

    // when
    schedule.retryFailed();

    // then
    assertThat(jdbc.queryForList(query, String.class))
        .containsExactlyInAnyOrder("CULTURE", "REDTABLE");
    verifyNoInteractions(redtable, culture);
  }

  @Test
  @DisplayName("같은 날 공급원별로 예산을 독립 차감하고 초과 요청은 집계하지 않는다")
  void limitsEachProvider() {
    // given
    when(budgetClock.instant()).thenReturn(Instant.parse("2026-12-01T14:59:59Z"));
    List<String> providers = List.of("REDTABLE", "CULTURE");
    // when
    providers.forEach(budget::reserve);
    // then
    for (String provider : providers) {
      assertThatThrownBy(() -> budget.reserve(provider))
          .isInstanceOfSatisfying(
              PlaceSourceException.class,
              error -> assertThat(error.getReason()).isEqualTo(Reason.BUDGET_EXHAUSTED));
    }
    assertThat(
            jdbc.queryForList("SELECT request_count FROM place_source_daily_usage", Integer.class))
        .containsExactly(1, 1);
  }

  @Test
  @DisplayName("한국 시간 자정에 문화시설 요청 예산을 새로 사용한다")
  void renewsBudgetAtMidnight() {
    // given
    when(budgetClock.instant()).thenReturn(Instant.parse("2026-12-01T14:59:59Z"));
    budget.reserve("CULTURE");
    // when
    when(budgetClock.instant()).thenReturn(Instant.parse("2026-12-01T15:00:00Z"));
    budget.reserve("CULTURE");
    // then
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM place_source_daily_usage WHERE provider='CULTURE'",
                Integer.class))
        .isEqualTo(2);
  }

  @Test
  @DisplayName("레드테이블은 한도 중단 페이지부터 재개해 전체 목록을 반영한다")
  void resumesPage() {
    // given
    SourcePageRequest first = new SourcePageRequest(Component.BASIC, "", 1, Map.of());
    SourcePageRequest second = new SourcePageRequest(Component.BASIC, "v1:2", 1, Map.of());
    when(redtable.fetchPage(first))
        .thenReturn(
            new SourcePage(
                List.of(new SourceItem("1", "{\"RSTR_ID\":\"1\"}")), "v1:2", 2, Instant.EPOCH));
    when(redtable.fetchPage(second))
        .thenThrow(new PlaceSourceException(Reason.BUDGET_EXHAUSTED))
        .thenReturn(
            new SourcePage(
                List.of(new SourceItem("2", "{\"RSTR_ID\":\"2\"}")), "", 2, Instant.EPOCH));
    for (Component component : List.of(Component.INTRODUCTION, Component.IMAGES)) {
      when(redtable.fetchPage(new SourcePageRequest(component, "", 1, Map.of())))
          .thenReturn(new SourcePage(List.of(), "", 0, Instant.EPOCH));
    }
    // when
    assertThatThrownBy(restaurants::collect).isInstanceOf(PlaceSourceException.class);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM external_place_raw", Integer.class))
        .isZero();
    // then
    assertThat(restaurants.collect()).isEqualTo(2);
    verify(redtable).fetchPage(first);
    verify(redtable, times(2)).fetchPage(second);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM place_source_page", Integer.class))
        .isZero();
  }

  @Test
  @DisplayName("문화시설은 완료한 상세와 목록을 재호출하지 않고 중단 시설부터 재개한다")
  void resumesDetail() {
    // given
    SourceComponentRequest first = new SourceComponentRequest("1", Component.BASIC, Map.of());
    SourceComponentRequest second = new SourceComponentRequest("2", Component.BASIC, Map.of());
    when(culture.fetchPage(any()))
        .thenReturn(
            new SourcePage(
                List.of(
                    new SourceItem("1", "{\"seq\":\"1\"}"), new SourceItem("2", "{\"seq\":\"2\"}")),
                "",
                2,
                Instant.EPOCH));
    when(culture.fetchComponent(first))
        .thenReturn(new SourceComponent("1", Component.BASIC, "[{\"seq\":\"1\"}]", Instant.EPOCH));
    when(culture.fetchComponent(second))
        .thenThrow(new PlaceSourceException(Reason.BUDGET_EXHAUSTED))
        .thenReturn(new SourceComponent("2", Component.BASIC, "[{\"seq\":\"2\"}]", Instant.EPOCH));
    // when
    assertThat(facilities.collect(List.of("museum")).stoppedEarly()).isTrue();
    // then
    assertThat(facilities.collect(List.of("museum")).succeeded()).isEqualTo(2);
    verify(culture).fetchPage(any());
    verify(culture).fetchComponent(first);
    verify(culture, times(2)).fetchComponent(second);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM place_source_detail_done", Integer.class))
        .isZero();
  }

  @Test
  @DisplayName("진행 정보 삭제가 실패하면 레드테이블 원본 반영도 롤백한다")
  void rollsBackPublishWhenCleanupFails() {
    // given
    jdbc.update("INSERT INTO place_source_collection VALUES ('REDTABLE','seoul-restaurants')");
    jdbc.update(
        """
      INSERT INTO place_source_page VALUES ('REDTABLE','BASIC','','',1,'[{"RSTR_ID":"1"}]')
      """);
    jdbc.execute(
        "CREATE TABLE test_progress_guard (provider varchar REFERENCES place_source_collection)");
    try {
      jdbc.update("INSERT INTO test_progress_guard VALUES ('REDTABLE')");
      // when
      assertThatThrownBy(commands::publish).isInstanceOf(DataIntegrityViolationException.class);
      // then
      assertThat(jdbc.queryForObject("SELECT count(*) FROM external_place_raw", Integer.class))
          .isZero();
      assertThat(jdbc.queryForObject("SELECT count(*) FROM place_source_page", Integer.class))
          .isOne();
    } finally {
      jdbc.execute("DROP TABLE test_progress_guard");
    }
  }

  @Test
  @DisplayName("일시 실패한 시설만 다음 수집에서 재시도해 최종 집계에 한 번 반영한다")
  void retriesOnlyTransientDetails() {
    // given
    SourceComponentRequest first = new SourceComponentRequest("1", Component.BASIC, Map.of());
    SourceComponentRequest second = new SourceComponentRequest("2", Component.BASIC, Map.of());
    when(culture.fetchPage(any()))
        .thenReturn(
            new SourcePage(
                List.of(
                    new SourceItem("1", "{\"seq\":\"1\"}"), new SourceItem("2", "{\"seq\":\"2\"}")),
                "",
                2,
                Instant.EPOCH));
    when(culture.fetchComponent(first))
        .thenThrow(new PlaceSourceException(Reason.TRANSIENT))
        .thenReturn(new SourceComponent("1", Component.BASIC, "[{\"seq\":\"1\"}]", Instant.EPOCH));
    when(culture.fetchComponent(second))
        .thenReturn(new SourceComponent("2", Component.BASIC, "[{\"seq\":\"2\"}]", Instant.EPOCH));
    // when
    RawCollectionResult paused = facilities.collect(List.of("museum"));
    RawCollectionResult resumed = facilities.collect(List.of("museum"));
    // then
    assertThat(paused).isEqualTo(new RawCollectionResult(2, 1, 1, true));
    assertThat(resumed).isEqualTo(new RawCollectionResult(2, 2, 0, false));
    verify(culture).fetchPage(any());
    verify(culture, times(2)).fetchComponent(first);
    verify(culture).fetchComponent(second);
  }

  @Test
  @DisplayName("호출 예산 중단을 제외하고 일시 오류가 세 번 발생하면 해당 수집을 종료한다")
  void capsTransientAttempts() {
    // given
    when(culture.fetchPage(any())).thenReturn(page("{\"seq\":\"1\"}"));
    when(culture.fetchComponent(any()))
        .thenThrow(new PlaceSourceException(Reason.TRANSIENT))
        .thenThrow(new PlaceSourceException(Reason.BUDGET_EXHAUSTED))
        .thenThrow(new PlaceSourceException(Reason.TRANSIENT));
    // when
    List<RawCollectionResult> results =
        java.util.stream.IntStream.range(0, 4)
            .mapToObj(index -> facilities.collect(List.of("museum")))
            .toList();
    // then
    assertThat(results)
        .extracting(RawCollectionResult::stoppedEarly)
        .containsExactly(true, true, true, false);
    assertThat(results.getLast().failed()).isOne();
    verify(culture).fetchPage(any());
    assertThat(jdbc.queryForObject("SELECT count(*) FROM place_source_detail_done", Integer.class))
        .isZero();
  }

  @Test
  @DisplayName("정기 배치는 일시 실패 후 다음 수집에서 재개하고 성공한 원본을 적재한다")
  void resumesScheduledIngestion() {
    // given
    when(redtable.fetchPage(any())).thenReturn(new SourcePage(List.of(), "", 0, Instant.EPOCH));
    museum();
    when(culture.fetchComponent(any()))
        .thenThrow(new PlaceSourceException(Reason.TRANSIENT))
        .thenReturn(
            new SourceComponent(
                "1",
                Component.BASIC,
                """
          [{"seq":"1","culName":"박물관","culAddr":"서울 종로구 예시로 2","gpsY":37.57,"gpsX":126.98}]
          """,
                Instant.EPOCH));
    // when
    schedule.collectAndIngest();
    schedule.collectAndIngest();
    // then
    assertThat(
            jdbc.queryForList(
                "SELECT status FROM place_job_run WHERE provider='CULTURE' ORDER BY place_job_run_id",
                String.class))
        .containsExactly("FAILED", "SUCCESS");
    assertThat(jdbc.queryForList("SELECT name FROM place", String.class)).containsExactly("박물관");
    verify(culture).fetchPage(any());
  }

  private void museum() {
    when(culture.sourceKey()).thenReturn(new SourceKey("CULTURE", "culture-art-spaces"));
    when(culture.fetchPage(
            new SourcePageRequest(Component.BASIC, "", 100, Map.of("facility", "museum"))))
        .thenReturn(page("{\"seq\":\"1\"}"));
    when(culture.fetchComponent(any()))
        .thenReturn(
            new SourceComponent(
                "1",
                Component.BASIC,
                """
        [{"seq":"1","culName":"박물관","culAddr":"서울 종로구 예시로 2","gpsY":37.57,"gpsX":126.98}]
        """,
                Instant.EPOCH));
  }

  private SourcePage page(String payload) {
    return new SourcePage(List.of(new SourceItem("1", payload)), "", 1, Instant.EPOCH);
  }
}
