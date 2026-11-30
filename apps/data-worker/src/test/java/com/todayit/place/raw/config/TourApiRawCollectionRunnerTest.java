package com.todayit.place.raw.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.todayit.place.ingestion.batch.PlaceCollectionBatchService;
import com.todayit.place.ingestion.batch.PlaceCollectionBatchService.Result;
import com.todayit.place.ingestion.service.PlaceJobLock;
import com.todayit.place.raw.config.RawCollectionProperties.Mode;
import com.todayit.place.raw.config.RawCollectionProperties.Target;
import com.todayit.place.raw.service.PlaceNormalizationQueryService;
import com.todayit.place.raw.service.TourApiCollectionPlanService;
import com.todayit.place.raw.service.TourApiCollectionTargetQueryService;
import com.todayit.place.raw.service.TourApiRawCollectionService;
import com.todayit.place.raw.service.command.TourApiCollectionScope;
import com.todayit.place.raw.service.model.RawCollectionResult;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

/** 수집·재수집·정제 실행 모드와 명시적 실행 조건을 검증합니다. */
class TourApiRawCollectionRunnerTest {

  private final PlaceJobLock lock = mock(PlaceJobLock.class);
  private final PlaceCollectionBatchService batch = mock(PlaceCollectionBatchService.class);

  @BeforeEach
  void acquireLock() {
    when(lock.runIfAvailable(any()))
        .thenAnswer(
            invocation -> {
              invocation.<Runnable>getArgument(0).run();
              return true;
            });
  }

  /**
   * DB를 조회하지 않는 기존 수동 범위 해석기를 만듭니다.
   *
   * @return 전국 수집이 꺼진 범위 조회 서비스
   */
  private TourApiCollectionTargetQueryService manualTargets() {
    return new TourApiCollectionTargetQueryService(
        new JdbcTemplate(), new NationwideCollectionProperties(false, List.of()));
  }

  /** 명시적으로 활성화한 경우에만 수집 Runner가 등록되는지 검증합니다. */
  @Test
  void collectionRequiresExplicitOptIn() {
    new ApplicationContextRunner()
        .withUserConfiguration(TourApiRawCollectionRunner.class, TourApiCollectionPlanService.class)
        .run(context -> assertThat(context).doesNotHaveBean(TourApiRawCollectionRunner.class));
  }

  @Test
  @DisplayName("수집 기본값을 바인딩하고 초기화 중에는 수집하지 않는다")
  void enabledRunnerBindsDefaultLimitWithoutStartingCollectionOnBeanCreation() {
    // given
    ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(
                TourApiRawCollectionRunner.class, TourApiCollectionPlanService.class)
            .withBean(
                TourApiRawCollectionService.class, () -> mock(TourApiRawCollectionService.class))
            .withBean(PlaceJobLock.class, () -> lock)
            .withBean(
                TourApiCollectionTargetQueryService.class,
                () -> mock(TourApiCollectionTargetQueryService.class))
            .withBean(
                PlaceNormalizationQueryService.class,
                () -> mock(PlaceNormalizationQueryService.class))
            .withPropertyValues("todayit.place.collection.enabled=true");

    // when
    contextRunner.run(
        context -> {
          // then
          assertThat(context).hasSingleBean(TourApiRawCollectionRunner.class);
          assertThat(context.getBean(RawCollectionProperties.class).limit()).isEqualTo(10);
          assertThat(context.getBean(RawCollectionProperties.class).toScope())
              .isEqualTo(TourApiCollectionScope.seoulAttractions());
          assertThat(context.getBean(RawCollectionProperties.class).mode()).isEqualTo(Mode.SAMPLE);
          org.mockito.Mockito.verifyNoInteractions(
              context.getBean(TourApiRawCollectionService.class));
        });
  }

