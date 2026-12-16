package com.todayit.place.ingestion.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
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
import com.todayit.place.client.external.culture.CulturePlaceDataSource;
import com.todayit.place.client.external.redtable.RedtablePlaceDataSource;
import com.todayit.place.ingestion.config.PlaceUpsertProperties;
import com.todayit.place.ingestion.config.PlaceUpsertRunner;
import com.todayit.place.ingestion.service.DatabasePlaceRegionQueryService;
import com.todayit.place.ingestion.service.PlaceIngestionService;
import com.todayit.place.ingestion.service.PlaceJobLock;
import com.todayit.place.ingestion.service.PlaceRegionQueryService;
import com.todayit.place.ingestion.service.PlaceUpsertCommandService;
import com.todayit.place.ingestion.service.model.PlaceIngestionResult;
import com.todayit.place.ingestion.service.model.PlaceUpsertResult;
import com.todayit.place.raw.config.NationwideCollectionProperties;
import com.todayit.place.raw.config.RawCollectionProperties;
import com.todayit.place.raw.config.TourApiRawCollectionRunner;
import com.todayit.place.raw.service.CultureDetailProgressService;
import com.todayit.place.raw.service.CultureRawCollectionService;
import com.todayit.place.raw.service.ExternalPlaceRawCommandService;
import com.todayit.place.raw.service.PlaceNormalizationQueryService;
import com.todayit.place.raw.service.PlaceSourceProgressService;
import com.todayit.place.raw.service.RedtableRawCollectionService;
import com.todayit.place.raw.service.RedtableRawCommandService;
import com.todayit.place.raw.service.TourApiCollectionPlanService;
import com.todayit.place.raw.service.TourApiCollectionTargetQueryService;
import com.todayit.place.raw.service.TourApiRawCollectionService;
import com.todayit.place.raw.service.model.PlaceNormalizationResult;
import com.todayit.place.raw.service.model.PlaceNormalizationResult.Status;
import com.todayit.place.raw.service.model.RawCollectionResult;
import com.todayit.place.service.model.NormalizedPlace;
import com.todayit.place.service.model.NormalizedPlace.Category;
import com.todayit.place.service.model.NormalizedPlace.Image;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 원본 공급원과 사용자 DB 없이 실제 PostgreSQL Migration·트랜잭션·동시 저장을 검증합니다. */
@Testcontainers
@SpringBootTest(
    classes = DataWorkerApplication.class,
    properties = {
      "spring.flyway.enabled=true",
      "spring.flyway.locations=classpath:place-service-migration",
      "spring.jpa.hibernate.ddl-auto=validate",
      "todayit.place.upsert.enabled=true",
      "todayit.place.collection.enabled=false",
      "TOUR_API_ENABLED=false",
      "REDTABLE_ENABLED=false",
      "CULTURE_ENABLED=false"
    })
class PostgresPlaceSourceRepositoryTest {

  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

  @MockitoBean private PlaceRegionQueryService regions;
  @MockitoBean private PlaceDataSourceRegistry sources;
  @Autowired private PlaceUpsertCommandService service;
  @Autowired private PlaceSourceRepository repository;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlaceIngestionService ingestionService;
  @Autowired private ExternalPlaceRawCommandService rawStore;
  @Autowired private PlaceSourceProgressService progress;
  @Autowired private RedtableRawCommandService redtableCommands;
  @Autowired private CultureDetailProgressService details;
  @Autowired private PlaceNormalizationQueryService normalization;
  @Autowired private TourApiRawCollectionService collection;
  @Autowired private DataSource dataSource;
  @Autowired private PlatformTransactionManager transactionManager;

  @Autowired
  private com.todayit.place.ingestion.service.PlaceIngestionFailureService failureService;

  private int regionId;

  @Test
  @DisplayName("여러 문화시설 목록에 있는 같은 seq를 한 번 조회하고 장소와 대표 이미지를 반영한다")
  void collectsCultureListsAndDetailsBeforeIngestion() {
    // given
    CulturePlaceDataSource culture = mock(CulturePlaceDataSource.class);
    when(culture.sourceKey()).thenReturn(new SourceKey("CULTURE", "culture-art-spaces"));
    when(culture.fetchPage(culturePage("museum", "")))
        .thenReturn(new SourcePage(List.of(cultureItem("0007")), "v1:2", 2, Instant.EPOCH));
    when(culture.fetchPage(culturePage("museum", "v1:2")))
        .thenReturn(new SourcePage(List.of(cultureItem("0008")), "", 2, Instant.EPOCH));
    when(culture.fetchPage(culturePage("artgallery", "")))
        .thenReturn(new SourcePage(List.of(cultureItem("0007")), "", 1, Instant.EPOCH));
    when(culture.fetchPage(culturePage("library", "")))
        .thenReturn(new SourcePage(List.of(cultureItem("0009")), "", 1, Instant.EPOCH));
    when(culture.fetchComponent(cultureDetail("0007")))
        .thenReturn(cultureComponent("0007", "미술관", "서울 종로구 예시로 1"));
    when(culture.fetchComponent(cultureDetail("0008")))
        .thenThrow(new PlaceSourceException(Reason.INVALID_RESPONSE));
    when(culture.fetchComponent(cultureDetail("0009")))
        .thenReturn(cultureComponent("0009", "도서관", "서울특별시 종로구 예시로 1"));
    CultureRawCollectionService cultureCollection =
        new CultureRawCollectionService(culture, progress, details);

    // when
    RawCollectionResult collected =
        cultureCollection.collect(List.of("museum", "artgallery", "library"));
    PlaceIngestionResult result = ingestionService.ingestChanged("CULTURE", 2);

    // then
    verify(culture).fetchComponent(cultureDetail("0007"));
    assertThat(collected.succeeded()).isEqualTo(2);
    assertThat(collected.failed()).isEqualTo(1);
    assertThat(result.stored()).isEqualTo(1);
    assertThat(result.reviewRequired()).isEqualTo(1);
    assertThat(
            jdbc.queryForList(
                "SELECT provider || ':' || source_id FROM place_source", String.class))
        .containsExactly("CULTURE:0007");
    assertThat(jdbc.queryForObject("SELECT category FROM place", String.class))
        .isEqualTo("EXHIBITION_MUSEUM");
    assertThat(jdbc.queryForObject("SELECT latitude FROM place", BigDecimal.class))
        .isEqualByComparingTo("37.57");
    assertThat(jdbc.queryForObject("SELECT image_url FROM place_image", String.class))
        .isEqualTo("https://example.test/culture.jpg");
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM external_place_raw WHERE source_id = '0008'", String.class))
        .isEqualTo("FAILED");
  }

