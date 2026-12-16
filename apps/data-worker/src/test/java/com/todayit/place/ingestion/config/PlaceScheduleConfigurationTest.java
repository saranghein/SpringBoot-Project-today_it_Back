package com.todayit.place.ingestion.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.todayit.place.ingestion.service.PlaceJobHistoryService;
import com.todayit.place.ingestion.service.PlaceScheduledJobFacade;
import com.todayit.place.ingestion.service.PlaceScheduledJobFacade.JobType;
import com.todayit.place.raw.config.NationwideCollectionProperties;
import com.todayit.place.raw.config.RawCollectionProperties;
import java.time.DateTimeException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** 스케줄 기본 비활성·설정 검증과 수동 Runner 충돌 차단을 확인합니다. */
class PlaceScheduleConfigurationTest {

  private final PlaceJobHistoryService history = mock(PlaceJobHistoryService.class);
  private final PlaceScheduledJobFacade jobs = mock(PlaceScheduledJobFacade.class);
  private final PlaceScheduleProperties schedule =
      new PlaceScheduleProperties(true, "0 0 3 * * *", "0 0 */6 * * *", "Asia/Seoul", null, 1);

  /** 켜지 않은 설정이 스케줄러와 작업을 등록하지 않는지 확인합니다. */
  @Test
  void defaultDoesNotRegisterSchedulingConfiguration() {
    new ApplicationContextRunner()
        .withUserConfiguration(PlaceScheduleConfiguration.class)
        .run(context -> assertThat(context).doesNotHaveBean(PlaceScheduleConfiguration.class));
  }

  /** 정상 설정에서는 저장소 준비를 확인하고 생성 자체로는 작업하지 않는지 확인합니다. */
  @Test
  void validConfigurationVerifiesDatabaseButDoesNotExecuteOnConstruction() {
    PlaceScheduleConfiguration config =
        new PlaceScheduleConfiguration(
            schedule,
            collection(false),
            new NationwideCollectionProperties(false, List.of()),
            upsert(true, false),
            true,
            history,
            jobs);
    verify(history).verifyReady();
    verifyNoInteractions(jobs);
    config.collectAndIngest();
    config.retryFailed();
    verify(jobs).execute(JobType.COLLECT_AND_INGEST);
    verify(jobs).execute(JobType.RETRY_FAILED);
  }

