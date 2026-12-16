package com.todayit.place.ingestion.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.todayit.place.ingestion.service.PlaceIngestionService;
import com.todayit.place.ingestion.service.PlaceJobLock;
import com.todayit.place.ingestion.service.model.PlaceIngestionResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** 적재 실행 스위치와 동시 실행 차단 및 종료 결과를 검증합니다. */
class PlaceUpsertRunnerTest {

  private final PlaceJobLock lock = mock(PlaceJobLock.class);

  @BeforeEach
  void acquireLock() {
    when(lock.runIfAvailable(any()))
        .thenAnswer(
            invocation -> {
              invocation.<Runnable>getArgument(0).run();
              return true;
            });
  }

  /** 명시적 실행 스위치 없이 적재 Runner가 등록되지 않는지 검증합니다. */
  @Test
  void noRunnerWithoutExplicitRunSwitch() {
    new ApplicationContextRunner()
        .withUserConfiguration(PlaceUpsertRunner.class)
        .withPropertyValues("todayit.place.upsert.enabled=true")
        .run(context -> assertThat(context).doesNotHaveBean(PlaceUpsertRunner.class));
  }

  @Test
  @DisplayName("두 적재 플래그가 켜지면 설정을 바인딩하고 초기화 중에는 저장하지 않는다")
  void bothFlagsBindDefaultsButBeanCreationDoesNotWrite() {
    // given
    PlaceIngestionService service = mock(PlaceIngestionService.class);
    ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(PlaceUpsertRunner.class)
            .withBean(PlaceIngestionService.class, () -> service)
            .withBean(PlaceJobLock.class, () -> lock)
            .withPropertyValues(
                "todayit.place.upsert.enabled=true", "todayit.place.upsert.run-enabled=true");

    // when
    contextRunner.run(
        context -> {
          // then
          assertThat(context).hasSingleBean(PlaceUpsertRunner.class);
          PlaceUpsertProperties properties = context.getBean(PlaceUpsertProperties.class);
          assertThat(properties.enabled()).isTrue();
          assertThat(properties.runEnabled()).isTrue();
          assertThat(properties.limit()).isEqualTo(10);
          assertThat(properties.mode()).isEqualTo(PlaceUpsertProperties.Mode.SAMPLE);
          assertThat(properties.provider()).isEqualTo("TOUR_API");
          verifyNoInteractions(service);
        });
  }

  @Test
  @DisplayName("저장 기능 없이 적재 실행만 켜면 시작이 실패한다")
  void runSwitchWithoutWriteFeatureFailsBeforeExecution() {
    // given
    PlaceIngestionService service = mock(PlaceIngestionService.class);
    ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(PlaceUpsertRunner.class)
            .withBean(PlaceIngestionService.class, () -> service)
            .withBean(PlaceJobLock.class, () -> lock)
            .withPropertyValues("todayit.place.upsert.run-enabled=true");

    // when
    contextRunner.run(
        context -> {
          // then
          assertThat(context).hasFailed();
          verifyNoInteractions(service);
        });
  }

  @Test
  @DisplayName("수동 수집과 적재를 함께 켜면 시작이 실패한다")
  void rejectsSimultaneouslyEnabledRawRunnerDuringContextInitialization() {
    // given
    PlaceIngestionService service = mock(PlaceIngestionService.class);
    ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(PlaceUpsertRunner.class)
            .withBean(PlaceIngestionService.class, () -> service)
            .withBean(PlaceJobLock.class, () -> lock)
            .withPropertyValues(
                "todayit.place.upsert.enabled=true",
                "todayit.place.upsert.run-enabled=true",
                "todayit.place.collection.enabled=true");

    // when
    contextRunner.run(
        context -> {
          // then
          assertThat(context).hasFailed();
          verifyNoInteractions(service);
        });
  }

  @Test
  @DisplayName("표본 적재에서 일부 저장이 실패하면 실행 실패로 보고한다")
  void writesOnlyWhenRunnerIsInvokedAndFailsAfterPartialStorageFailure() {
    // given
    PlaceIngestionService service = mock(PlaceIngestionService.class);
    when(service.ingestSample("TOUR_API", 10))
        .thenReturn(new PlaceIngestionResult(2, 1, 0, 0, 0, 1));
    PlaceUpsertRunner runner =
        new PlaceUpsertRunner(
            service,
            new PlaceUpsertProperties(
                true, true, 10, PlaceUpsertProperties.Mode.SAMPLE, "TOUR_API"),
            lock,
            false);

    // when
    Throwable failure = catchThrowable(() -> runner.run(new DefaultApplicationArguments()));

    // then
    assertThat(failure)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("stored=1, failed=1");
    verify(service).ingestSample("TOUR_API", 10);
  }