  @Test
  @DisplayName("기준 지역이 없는 문화시설은 보류하고 지역 등록 후 같은 원본을 다음 적재에서 반영한다")
  void defersMissingCultureRegionAndUsesTheMostSpecificRegisteredDistrict() {
    // given
    CulturePlaceDataSource culture = mock(CulturePlaceDataSource.class);
    when(culture.sourceKey()).thenReturn(new SourceKey("CULTURE", "culture-art-spaces"));
    when(culture.fetchPage(culturePage("performingplace", "")))
        .thenReturn(new SourcePage(List.of(cultureItem("0011")), "", 1, Instant.EPOCH));
    when(culture.fetchComponent(cultureDetail("0011")))
        .thenReturn(cultureComponent("0011", "공연장", "경기 수원시 장안구 예시로 1"));
    new CultureRawCollectionService(culture, progress, details).collect(List.of("performingplace"));

    // when
    PlaceIngestionResult before = ingestionService.ingestChanged("CULTURE", 2);
    jdbc.update(
        "INSERT INTO region (sido_code, sigungu_code, sido_name, sigungu_name) VALUES ('41', '110', '경기도', '수원시')");
    Integer district =
        jdbc.queryForObject(
            "INSERT INTO region (sido_code, sigungu_code, sido_name, sigungu_name) VALUES ('41', '111', '경기도', '수원시 장안구') RETURNING region_id",
            Integer.class);
    when(regions.findRegionId("41", "111")).thenReturn(Optional.of(district));
    PlaceIngestionResult after = ingestionService.ingestChanged("CULTURE", 2);

    // then
    assertThat(before.regionMissing()).isEqualTo(1);
    assertThat(after.stored()).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT region_id FROM region_place", Integer.class))
        .isEqualTo(district);
  }

  private SourcePageRequest culturePage(String type, String cursor) {
    return new SourcePageRequest(Component.BASIC, cursor, 100, Map.of("facility", type));
  }

  private SourceItem cultureItem(String id) {
    return new SourceItem(
        id,
        """
        {"seq":"%s","gpsX":"126.98","gpsY":"37.57"}
        """
            .formatted(id));
  }

  private SourceComponentRequest cultureDetail(String id) {
    return new SourceComponentRequest(id, Component.BASIC, Map.of());
  }

  private SourceComponent cultureComponent(String id, String type, String address) {
    return new SourceComponent(
        id,
        Component.BASIC,
        """
        [{"seq":"%s","culClName":"%s","culName":"표본 문화시설","culAddr":"%s",
        "culCont":"<p>시설 소개</p>","culViewImg1":"https://example.test/culture.jpg"}]
        """
            .formatted(id, type, address),
        Instant.EPOCH);
  }

  @Test
  @DisplayName("레드테이블 목록을 식당 ID로 합쳐 적재하고 같은 원본의 재반영을 건너뛴다")
  void collectsAndAppliesRedtableWithoutRequeueingUnchangedRows() {
    // given
    RedtablePlaceDataSource redtable = mock(RedtablePlaceDataSource.class);
    when(redtable.sourceKey()).thenReturn(new SourceKey("REDTABLE", "seoul-restaurants"));
    String basic =
        """
        {"RSTR_ID":"001","RSTR_NM":"표본 식당","RSTR_RDNMADR":"서울특별시 종로구 예시로 1",
        "RSTR_LA":"37.57","RSTR_LO":"126.98","BSNS_LCNC_NM":"일반음식점"}
        """;
    String operations =
        """
        {"RSTR_ID":"001","BSNS_TM_CN":"11:00~15:00"}
        """;
    String firstImage =
        """
        {"RSTR_ID":"001","RSTR_IMG_URL":"https://example.test/a.jpg"}
        """;
    String secondImage =
        """
        {"RSTR_ID":"001","RSTR_IMG_URL":"https://example.test/b.jpg"}
        """;
    when(redtable.fetchPage(new SourcePageRequest(Component.BASIC, "", 1, Map.of())))
        .thenReturn(redtablePage("", 1, basic));
    when(redtable.fetchPage(new SourcePageRequest(Component.INTRODUCTION, "", 1, Map.of())))
        .thenReturn(redtablePage("", 1, operations));
    when(redtable.fetchPage(new SourcePageRequest(Component.IMAGES, "", 1, Map.of())))
        .thenReturn(redtablePage("v1:2", 2, firstImage), redtablePage("v1:2", 2, secondImage));
    when(redtable.fetchPage(new SourcePageRequest(Component.IMAGES, "v1:2", 1, Map.of())))
        .thenReturn(redtablePage("", 2, secondImage), redtablePage("", 2, firstImage));
    RedtableRawCollectionService redtableCollection =
        new RedtableRawCollectionService(redtable, redtableCommands, progress);

    // when
    int collected = redtableCollection.collect();
    PlaceIngestionResult first = ingestionService.ingestChanged("REDTABLE", 10);
    redtableCollection.collect();
    PlaceIngestionResult repeated = ingestionService.ingestChanged("REDTABLE", 10);

    // then
    assertThat(collected).isEqualTo(1);
    assertThat(first.stored()).isEqualTo(1);
    assertThat(repeated.total()).isZero();
    assertThat(jdbc.queryForObject("SELECT provider FROM place_source", String.class))
        .isEqualTo("REDTABLE");
    assertThat(
            jdbc.queryForObject("SELECT visitor_info ->> 'OPENING_HOURS' FROM place", String.class))
        .isEqualTo("11:00~15:00");
    assertThat(jdbc.queryForList("SELECT image_url FROM place_image", String.class))
        .containsExactlyInAnyOrder("https://example.test/a.jpg", "https://example.test/b.jpg");
  }

  @Test
  @DisplayName("레드테이블 목록 수집이 중단되면 기존 원본을 보존한다")
  void keepsPreviousRawWhenRedtableCollectionFails() {
    // given
    rawStore.saveSuccess("REDTABLE", "001", "{}", Instant.parse("2026-10-25T00:00:00Z"));
    RedtablePlaceDataSource redtable = mock(RedtablePlaceDataSource.class);
    when(redtable.fetchPage(new SourcePageRequest(Component.BASIC, "", 1, Map.of())))
        .thenReturn(redtablePage("", 1, "{\"RSTR_ID\":\"001\"}"));
    when(redtable.fetchPage(new SourcePageRequest(Component.INTRODUCTION, "", 1, Map.of())))
        .thenThrow(new PlaceSourceException(Reason.TRANSIENT));
    RedtableRawCollectionService redtableCollection =
        new RedtableRawCollectionService(redtable, redtableCommands, progress);

    // when / then
    assertThatThrownBy(redtableCollection::collect).isInstanceOf(PlaceSourceException.class);
    assertThat(
            jdbc.queryForObject(
                "SELECT CAST(payload AS text) FROM external_place_raw", String.class))
        .isEqualTo("{}");
  }

  private SourcePage redtablePage(String next, long total, String payload) {
    return new SourcePage(List.of(new SourceItem("001", payload)), next, total, Instant.EPOCH);
  }