  /** 일부 원본 수집 실패가 있으면 명시적 실행도 실패하는지 검증합니다. */
  @Test
  void partialFailureMakesExplicitExecutionFail() {
    TourApiRawCollectionService service = mock(TourApiRawCollectionService.class);
    when(service.collectSample(10, TourApiCollectionScope.seoulAttractions()))
        .thenReturn(new RawCollectionResult(2, 1, 1));
    TourApiRawCollectionRunner runner = runner(service, Mode.SAMPLE);

    assertThatThrownBy(() -> runner.run(new DefaultApplicationArguments()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("succeeded=1, failed=1");
  }

  /** 재수집 모드가 신규 표본 수집을 호출하지 않는지 검증합니다. */
  @Test
  void retryModeDoesNotRunSampleCollection() {
    TourApiRawCollectionService service = mock(TourApiRawCollectionService.class);
    when(service.retryFailed(10)).thenReturn(new RawCollectionResult(1, 1, 0));
    TourApiRawCollectionRunner runner = runner(service, Mode.RETRY_FAILED);

    runner.run(new DefaultApplicationArguments());

    org.mockito.Mockito.verify(service).retryFailed(10);
    org.mockito.Mockito.verify(service, org.mockito.Mockito.never())
        .collectSample(
            org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.any(TourApiCollectionScope.class));
  }

  /** 재수집 대상이 없으면 정상 종료하는지 검증합니다. */
  @Test
  void retryModeWithNoTargetsCompletesNormally() {
    TourApiRawCollectionService service = mock(TourApiRawCollectionService.class);
    when(service.retryFailed(10)).thenReturn(new RawCollectionResult(0, 0, 0));
    TourApiRawCollectionRunner runner = runner(service, Mode.RETRY_FAILED);

    runner.run(new DefaultApplicationArguments());
  }

  /** 원본 재수집 실패가 실행 실패로 전파되는지 검증합니다. */
  @Test
  void retryFailureMakesExecutionFail() {
    TourApiRawCollectionService service = mock(TourApiRawCollectionService.class);
    when(service.retryFailed(10)).thenReturn(new RawCollectionResult(1, 0, 1));
    TourApiRawCollectionRunner runner = runner(service, Mode.RETRY_FAILED);

    assertThatThrownBy(() -> runner.run(new DefaultApplicationArguments()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("failed=1");
  }

  @Test
  @DisplayName("명시한 재수집 모드를 설정에서 읽는다")
  void retryModeBindsFromExplicitConfiguration() {
    // given
    ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(
                TourApiRawCollectionRunner.class, TourApiCollectionPlanService.class)
            .withBean(PlaceJobLock.class, () -> lock)
            .withBean(TourApiCollectionTargetQueryService.class, this::manualTargets)
            .withBean(
                TourApiRawCollectionService.class, () -> mock(TourApiRawCollectionService.class))
            .withBean(
                PlaceNormalizationQueryService.class,
                () -> mock(PlaceNormalizationQueryService.class))
            .withPropertyValues(
                "todayit.place.collection.enabled=true",
                "todayit.place.collection.mode=RETRY_FAILED");

    // when
    contextRunner.run(
        context -> {
          // then
          assertThat(context.getBean(RawCollectionProperties.class).mode())
              .isEqualTo(Mode.RETRY_FAILED);
        });
  }

  @Test
  @DisplayName("정제 미리보기는 잠금 없이 읽기 전용으로 실행한다")
  void normalizationModeOnlyCallsReadOnlyPreview() {
    // given
    TourApiRawCollectionService collection = mock(TourApiRawCollectionService.class);
    PlaceNormalizationQueryService normalization = mock(PlaceNormalizationQueryService.class);
    TourApiRawCollectionRunner runner =
        new TourApiRawCollectionRunner(
            collection,
            new RawCollectionProperties(true, 10, Mode.NORMALIZE, "11", "", "12", List.of()),
            normalization,
            new TourApiCollectionPlanService(collection, manualTargets()),
            lock,
            Optional.of(batch));

    // when
    runner.run(new DefaultApplicationArguments());

    // then
    org.mockito.Mockito.verify(normalization).previewTourApi(10);
    org.mockito.Mockito.verifyNoInteractions(collection, lock);
  }

  @Test
  @DisplayName("다른 장소 작업이 잠금을 잡고 있으면 수동 수집을 생략한다")
  void skipsManualCollectionWhenJobLockIsHeld() {
    // given
    TourApiRawCollectionService service = mock(TourApiRawCollectionService.class);
    org.mockito.Mockito.doReturn(false).when(lock).runIfAvailable(any());
    TourApiRawCollectionRunner runner = runner(service, Mode.SAMPLE);

    // when
    runner.run(new DefaultApplicationArguments());

    // then
    verify(lock).runIfAvailable(any());
    org.mockito.Mockito.verifyNoInteractions(service);
  }

  /**
   * 지정한 실행 모드로 수집 Runner를 생성합니다.
   *
   * @param service 테스트에서 사용할 수집 서비스
   * @param mode 검증할 실행 모드
   * @return 지정한 모드로 최대 10건을 처리하는 수집 Runner
   */
  private TourApiRawCollectionRunner runner(TourApiRawCollectionService service, Mode mode) {
    return new TourApiRawCollectionRunner(
        service,
        new RawCollectionProperties(true, 10, mode, "11", "", "12", List.of()),
        mock(PlaceNormalizationQueryService.class),
        new TourApiCollectionPlanService(service, manualTargets()),
        lock,
        Optional.of(batch));
  }

  @Test
  @DisplayName("수동 전체 수집 배치가 부분 실패하면 실행 실패로 처리한다")
  void fullModeRunsAllPagesAndFailsOnIndividualCollectionFailure() {
    // given
    TourApiRawCollectionService service = mock(TourApiRawCollectionService.class);
    List<TourApiCollectionScope> scopes = List.of(TourApiCollectionScope.seoulAttractions());
    when(batch.run(scopes, 10, null))
        .thenReturn(new Result(new RawCollectionResult(25, 24, 1), null, "PARTIAL_FAILURE"));

    // when
    Throwable failure =
        catchThrowable(() -> runner(service, Mode.FULL).run(new DefaultApplicationArguments()));

    // then
    assertThat(failure)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("PARTIAL_FAILURE");
    verify(batch).run(scopes, 10, null);
  }

  @Test
  @DisplayName("설정한 시군구와 관광타입을 전체 수집에 전달한다")
  void bindsDistrictAndTypeAndPassesSelectedScopeToFullCollection() {
    // given
    TourApiRawCollectionService service = mock(TourApiRawCollectionService.class);
    TourApiCollectionScope scope = new TourApiCollectionScope("26", "110", "39");
    when(batch.run(List.of(scope), 10, null))
        .thenReturn(new Result(new RawCollectionResult(1, 1, 0), null, null));
    ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(
                TourApiRawCollectionRunner.class, TourApiCollectionPlanService.class)
            .withBean(TourApiRawCollectionService.class, () -> service)
            .withBean(PlaceCollectionBatchService.class, () -> batch)
            .withBean(PlaceJobLock.class, () -> lock)
            .withBean(TourApiCollectionTargetQueryService.class, this::manualTargets)
            .withBean(
                PlaceNormalizationQueryService.class,
                () -> mock(PlaceNormalizationQueryService.class))
            .withPropertyValues(
                "todayit.place.collection.enabled=true",
                "todayit.place.collection.mode=FULL",
                "todayit.place.collection.sido-code=26",
                "todayit.place.collection.sigungu-code=110",
                "todayit.place.collection.content-type-id=39");

    // when
    contextRunner.run(
        context ->
            context
                .getBean(TourApiRawCollectionRunner.class)
                .run(new DefaultApplicationArguments()));

    // then
    verify(batch).run(List.of(scope), 10, null);
  }

  @Test
  @DisplayName("수집 범위가 잘못되면 외부 조회 전에 거부한다")
  void invalidScopeDoesNotStartExternalCollection() {
    // given
    TourApiRawCollectionService service = mock(TourApiRawCollectionService.class);
    TourApiRawCollectionRunner runner =
        new TourApiRawCollectionRunner(
            service,
            new RawCollectionProperties(true, 10, Mode.SAMPLE, "", "110", "39", List.of()),
            mock(PlaceNormalizationQueryService.class),
            new TourApiCollectionPlanService(service, manualTargets()),
            lock,
            Optional.of(batch));

    // when
    Throwable failure = catchThrowable(() -> runner.run(new DefaultApplicationArguments()));

    // then
    assertThat(failure).isInstanceOf(IllegalArgumentException.class);
    org.mockito.Mockito.verifyNoInteractions(service);
  }

  @Test
  @DisplayName("수집 대상 목록을 설정 순서대로 사용한다")
  void targetListOverridesSingleSettingsAndRunsInConfiguredOrder() {
    // given
    TourApiRawCollectionService service = mock(TourApiRawCollectionService.class);
    TourApiCollectionScope first = new TourApiCollectionScope("26", "110", "39");
    TourApiCollectionScope second = new TourApiCollectionScope("11", "", "14");
    when(batch.run(List.of(first, second), 10, null))
        .thenReturn(new Result(new RawCollectionResult(3, 3, 0), null, null));
    ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(
                TourApiRawCollectionRunner.class, TourApiCollectionPlanService.class)
            .withBean(TourApiRawCollectionService.class, () -> service)
            .withBean(PlaceCollectionBatchService.class, () -> batch)
            .withBean(PlaceJobLock.class, () -> lock)
            .withBean(TourApiCollectionTargetQueryService.class, this::manualTargets)
            .withBean(
                PlaceNormalizationQueryService.class,
                () -> mock(PlaceNormalizationQueryService.class))
            .withPropertyValues(
                "todayit.place.collection.enabled=true",
                "todayit.place.collection.mode=FULL",
                "todayit.place.collection.sido-code=invalid",
                "todayit.place.collection.targets[0].sido-code=26",
                "todayit.place.collection.targets[0].sigungu-code=110",
                "todayit.place.collection.targets[0].content-type-id=39",
                "todayit.place.collection.targets[1].sido-code=11",
                "todayit.place.collection.targets[1].content-type-id=14");

    // when
    contextRunner.run(
        context -> {
          List<TourApiCollectionScope> scopes =
              context.getBean(RawCollectionProperties.class).toScopes();
          context.getBean(TourApiRawCollectionRunner.class).run(new DefaultApplicationArguments());

          // then
          assertThat(scopes).containsExactly(first, second);
          verify(batch).run(List.of(first, second), 10, null);
          org.mockito.Mockito.verifyNoInteractions(service);
        });
  }

  @Test
  @DisplayName("잘못된 후속 범위와 중복 범위를 외부 조회 전에 거부한다")
  void invalidLaterTargetAndDuplicateAreRejectedBeforeFirstExternalCall() {
    // given
    TourApiRawCollectionService service = mock(TourApiRawCollectionService.class);
    Target valid = new RawCollectionProperties.Target("26", "110", "39");
    Target invalid = new RawCollectionProperties.Target("11", "", "invalid");
    for (List<Target> targets : List.of(List.of(valid, invalid), List.of(valid, valid))) {
      RawCollectionProperties properties =
          new RawCollectionProperties(true, 10, Mode.FULL, "11", "", "12", targets);
      TourApiRawCollectionRunner runner =
          new TourApiRawCollectionRunner(
              service,
              properties,
              mock(PlaceNormalizationQueryService.class),
              new TourApiCollectionPlanService(service, manualTargets()),
              lock,
              Optional.of(batch));

      // when
      Throwable failure = catchThrowable(() -> runner.run(new DefaultApplicationArguments()));

      // then
      assertThat(failure).isInstanceOf(IllegalArgumentException.class);
      org.mockito.Mockito.verifyNoInteractions(service, batch);
    }
  }
}