  /** 수동 실행·적재 비활성·공급원 비활성을 DB 검사와 작업 실행 전에 차단하는지 확인합니다. */
  @Test
  void conflictingOrDisabledFeaturesFailBeforeDatabaseAndExecution() {
    assertThatThrownBy(
            () ->
                new PlaceScheduleConfiguration(
                    schedule,
                    collection(true),
                    new NationwideCollectionProperties(false, List.of()),
                    upsert(true, false),
                    true,
                    history,
                    jobs))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new PlaceScheduleConfiguration(
                    schedule,
                    collection(false),
                    new NationwideCollectionProperties(false, List.of()),
                    upsert(true, true),
                    true,
                    history,
                    jobs))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new PlaceScheduleConfiguration(
                    schedule,
                    collection(false),
                    new NationwideCollectionProperties(false, List.of()),
                    upsert(false, false),
                    true,
                    history,
                    jobs))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new PlaceScheduleConfiguration(
                    schedule,
                    collection(false),
                    new NationwideCollectionProperties(false, List.of()),
                    upsert(true, false),
                    false,
                    history,
                    jobs))
        .isInstanceOf(IllegalArgumentException.class);
    verifyNoInteractions(history, jobs);
  }

  @Test
  @DisplayName("잘못된 일정과 증분 중복 조회 기간을 시작 전에 거부한다")
  void invalidClockSettingsFailBeforeDatabase() {
    // given
    List<PlaceScheduleProperties> invalidSettings =
        List.of(
            new PlaceScheduleProperties(true, "bad", "-", "Asia/Seoul", null, 1),
            new PlaceScheduleProperties(true, "-", "-", "Asia/Seoul", null, 1),
            new PlaceScheduleProperties(true, "0 0 3 * * *", "-", "bad-zone", null, 1),
            new PlaceScheduleProperties(true, "0 0 3 * * *", "-", "Asia/Seoul", null, 0));

    // when
    List<Throwable> failures =
        invalidSettings.stream()
            .map(
                invalid ->
                    catchThrowable(
                        () ->
                            new PlaceScheduleConfiguration(
                                invalid,
                                collection(false),
                                new NationwideCollectionProperties(false, List.of()),
                                upsert(true, false),
                                true,
                                history,
                                jobs)))
            .toList();

    // then
    assertThat(failures.get(0)).isInstanceOf(IllegalArgumentException.class);
    assertThat(failures.get(1)).isInstanceOf(IllegalArgumentException.class);
    assertThat(failures.get(2)).isInstanceOf(DateTimeException.class);
    assertThat(failures.get(3)).isInstanceOf(IllegalArgumentException.class);
    verifyNoInteractions(history, jobs);
  }

  @Test
  void nationwideIgnoresUnusedSingleScopeSettings() {
    RawCollectionProperties unusedScope =
        new RawCollectionProperties(
            false,
            10,
            RawCollectionProperties.Mode.FULL,
            "invalid",
            "invalid",
            "invalid",
            List.of());

    new PlaceScheduleConfiguration(
        schedule,
        unusedScope,
        new NationwideCollectionProperties(true, List.of("12")),
        upsert(true, false),
        true,
        history,
        jobs);

    verify(history).verifyReady();
    verifyNoInteractions(jobs);
  }

  @Test
  void nationwideRejectsManualTargetsBeforeDatabaseAndExecution() {
    RawCollectionProperties manualTargets =
        new RawCollectionProperties(
            false,
            10,
            RawCollectionProperties.Mode.FULL,
            "11",
            "",
            "12",
            List.of(new RawCollectionProperties.Target("26", "", "39")));

    assertThatThrownBy(
            () ->
                new PlaceScheduleConfiguration(
                    schedule,
                    manualTargets,
                    new NationwideCollectionProperties(true, List.of("12")),
                    upsert(true, false),
                    true,
                    history,
                    jobs))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("전국 수집과 수동 targets를 함께 지정할 수 없습니다.");
    verifyNoInteractions(history, jobs);
  }

  @Test
  void manualCollectionStillRejectsInvalidSingleScopeBeforeDatabaseAndExecution() {
    RawCollectionProperties invalidScope =
        new RawCollectionProperties(
            false, 10, RawCollectionProperties.Mode.FULL, "invalid", "", "12", List.of());

    assertThatThrownBy(
            () ->
                new PlaceScheduleConfiguration(
                    schedule,
                    invalidScope,
                    new NationwideCollectionProperties(false, List.of()),
                    upsert(true, false),
                    true,
                    history,
                    jobs))
        .isInstanceOf(IllegalArgumentException.class);
    verifyNoInteractions(history, jobs);
  }

  /**
   * 기본 서울 수집 설정을 만듭니다.
   *
   * @param enabled 수동 Runner 활성 여부
   * @return 수집 설정
   */
  private RawCollectionProperties collection(boolean enabled) {
    return new RawCollectionProperties(
        enabled, 10, RawCollectionProperties.Mode.FULL, "11", "", "12", List.of());
  }

  /**
   * 적재 기능과 수동 실행 설정을 만듭니다.
   *
   * @param enabled 적재 기능 여부
   * @param runEnabled 수동 실행 여부
   * @return 적재 설정
   */
  private PlaceUpsertProperties upsert(boolean enabled, boolean runEnabled) {
    return new PlaceUpsertProperties(
        enabled, runEnabled, 10, PlaceUpsertProperties.Mode.FULL, "TOUR_API");
  }
}