  /**
   * 격리된 PostgreSQL 컨테이너의 접속 정보를 테스트 컨텍스트에 등록합니다.
   *
   * @param registry 테스트 DB 접속 속성을 등록할 Registry
   */
  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
  }

  /** 이전 테스트 데이터를 정리하고 지역 조회에 사용할 기준 행을 준비합니다. */
  @BeforeEach
  void fixtures() {
    // 이 연결은 테스트 전용 컨테이너이며 실행 환경의 사용자 DB 설정을 사용하지 않습니다.
    for (String table :
        List.of(
            "place_source_collection",
            "place_scrap",
            "place_member_like",
            "place_image",
            "region_place",
            "place_source",
            "external_place_raw",
            "place",
            "member",
            "region")) {
      jdbc.update("DELETE FROM " + table);
    }
    // 새 지역 스키마의 코드·이름으로 FK fixture를 준비합니다.
    regionId =
        jdbc.queryForObject(
            "INSERT INTO region (sido_code, sigungu_code, sido_name, sigungu_name) VALUES ('11', '110', '서울특별시', '종로구') RETURNING region_id",
            Integer.class);
    when(regions.findRegionId("11", "110")).thenReturn(Optional.of(regionId));
  }

  /** 신규 활성 장소·원천·지역 연결과 정제된 원본 이미지 URL을 함께 저장하는지 검증합니다. */
  @Test
  void createsActivePlaceSourceRegionAndOriginalImageUrls() {
    PlaceUpsertResult result = service.upsert(normalized("001", "공원", "소개"));

    assertThat(result.status()).isEqualTo(PlaceUpsertResult.Status.APPLIED);
    Map<String, Object> row =
        jdbc.queryForMap("SELECT * FROM place WHERE place_id = ?", result.placeId());
    assertThat(row.get("is_active")).isEqualTo(true);
    assertThat(row.get("is_deleted")).isEqualTo(false);
    assertThat(row.get("view_count")).isEqualTo(0);
    assertThat(row.get("description")).isEqualTo("소개");
    assertThat(row.get("visitor_info")).isNull();
    assertThat(count("place_source")).isEqualTo(1);
    assertThat(count("region_place")).isEqualTo(1);
    assertThat(
            jdbc.queryForList(
                "SELECT image_url FROM place_image WHERE place_id = ?",
                String.class,
                result.placeId()))
        .containsExactly("https://example.com/candidate.jpg");
    assertThat(count("external_place_raw")).isZero();
  }

  @Test
  @DisplayName("수동 표본 수집과 미리보기 후 재적재해도 장소 ID와 이미지가 유지된다")
  void manualSamplePreviewAndIngestionPreservePlaceAndImageOnRerun() {
    // given
    PlaceDataSource source = mock(PlaceDataSource.class);
    when(sources.get(new SourceKey("TOUR_API", "kor-service2"))).thenReturn(source);
    Instant collectedAt = Instant.parse("2026-10-25T00:00:00Z");
    String list =
        """
        {"contentid":"001","contenttypeid":"12","lclsSystm3":"VE030100","title":"공원",
         "addr1":"서울","mapy":"37.5","mapx":"127.1","lDongRegnCd":"11","lDongSignguCd":"110"}
        """;
    when(source.fetchPage(any()))
        .thenReturn(new SourcePage(List.of(new SourceItem("001", list)), "", 1, collectedAt));
    when(source.fetchComponent(any()))
        .thenAnswer(
            invocation -> {
              SourceComponentRequest request = invocation.getArgument(0);
              String payload =
                  switch (request.component()) {
                    case BASIC -> "[{\"contentid\":\"001\",\"title\":\"공원\"}]";
                    case INTRODUCTION -> "[{\"contentid\":\"001\"}]";
                    case IMAGES ->
                        "[{\"contentid\":\"001\",\"originimgurl\":\"https://example.com/park.jpg\"}]";
                  };
              return new SourceComponent("001", request.component(), payload, collectedAt);
            });
    PlaceJobLock lock = new PlaceJobLock(dataSource);
    TourApiCollectionPlanService plan =
        new TourApiCollectionPlanService(
            collection,
            new TourApiCollectionTargetQueryService(
                jdbc, new NationwideCollectionProperties(false, List.of())));
    DefaultApplicationArguments args = new DefaultApplicationArguments();
    TourApiRawCollectionRunner sample =
        new TourApiRawCollectionRunner(
            collection,
            new RawCollectionProperties(
                true, 3, RawCollectionProperties.Mode.SAMPLE, "11", "", "12", List.of()),
            normalization,
            plan,
            lock,
            Optional.empty());
    TourApiRawCollectionRunner preview =
        new TourApiRawCollectionRunner(
            collection,
            new RawCollectionProperties(
                true, 3, RawCollectionProperties.Mode.NORMALIZE, "11", "", "12", List.of()),
            normalization,
            plan,
            lock,
            Optional.empty());
    PlaceUpsertRunner upsert =
        new PlaceUpsertRunner(
            ingestionService,
            new PlaceUpsertProperties(true, true, 3, PlaceUpsertProperties.Mode.SAMPLE, "TOUR_API"),
            lock,
            false);

    // when
    sample.run(args);
    preview.run(args);
    String collectionStatus =
        jdbc.queryForObject("SELECT status FROM external_place_raw", String.class);
    List<Integer> placeIdsAfterPreview =
        jdbc.queryForList("SELECT place_id FROM place", Integer.class);
    upsert.run(args);
    Integer placeId = jdbc.queryForObject("SELECT place_id FROM place_source", Integer.class);
    upsert.run(args);

    // then
    assertThat(collectionStatus).isEqualTo("SUCCESS");
    assertThat(placeIdsAfterPreview).isEmpty();
    assertThat(jdbc.queryForList("SELECT place_id FROM place", Integer.class))
        .containsExactly(placeId);
    assertThat(jdbc.queryForList("SELECT image_url FROM place_image", String.class))
        .containsExactly("https://example.com/park.jpg");
  }

  /* 편의 시설 저장 */
  @Test
  @DisplayName("소개 정보를 저장하고 재적재 시 같은 장소의 값을 갱신한다")
  void storesVisitorInfoFromRawIntroductionAndUpdatesTheSamePlace() {
    // given
    successfulRaw("001", "VE030100", "110");
    jdbc.update(
        """
        UPDATE external_place_raw
        SET payload = jsonb_set(
            jsonb_set(payload, '{list,contenttypeid}', to_jsonb('12'::text)),
            '{intro,0,parking}', to_jsonb('가능<br>2시간 무료'::text))
        WHERE source_id = '001'
        """);

    // when
    PlaceIngestionResult first = ingestionService.ingestAllTourApi(10);

    // then
    assertThat(first.stored()).isEqualTo(1);
    Integer placeId = jdbc.queryForObject("SELECT place_id FROM place", Integer.class);
    String parkingSql = "SELECT visitor_info ->> 'PARKING' FROM place WHERE place_id = ?";
    assertThat(jdbc.queryForObject(parkingSql, String.class, placeId)).isEqualTo("가능\n2시간 무료");

    // given
    jdbc.update(
        """
        UPDATE external_place_raw
        SET payload = jsonb_set(payload, '{intro,0,parking}', to_jsonb('불가'::text))
        WHERE source_id = '001'
        """);
    // when
    PlaceIngestionResult updated = ingestionService.ingestAllTourApi(10);

    // then
    assertThat(updated.stored()).isEqualTo(1);
    assertThat(jdbc.queryForObject(parkingSql, String.class, placeId)).isEqualTo("불가");

    // given
    jdbc.update(
        """
        UPDATE external_place_raw
        SET payload = payload #- '{intro,0,parking}'
        WHERE source_id = '001'
        """);
    // when
    PlaceIngestionResult missing = ingestionService.ingestAllTourApi(10);

    // then
    assertThat(missing.stored()).isEqualTo(1);
    assertThat(jdbc.queryForObject(parkingSql, String.class, placeId)).isEqualTo("불가");
    assertThat(count("place")).isEqualTo(1);
  }

  /** 동일 원천을 재적재해도 장소·지역 연결과 최초 생성 시각이 유지되는지 검증합니다. */
  @Test
  void repeatedSourceKeepsOnePlaceAndOneRegionLinkAndSameCreationTime() {
    PlaceUpsertResult first = service.upsert(normalized("001", "공원", null));
    OffsetDateTime created =
        jdbc.queryForObject(
            "SELECT created_at FROM place WHERE place_id = ?",
            OffsetDateTime.class,
            first.placeId());
    List<Map<String, Object>> originalImages =
        jdbc.queryForList("SELECT * FROM place_image WHERE place_id = ?", first.placeId());

    PlaceUpsertResult second = service.upsert(normalized("001", "바뀐 이름", "소개 추가"));

    assertThat(second.placeId()).isEqualTo(first.placeId());
    assertThat(count("place")).isEqualTo(1);
    assertThat(count("place_source")).isEqualTo(1);
    assertThat(count("region_place")).isEqualTo(1);
    assertThat(jdbc.queryForList("SELECT * FROM place_image WHERE place_id = ?", first.placeId()))
        .isEqualTo(originalImages);
    assertThat(
            jdbc.queryForObject(
                "SELECT created_at FROM place WHERE place_id = ?",
                OffsetDateTime.class,
                first.placeId()))
        .isEqualTo(created);
    assertThat(
            jdbc.queryForObject(
                "SELECT description FROM place WHERE place_id = ?", String.class, first.placeId()))
        .isEqualTo("소개 추가");
  }

  /** 갱신 시 운영 상태와 누락된 소개 및 기존 사용자 관계를 보존하는지 검증합니다. */
  @Test
  void preservesOperationalStateDescriptionAndUserRelationsOnUpdate() {
    int id = service.upsert(normalized("001", "기존 이름", "기존 소개")).placeId();
    jdbc.update(
        "UPDATE place SET view_count = 17, is_active = false, is_deleted = true WHERE place_id = ?",
        id);
    jdbc.update(
        "INSERT INTO place_image (place_id, image_url) VALUES (?, 'https://example.com/manual.jpg')",
        id);
    jdbc.update(
        "INSERT INTO member (member_id, provider, nickname) VALUES ('fixture-member', 'KAKAO', 'fixture-nickname')");
    jdbc.update(
        "INSERT INTO place_member_like (place_id, member_id) VALUES (?, 'fixture-member')", id);
    jdbc.update(
        "INSERT INTO place_scrap (place_id, member_id, is_deleted) VALUES (?, 'fixture-member', false)",
        id);

    service.upsert(normalized("001", "새 이름", null));

    Map<String, Object> row = jdbc.queryForMap("SELECT * FROM place WHERE place_id = ?", id);
    assertThat(row.get("name")).isEqualTo("새 이름");
    assertThat(row.get("description")).isEqualTo("기존 소개");
    assertThat(row.get("view_count")).isEqualTo(17);
    assertThat(row.get("is_active")).isEqualTo(false);
    assertThat(row.get("is_deleted")).isEqualTo(true);
    assertThat(row.get("updated_at")).isNotNull();
    assertThat(
            jdbc.queryForList(
                "SELECT image_url FROM place_image ORDER BY place_image_id", String.class))
        .containsExactly("https://example.com/candidate.jpg", "https://example.com/manual.jpg");
    assertThat(count("place_member_like")).isEqualTo(1);
    assertThat(count("place_scrap")).isEqualTo(1);
  }

  /** 지역이 없으면 장소와 원천 연결을 생성하지 않는지 검증합니다. */
  @Test
  void missingRegionNeverCreatesPlaceOrMapping() {
    when(regions.findRegionId("11", "110")).thenReturn(Optional.empty());

    assertThat(service.upsert(normalized("001", "공원", null)).status())
        .isEqualTo(PlaceUpsertResult.Status.REGION_NOT_FOUND);

    assertThat(count("place")).isZero();
    assertThat(count("place_source")).isZero();
    assertThat(count("place_image")).isZero();
  }

  /** 지역 연결 실패 시 신규 장소와 원천 연결이 함께 롤백되는지 검증합니다. */
  @Test
  void newPlaceAndSourceAreRolledBackIfRegionLinkFails() {
    when(regions.findRegionId("11", "110")).thenReturn(Optional.of(regionId + 100000));

    assertThatThrownBy(() -> service.upsert(normalized("001", "공원", null)))
        .isInstanceOf(RuntimeException.class);

    assertThat(count("place")).isZero();
    assertThat(count("place_source")).isZero();
    assertThat(count("region_place")).isZero();
    assertThat(count("place_image")).isZero();
  }

  /** 새 지역 연결 실패 시 기존 장소의 필드 변경도 롤백되는지 검증합니다. */
  @Test
  void existingValuesAreRolledBackIfNewRegionLinkFails() {
    int id = service.upsert(normalized("001", "기존 이름", "기존 소개")).placeId();
    when(regions.findRegionId("11", "110")).thenReturn(Optional.of(regionId + 100000));

    assertThatThrownBy(() -> service.upsert(normalized("001", "바뀌면 안 되는 이름", "바뀌면 안 되는 소개")))
        .isInstanceOf(RuntimeException.class);

    Map<String, Object> row =
        jdbc.queryForMap("SELECT name, description FROM place WHERE place_id = ?", id);
    assertThat(row.get("name")).isEqualTo("기존 이름");
    assertThat(row.get("description")).isEqualTo("기존 소개");
    assertThat(count("place_source")).isEqualTo(1);
    assertThat(count("region_place")).isEqualTo(1);
  }

  /**
   * 동일 원천의 동시 첫 저장이 고아 장소나 중복 연결 없이 같은 장소를 반환하는지 검증합니다.
   *
   * @throws Exception 테스트 자원 준비 또는 비동기 실행에 실패할 때
   */
  @Test
  void concurrentFirstWritesReturnSamePlaceWithoutOrphansOrDuplicateLinks() throws Exception {
    PlaceNormalizationResult input = normalized("001", "공원", "소개");
    try (ExecutorService executor = Executors.newFixedThreadPool(4)) {
      List<Future<PlaceUpsertResult>> futures =
          IntStream.range(0, 8)
              .mapToObj(index -> executor.submit(() -> service.upsert(input)))
              .toList();
      HashSet<Integer> ids = new HashSet<Integer>();
      for (Future<PlaceUpsertResult> future : futures) {
        ids.add(future.get(30, TimeUnit.SECONDS).placeId());
      }
      assertThat(ids).hasSize(1);
    }
    assertThat(count("place")).isEqualTo(1);
    assertThat(count("place_source")).isEqualTo(1);
    assertThat(count("region_place")).isEqualTo(1);
    assertThat(count("place_image")).isEqualTo(1);
  }

  /** 이름·좌표가 같아도 다른 원천 ID를 자동 병합하지 않는지 검증합니다. */
  @Test
  void neverMergesDifferentSourceIdsByNameOrCoordinates() {
    int first = service.upsert(normalized("001", "같은 이름", null)).placeId();
    int second = service.upsert(normalized("002", "같은 이름", null)).placeId();

    assertThat(second).isNotEqualTo(first);
    assertThat(count("place")).isEqualTo(2);
    assertThat(count("place_image")).isEqualTo(2);
  }

  /** 원본 URL만 저장하고 반복 후보·재실행은 중복 추가하지 않으며 새 URL만 추가하는지 확인합니다. */
  @Test
  void appendsOnlyMissingOriginalUrlsAndKeepsExistingImageIdentityAndTimestamps() {
    Image a =
        new Image(
            "https://example.com/a.jpg",
            "https://example.com/a-small.jpg",
            "원천 이미지명",
            "001",
            "Type1");
    int placeId = service.upsert(withImages(normalized("001", "공원", null), a, a)).placeId();
    Map<String, Object> original =
        jdbc.queryForMap("SELECT * FROM place_image WHERE place_id = ?", placeId);
    Image b = image("https://example.com/b.jpg");

    service.upsert(withImages(normalized("001", "공원", null), a, b, b));
    service.upsert(withImages(normalized("001", "공원", null), b, a));

    assertThat(
            jdbc.queryForList(
                "SELECT image_url FROM place_image WHERE place_id = ? ORDER BY place_image_id",
                String.class,
                placeId))
        .containsExactly(a.url(), b.url());
    assertThat(
            jdbc.queryForMap(
                "SELECT * FROM place_image WHERE place_image_id = ?",
                original.get("place_image_id")))
        .isEqualTo(original);
  }

  /** 원천에서 이미지가 사라져도 운영자 이미지와 과거 원천 이미지 행을 삭제하지 않는지 확인합니다. */
  @Test
  void emptyImageListPreservesAllExistingImages() {
    int placeId = service.upsert(normalized("001", "공원", null)).placeId();
    jdbc.update(
        "INSERT INTO place_image (place_id, image_url) VALUES (?, 'https://example.com/manual.jpg')",
        placeId);
    List<Map<String, Object>> before =
        jdbc.queryForList(
            "SELECT * FROM place_image WHERE place_id = ? ORDER BY place_image_id", placeId);

    service.upsert(withImages(normalized("001", "변경 이름", null)));

    assertThat(
            jdbc.queryForList(
                "SELECT * FROM place_image WHERE place_id = ? ORDER BY place_image_id", placeId))
        .isEqualTo(before);
  }

  /** 기존 수동 이미지와 같은 URL은 새 행으로 복제하지 않고 갱신하지도 않는지 확인합니다. */
  @Test
  void existingManualUrlIsReusedWithoutChangingImageRow() {
    int placeId = service.upsert(withImages(normalized("001", "공원", null))).placeId();
    jdbc.update(
        "INSERT INTO place_image (place_id, image_url) VALUES (?, 'https://example.com/manual.jpg')",
        placeId);
    List<Map<String, Object>> before =
        jdbc.queryForList("SELECT * FROM place_image WHERE place_id = ?", placeId);

    service.upsert(
        withImages(normalized("001", "공원", null), image("https://example.com/manual.jpg")));

    assertThat(jdbc.queryForList("SELECT * FROM place_image WHERE place_id = ?", placeId))
        .isEqualTo(before);
  }

  /** 이미지 추가 중 DB 제약 실패가 나면 새 장소·원천·지역과 앞서 추가한 이미지도 함께 롤백되는지 확인합니다. */
  @Test
  void imageFailureRollsBackNewPlaceAndAllItsLinksAndImages() {
    Image invalid = image("https://example.com/" + "a".repeat(2048));

    assertThatThrownBy(
            () ->
                service.upsert(
                    withImages(
                        normalized("001", "공원", null),
                        image("https://example.com/valid.jpg"),
                        invalid)))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);

    assertThat(count("place")).isZero();
    assertThat(count("place_source")).isZero();
    assertThat(count("region_place")).isZero();
    assertThat(count("place_image")).isZero();
  }

  /** 기존 장소 갱신 중 이미지 저장 실패가 나도 기존 기본정보·이미지는 그대로 남는지 확인합니다. */
  @Test
  void imageFailureRollsBackPlaceUpdateAndNewImagesButPreservesExistingImages() {
    int placeId = service.upsert(normalized("001", "기존 이름", "기존 소개")).placeId();
    List<Map<String, Object>> before =
        jdbc.queryForList("SELECT * FROM place_image WHERE place_id = ?", placeId);

    assertThatThrownBy(
            () ->
                service.upsert(
                    withImages(
                        normalized("001", "새 이름", "새 소개"),
                        image("https://example.com/new.jpg"),
                        image("https://example.com/" + "a".repeat(2048)))))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);

    assertThat(jdbc.queryForMap("SELECT name, description FROM place WHERE place_id = ?", placeId))
        .containsEntry("name", "기존 이름")
        .containsEntry("description", "기존 소개");
    assertThat(jdbc.queryForList("SELECT * FROM place_image WHERE place_id = ?", placeId))
        .isEqualTo(before);
  }

  /** 빈 이미지 목록은 신규 장소 저장을 막지 않는지 확인합니다. */
  @Test
  void createsPlaceWithoutAnyImages() {
    PlaceUpsertResult result = service.upsert(withImages(normalized("001", "공원", null)));

    assertThat(result.status()).isEqualTo(PlaceUpsertResult.Status.APPLIED);
    assertThat(count("place")).isEqualTo(1);
    assertThat(count("place_image")).isZero();
  }

  /** 다른 시도의 같은 시군구 코드도 정확한 지역에 연결하고 음식점 분류로 저장하는지 확인합니다. */
  @Test
  void differentRegionAndContentTypeReuseExistingNormalizationAndStorage() {
    int busanRegionId =
        jdbc.queryForObject(
            "INSERT INTO region (sido_code, sigungu_code, sido_name, sigungu_name) VALUES ('26', '110', '부산광역시', '중구') RETURNING region_id",
            Integer.class);
    when(regions.findRegionId("26", "110")).thenReturn(Optional.of(busanRegionId));
    successfulRaw("busan-restaurant", "FD010100", "110");
    jdbc.update(
        "UPDATE external_place_raw SET payload = jsonb_set(jsonb_set(payload, '{list,lDongRegnCd}', '\"26\"'::jsonb), '{list,contenttypeid}', '\"39\"'::jsonb) WHERE source_id = 'busan-restaurant'");

    assertThat(ingestionService.ingestAllTourApi(10))
        .isEqualTo(new PlaceIngestionResult(1, 1, 0, 0, 0, 0));

    assertThat(jdbc.queryForObject("SELECT region_id FROM region_place", Integer.class))
        .isEqualTo(busanRegionId);
    assertThat(jdbc.queryForObject("SELECT category FROM place", String.class))
        .isEqualTo("RESTAURANT");
  }

  @Test
  @DisplayName("장소 저장 실패를 기록하고 재적재가 성공하면 반영 완료로 전환한다")
  void recordsFailureAfterRollbackCountsRepeatedFailureAndClearsOnSuccessfulRetry() {
    // given
    successfulRaw("001", "VE030100", "110");
    when(regions.findRegionId("11", "110")).thenReturn(Optional.of(regionId + 100000));
    List<String> before = collectionMetadata();

    // when
    PlaceIngestionResult first = ingestionService.ingestAllTourApi(10);
    Map<String, Object> initial = jdbc.queryForMap("SELECT * FROM place_ingestion_failure");
    PlaceIngestionResult retryFailed = ingestionService.retryFailedTourApi(10);
    Map<String, Object> repeated = jdbc.queryForMap("SELECT * FROM place_ingestion_failure");
    int placesBeforeRecovery = count("place");
    int sourcesBeforeRecovery = count("place_source");
    when(regions.findRegionId("11", "110")).thenReturn(Optional.of(regionId));
    PlaceIngestionResult recovered = ingestionService.retryFailedTourApi(10);

    // then
    assertThat(first.failed()).isEqualTo(1);
    assertThat(initial.get("error_code")).isEqualTo("DATA_INTEGRITY");
    assertThat(initial.get("failure_count")).isEqualTo(1);
    assertThat(placesBeforeRecovery).isZero();
    assertThat(sourcesBeforeRecovery).isZero();
    assertThat(retryFailed.failed()).isEqualTo(1);
    assertThat(repeated.get("place_ingestion_failure_id"))
        .isEqualTo(initial.get("place_ingestion_failure_id"));
    assertThat(repeated.get("failure_count")).isEqualTo(2);
    assertThat(repeated.get("created_at")).isEqualTo(initial.get("created_at"));

    assertThat(recovered).isEqualTo(new PlaceIngestionResult(1, 1, 0, 0, 0, 0));
    assertThat(count("place_ingestion_failure")).isZero();
    assertThat(count("place")).isEqualTo(1);
    assertThat(collectionMetadata()).isEqualTo(before);
    assertThat(jdbc.queryForObject("SELECT ingestion_status FROM external_place_raw", String.class))
        .isEqualTo("APPLIED");
    assertThat(ingestionService.retryFailedTourApi(10).total()).isZero();
  }

  /** 성공 시 목록이 삭제돼도 뒤의 실패까지 처리하고 실패 목록 밖의 새 원본은 적재하지 않는지 확인합니다. */
  @Test
  void retryUsesFailureKeysetAcrossDeletionsAndIgnoresUnfailedRaw() {
    for (int index = 1; index <= 5; index++) {
      successfulRaw(Integer.toString(index), "VE030100", "110");
    }
    when(regions.findRegionId("11", "110")).thenReturn(Optional.of(regionId + 100000));
    assertThat(ingestionService.ingestAllTourApi(2).failed()).isEqualTo(5);
    successfulRaw("not-failed", "VE030100", "110");
    when(regions.findRegionId("11", "110")).thenReturn(Optional.of(regionId));

    assertThat(ingestionService.retryFailedTourApi(2))
        .isEqualTo(new PlaceIngestionResult(5, 5, 0, 0, 0, 0));

    assertThat(count("place")).isEqualTo(5);
    assertThat(count("place_ingestion_failure")).isZero();
    assertThat(jdbc.queryForList("SELECT source_id FROM place_source", String.class))
        .doesNotContain("not-failed");
  }

  /** 일반 FULL 성공도 실패를 해소하고 검수·지역 보류는 새 저장 실패로 기록하지 않는지 확인합니다. */
  @Test
  void regularIngestionAlsoResolvesPendingFailureButDeferralsDoNotBecomeStorageFailures() {
    successfulRaw("001", "VE030100", "110");
    when(regions.findRegionId("11", "110")).thenReturn(Optional.of(regionId + 100000));
    ingestionService.ingestAllTourApi(10);
    when(regions.findRegionId("11", "110")).thenReturn(Optional.empty());
    assertThat(ingestionService.retryFailedTourApi(10).regionMissing()).isEqualTo(1);
    assertThat(
            jdbc.queryForObject("SELECT failure_count FROM place_ingestion_failure", Integer.class))
        .isEqualTo(1);
    when(regions.findRegionId("11", "110")).thenReturn(Optional.of(regionId));
    successfulRaw("review", "EX050800", "110");

    assertThat(ingestionService.ingestAllTourApi(10))
        .isEqualTo(new PlaceIngestionResult(2, 1, 0, 1, 0, 0));
    assertThat(count("place_ingestion_failure")).isZero();
  }

  /** 수집 FAILED 원본은 오래된 payload로 재적재하지 않으며 원본 삭제 시 실패 목록도 정리되는지 확인합니다. */
  @Test
  void retrySkipsCollectionFailedRawAndRawDeletionCascadesFailure() {
    successfulRaw("001", "VE030100", "110");
    long rawId =
        jdbc.queryForObject("SELECT external_place_raw_id FROM external_place_raw", Long.class);
    failureService.recordFailure(
        rawId, com.todayit.place.ingestion.service.PlaceIngestionFailureService.Code.DATA_ACCESS);
    rawStore.saveFailure("TOUR_API", "001", null, Reason.TRANSIENT);

    assertThat(ingestionService.retryFailedTourApi(10).total()).isZero();
    assertThat(count("place_ingestion_failure")).isEqualTo(1);
    jdbc.update("DELETE FROM external_place_raw WHERE external_place_raw_id = ?", rawId);
    assertThat(count("place_ingestion_failure")).isZero();
  }

  @Test
  @DisplayName("장소 저장을 롤백하면 반영 완료와 실패 기록 제거도 함께 롤백한다")
  void failureClearRollsBackWithPlaceTransaction() {
    // given
    successfulRaw("001", "VE030100", "110");
    long rawId =
        jdbc.queryForObject("SELECT external_place_raw_id FROM external_place_raw", Long.class);
    failureService.recordFailure(
        rawId, com.todayit.place.ingestion.service.PlaceIngestionFailureService.Code.DATA_ACCESS);
    PlaceNormalizationResult normal = normalized("001", "공원", null);
    PlaceNormalizationResult actual =
        new PlaceNormalizationResult(
            rawId,
            normal.provider(),
            normal.sourceId(),
            normal.status(),
            normal.reason(),
            normal.place());
    TransactionTemplate transaction = new TransactionTemplate(transactionManager);

    // when
    transaction.executeWithoutResult(
        status -> {
          service.upsert(actual);
          assertThat(count("place_ingestion_failure")).isZero();
          assertThat(
                  jdbc.queryForObject(
                      "SELECT ingestion_status FROM external_place_raw", String.class))
              .isEqualTo("APPLIED");
          status.setRollbackOnly();
        });

    // then
    assertThat(count("place")).isZero();
    assertThat(count("place_image")).isZero();
    assertThat(count("place_ingestion_failure")).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT ingestion_status FROM external_place_raw", String.class))
        .isEqualTo("PENDING");
  }

  /**
   * 서로 다른 원천이 같은 장소를 갱신해도 장소 행 잠금으로 이미지 URL 중복을 방지하는지 확인합니다.
   *
   * @throws Exception 동시 실행에 실패할 때
   */
  @Test
  void differentSourcesUpdatingSamePlaceConcurrentlyDoNotDuplicateImageUrls() throws Exception {
    int placeId = service.upsert(withImages(normalized("001", "공원", null))).placeId();
    jdbc.update(
        "INSERT INTO place_source (place_id, provider, source_id) VALUES (?, 'TOUR_API', '002')",
        placeId);
    try (ExecutorService executor = Executors.newFixedThreadPool(4)) {
      List<Future<PlaceUpsertResult>> futures =
          IntStream.range(0, 8)
              .mapToObj(
                  index ->
                      executor.submit(
                          () ->
                              service.upsert(
                                  withImages(
                                      normalized(index % 2 == 0 ? "001" : "002", "공원", null),
                                      image("https://example.com/shared.jpg")))))
              .toList();
      for (Future<PlaceUpsertResult> future : futures) {
        assertThat(future.get(30, TimeUnit.SECONDS).placeId()).isEqualTo(placeId);
      }
    }
    assertThat(count("place")).isEqualTo(1);
    assertThat(count("place_source")).isEqualTo(2);
    assertThat(count("place_image")).isEqualTo(1);
  }

  @Test
  @DisplayName("전체 적재를 반복해도 이미지 URL과 원본 수집 정보는 보존한다")
  void fullIngestionStoresOriginalImageUrlAndPreservesRawMetadataOnRerun() {
    // given
    successfulRaw("001", "VE030100", "110");
    String images =
        """
        [{"contentid":"001","originimgurl":"https://example.com/original.jpg","smallimageurl":"https://example.com/small.jpg",
          "imgname":"원천 이미지","serialnum":"0001","cpyrhtDivCd":"Type1"}]
        """;
    jdbc.update(
        "UPDATE external_place_raw SET payload = jsonb_set(payload, '{images}', CAST(? AS jsonb)) WHERE source_id = '001'",
        images);
    List<String> before = collectionMetadata();

    // when
    PlaceIngestionResult first = ingestionService.ingestAllTourApi(10);
    PlaceIngestionResult second = ingestionService.ingestAllTourApi(10);

    // then
    assertThat(first).isEqualTo(new PlaceIngestionResult(1, 1, 0, 0, 0, 0));
    assertThat(second).isEqualTo(first);
    assertThat(jdbc.queryForList("SELECT image_url FROM place_image", String.class))
        .containsExactly("https://example.com/original.jpg");
    assertThat(collectionMetadata()).isEqualTo(before);
  }

  /** Service 트랜잭션 없이 Repository를 직접 쓰는 호출을 거부하는지 검증합니다. */
  @Test
  void repositoryCannotWriteWithoutServiceTransaction() {
    assertThatThrownBy(
            () ->
                repository.upsert(
                    "TOUR_API", "001", regionId, normalized("001", "공원", null).place()))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThat(count("place")).isZero();
  }

  /** 원본을 보존하며 실패 건 롤백 후 다음 건을 저장하고 재실행 중복을 방지하는지 검증합니다. */
  @Test
  void ingestsSuccessfulRawBatchAndContinuesAfterIndividualRollbackWithoutChangingRawRows() {
    successfulRaw("001", "VE030100", "110");
    successfulRaw("002", "VE030100", "140");
    successfulRaw("003", "EX050800", "110");
    successfulRaw("004", "EV020200", "110");
    successfulRaw("005", "VE030100", "150");
    successfulRaw("006", "VE030100", "110");
    when(regions.findRegionId("11", "140")).thenReturn(Optional.empty());
    when(regions.findRegionId("11", "150")).thenReturn(Optional.of(regionId + 100000));
    rawStore.saveFailure("TOUR_API", "failed-raw", null, Reason.TRANSIENT);
    rawStore.saveSuccess("CULTURE", "other-provider", "{}", Instant.parse("2026-10-25T00:00:00Z"));
    List<Map<String, Object>> before =
        jdbc.queryForList(
            "SELECT provider, source_id, payload::text, status, error_code, collected_at, updated_at FROM external_place_raw ORDER BY external_place_raw_id");

    PlaceIngestionResult first = ingestionService.ingestTourApi(10);
    PlaceIngestionResult second = ingestionService.ingestTourApi(10);

    assertThat(first).isEqualTo(new PlaceIngestionResult(6, 2, 1, 1, 1, 1));
    assertThat(second).isEqualTo(first);
    assertThat(count("place")).isEqualTo(2);
    assertThat(count("place_source")).isEqualTo(2);
    assertThat(count("region_place")).isEqualTo(2);
    assertThat(
            jdbc.queryForList(
                "SELECT source_id FROM place_source ORDER BY source_id", String.class))
        .containsExactly("001", "006");
    assertThat(
            jdbc.queryForList(
                "SELECT provider, source_id, payload::text, status, error_code, collected_at, updated_at FROM external_place_raw ORDER BY external_place_raw_id"))
        .isEqualTo(before);
  }

  /** 전체 적재를 하나의 외부 트랜잭션으로 감싸는 호출을 거부하는지 검증합니다. */
  @Test
  void ingestionCannotAccidentallyWrapAllPlacesInOneTransaction() {
    TransactionTemplate transaction = new TransactionTemplate(transactionManager);

    assertThatThrownBy(
            () -> transaction.executeWithoutResult(status -> ingestionService.ingestTourApi(10)))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(
            () -> transaction.executeWithoutResult(status -> ingestionService.ingestAllTourApi(10)))
        .isInstanceOf(IllegalTransactionStateException.class);

    assertThat(count("place")).isZero();
  }

  @Test
  @DisplayName("전체 적재는 보류 묶음을 지나 순회하고 재실행해도 장소를 중복 저장하지 않는다")
  void fullIngestionTraversesBeyondFirstTenRowsWithoutChangingRawOrDuplicatingPlaces() {
    // given
    for (int index = 1; index <= 25; index++) {
      String category = index <= 12 ? "EX050800" : index == 13 ? "EV020200" : "VE030100";
      String region = index == 14 ? "140" : index == 15 ? "150" : "110";
      successfulRaw(Integer.toString(index), category, region);
      if (index == 8) {
        rawStore.saveFailure("TOUR_API", "failed", null, Reason.TRANSIENT);
        rawStore.saveSuccess("CULTURE", "other", "{}", Instant.parse("2026-10-25T00:00:00Z"));
      }
    }
    when(regions.findRegionId("11", "140")).thenReturn(Optional.empty());
    when(regions.findRegionId("11", "150")).thenReturn(Optional.of(regionId + 100000));
    List<String> before = collectionMetadata();

    // when
    PlaceIngestionResult first = ingestionService.ingestAllTourApi(4);
    PlaceIngestionResult second = ingestionService.ingestAllTourApi(4);

    // then
    assertThat(first).isEqualTo(new PlaceIngestionResult(25, 10, 1, 12, 1, 1));
    assertThat(second).isEqualTo(first);
    assertThat(count("place")).isEqualTo(10);
    assertThat(count("place_source")).isEqualTo(10);
    assertThat(count("region_place")).isEqualTo(10);
    assertThat(
            jdbc.queryForList(
                "SELECT source_id FROM place_source ORDER BY source_id", String.class))
        .containsExactlyElementsOf(
            IntStream.rangeClosed(16, 25).mapToObj(Integer::toString).toList());
    assertThat(collectionMetadata()).isEqualTo(before);
  }

  @Test
  @DisplayName("증분 적재는 이전 성공 원본과 새 원본을 처리하고 완료·검수 건을 다시 읽지 않는다")
  void incrementallyIngestsOnlyPendingRaw() {
    // given
    successfulRaw("001", "VE030100", "110");
    successfulRaw("review", "EX050800", "110");

    // when
    PlaceIngestionResult first = ingestionService.ingestChangedTourApi(1);
    successfulRaw("002", "VE030100", "110");
    PlaceIngestionResult second = ingestionService.ingestChangedTourApi(1);

    // then
    assertThat(first).isEqualTo(new PlaceIngestionResult(2, 1, 0, 1, 0, 0));
    assertThat(second).isEqualTo(new PlaceIngestionResult(1, 1, 0, 0, 0, 0));
    assertThat(count("place")).isEqualTo(2);
    assertThat(
            jdbc.queryForList(
                "SELECT ingestion_status FROM external_place_raw ORDER BY source_id", String.class))
        .containsExactly("APPLIED", "APPLIED", "REVIEW_REQUIRED");
  }

  @Test
  @DisplayName("지역을 등록하면 원본 변경 없이 다음 증분 적재에서 반영한다")
  void incrementalIngestionRetriesPreviouslyMissingRegion() {
    // given
    successfulRaw("001", "VE030100", "110");
    when(regions.findRegionId("11", "110")).thenReturn(Optional.empty(), Optional.of(regionId));

    // when
    PlaceIngestionResult deferred = ingestionService.ingestChangedTourApi(1);
    String deferredStatus =
        jdbc.queryForObject("SELECT ingestion_status FROM external_place_raw", String.class);
    PlaceIngestionResult resumed = ingestionService.ingestChangedTourApi(1);

    // then
    assertThat(deferred).isEqualTo(new PlaceIngestionResult(1, 0, 0, 0, 1, 0));
    assertThat(deferredStatus).isEqualTo("REGION_NOT_FOUND");
    assertThat(resumed).isEqualTo(new PlaceIngestionResult(1, 1, 0, 0, 0, 0));
    assertThat(jdbc.queryForObject("SELECT ingestion_status FROM external_place_raw", String.class))
        .isEqualTo("APPLIED");
    assertThat(count("place")).isEqualTo(1);
  }

  private List<String> collectionMetadata() {
    return jdbc.queryForList(
        """
        SELECT (to_jsonb(raw) - 'ingestion_status')::text
        FROM external_place_raw raw ORDER BY external_place_raw_id
        """,
        String.class);
  }

  /** PostgreSQL의 실제 지역 조회와 소개 정제를 거쳐 저장하고 미등록 지역은 보류하는지 확인합니다. */
  @Test
  void ingestsWithDatabaseRegionLookupAndPreservesNormalizedDescription() {
    DatabasePlaceRegionQueryService lookup = new DatabasePlaceRegionQueryService(jdbc);
    when(regions.findRegionId("11", "110")).thenAnswer(call -> lookup.findRegionId("11", "110"));
    when(regions.findRegionId("11", "140")).thenAnswer(call -> lookup.findRegionId("11", "140"));
    successfulRaw("001", "VE030100", "110");
    successfulRaw("002", "VE030100", "140");
    jdbc.update(
        "UPDATE external_place_raw SET payload = jsonb_set(payload, '{common,0,overview}', to_jsonb(CAST(? AS text))) WHERE source_id = ?",
        "<p>장소 소개 &amp; 안내</p>",
        "001");

    PlaceIngestionResult result = ingestionService.ingestTourApi(10);

    assertThat(result).isEqualTo(new PlaceIngestionResult(2, 1, 0, 0, 1, 0));
    assertThat(jdbc.queryForObject("SELECT description FROM place", String.class))
        .isEqualTo("장소 소개 & 안내");
    assertThat(count("region_place")).isEqualTo(1);
  }

  /** 유일 제약을 미룬 지역에 중복이 있으면 장소를 저장하지 않고 다음 정상 지역을 처리하는지 확인합니다. */
  @Test
  void duplicateDatabaseRegionFailsOnePlaceAndContinuesWithNextRegion() {
    jdbc.update(
        "INSERT INTO region (sido_code, sigungu_code, sido_name, sigungu_name) VALUES ('11', '110', '서울특별시', '종로구'), ('11', '140', '서울특별시', '중구')");
    DatabasePlaceRegionQueryService lookup = new DatabasePlaceRegionQueryService(jdbc);
    when(regions.findRegionId("11", "110")).thenAnswer(call -> lookup.findRegionId("11", "110"));
    when(regions.findRegionId("11", "140")).thenAnswer(call -> lookup.findRegionId("11", "140"));
    successfulRaw("001", "VE030100", "110");
    successfulRaw("002", "VE030100", "140");

    PlaceIngestionResult result = ingestionService.ingestTourApi(10);

    assertThat(result).isEqualTo(new PlaceIngestionResult(2, 1, 0, 0, 0, 1));
    assertThat(jdbc.queryForList("SELECT source_id FROM place_source", String.class))
        .containsExactly("002");
    assertThat(count("place")).isEqualTo(1);
  }

  /**
   * 분류와 지역 코드가 지정된 성공 원본을 테스트 DB에 준비합니다.
   *
   * @param sourceId 공급원 장소 ID
   * @param categoryCode 원천 소분류 코드
   * @param sigunguCode 시군구 코드
   */
  private void successfulRaw(String sourceId, String categoryCode, String sigunguCode) {
    String payload =
        """
        {"list":{"contentid":"%s","lclsSystm3":"%s","title":"공원","addr1":"서울","mapy":"37.5","mapx":"127.1","lDongRegnCd":"11","lDongSignguCd":"%s"},
        "common":[{"contentid":"%s"}],"intro":[{"contentid":"%s"}],"images":[]}
        """
            .formatted(sourceId, categoryCode, sigunguCode, sourceId, sourceId);
    rawStore.saveSuccess("TOUR_API", sourceId, payload, Instant.parse("2026-10-25T00:00:00Z"));
  }

  /**
   * 저장 검증에 사용할 정상 정제 결과를 생성합니다.
   *
   * @param sourceId 공급원 장소 ID
   * @param name 정제할 장소명
   * @param description 정제된 일반 텍스트 소개
   * @return 지정한 장소명과 소개를 포함하는 정상 정제 결과
   */
  private PlaceNormalizationResult normalized(String sourceId, String name, String description) {
    NormalizedPlace place =
        new NormalizedPlace(
            name,
            "서울 종로구",
            new BigDecimal("37.5"),
            new BigDecimal("127.1"),
            Category.NATURE_WALK,
            "11",
            "110",
            "VE030100",
            description,
            Map.of(),
            List.of(new Image("https://example.com/candidate.jpg", null, null, null, null)));
    return new PlaceNormalizationResult(1, "TOUR_API", sourceId, Status.NORMALIZED, null, place);
  }

  /**
   * 저장 경계의 이미지 목록을 지정합니다. 실패 테스트는 정제 경계를 우회해 DB 오류를 유발합니다.
   *
   * @param result 정상 정제 결과
   * @param images 저장할 원본 이미지
   * @return 이미지 목록을 교체한 불변 결과
   */
  private PlaceNormalizationResult withImages(PlaceNormalizationResult result, Image... images) {
    NormalizedPlace place = result.place();
    NormalizedPlace changed =
        new NormalizedPlace(
            place.name(),
            place.address(),
            place.latitude(),
            place.longitude(),
            place.category(),
            place.sidoCode(),
            place.sigunguCode(),
            place.sourceCategoryCode(),
            place.description(),
            place.introduction(),
            List.of(images));
    return new PlaceNormalizationResult(
        result.rawId(),
        result.provider(),
        result.sourceId(),
        result.status(),
        result.reason(),
        changed);
  }

  /**
   * URL 저장만 검증할 원천 이미지를 만듭니다.
   *
   * @param url 원본 이미지 URL
   * @return 기타 메타데이터가 없는 이미지
   */
  private Image image(String url) {
    return new Image(url, null, null, null, null);
  }

  /**
   * 검증 대상 테이블 또는 조회문의 행 수를 반환합니다.
   *
   * @param table 행 수를 확인할 테스트 테이블
   * @return 조회한 행 수
   */
  private int count(String table) {
    return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
  }
}