  @Test
  @DisplayName("적재 대상이 없거나 보류 대상뿐이면 정상 종료한다")
  void noCandidatesOrOnlyDeferredRowsCompletesNormally() {
    // given
    PlaceIngestionService service = mock(PlaceIngestionService.class);
    when(service.ingestSample("TOUR_API", 10))
        .thenReturn(new PlaceIngestionResult(0, 0, 0, 0, 0, 0))
        .thenReturn(new PlaceIngestionResult(3, 0, 1, 1, 1, 0));
    PlaceUpsertRunner runner =
        new PlaceUpsertRunner(
            service,
            new PlaceUpsertProperties(
                true, true, 10, PlaceUpsertProperties.Mode.SAMPLE, "TOUR_API"),
            lock,
            false);

    // when
    Throwable failure =
        catchThrowable(
            () -> {
              runner.run(new DefaultApplicationArguments());
              runner.run(new DefaultApplicationArguments());
            });

    // then
    assertThat(failure).isNull();
  }

  @Test
  @DisplayName("다른 장소 작업이 잠금을 잡고 있으면 수동 적재를 생략한다")
  void skipsManualIngestionWhenJobLockIsHeld() {
    // given
    PlaceIngestionService service = mock(PlaceIngestionService.class);
    org.mockito.Mockito.doReturn(false).when(lock).runIfAvailable(any());
    PlaceUpsertRunner runner =
        new PlaceUpsertRunner(
            service,
            new PlaceUpsertProperties(
                true, true, 10, PlaceUpsertProperties.Mode.SAMPLE, "TOUR_API"),
            lock,
            false);

    // when
    runner.run(new DefaultApplicationArguments());

    // then
    verify(lock).runIfAvailable(any());
    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("전체 적재는 전체 순회 후 일부 저장 실패를 보고한다")
  void fullModeBindsAndReportsPartialFailureAfterCompleteTraversal() {
    // given
    PlaceIngestionService service = mock(PlaceIngestionService.class);
    when(service.ingestAll("TOUR_API", 2)).thenReturn(new PlaceIngestionResult(20, 18, 0, 1, 0, 1));
    ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(PlaceUpsertRunner.class)
            .withBean(PlaceIngestionService.class, () -> service)
            .withBean(PlaceJobLock.class, () -> lock)
            .withPropertyValues(
                "todayit.place.upsert.enabled=true",
                "todayit.place.upsert.run-enabled=true",
                "todayit.place.upsert.mode=FULL",
                "todayit.place.upsert.limit=2");

    // when
    contextRunner.run(
        context -> {
          Throwable failure =
              catchThrowable(
                  () ->
                      context
                          .getBean(PlaceUpsertRunner.class)
                          .run(new DefaultApplicationArguments()));

          // then
          assertThat(context).hasSingleBean(PlaceUpsertRunner.class);
          assertThat(failure)
              .isInstanceOf(IllegalStateException.class)
              .hasMessageContaining("stored=18, failed=1");
          verify(service).ingestAll("TOUR_API", 2);
          org.mockito.Mockito.verifyNoMoreInteractions(service);
        });
  }

  @Test
  @DisplayName("실패 재적재는 실패 목록만 확인하며 대상이 없으면 정상 종료한다")
  void retryModeUsesPendingFailuresOnlyAndEmptySetIsNormal() {
    // given
    PlaceIngestionService service = mock(PlaceIngestionService.class);
    when(service.retryFailed("TOUR_API", 10))
        .thenReturn(new PlaceIngestionResult(0, 0, 0, 0, 0, 0));
    PlaceUpsertRunner runner =
        new PlaceUpsertRunner(
            service,
            new PlaceUpsertProperties(
                true, true, 10, PlaceUpsertProperties.Mode.RETRY_FAILED, "TOUR_API"),
            lock,
            false);

    // when
    runner.run(new DefaultApplicationArguments());

    // then
    verify(service).retryFailed("TOUR_API", 10);
    org.mockito.Mockito.verifyNoMoreInteractions(service);
  }
}
