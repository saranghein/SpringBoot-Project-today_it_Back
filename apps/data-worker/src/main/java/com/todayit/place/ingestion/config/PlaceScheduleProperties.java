package com.todayit.place.ingestion.config;

import java.time.LocalDate;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 명시적으로 켰을 때만 정기 실행을 활성화한다.
 *
 * @param enabled 상시 스케줄 실행 여부, 기본 false
 * @param collectCron 전체 또는 증분 수집·적재 주기, 기본 매일 03시
 * @param retryCron 저장 실패 재처리 주기, 기본 6시간마다
 * @param zone 실행 시간대, 기본 Asia/Seoul
 * @param incrementalStartDate 첫 증분 수집의 시작일, 미설정 시 전체 수집
 * @param incrementalOverlapDays 이미 완료한 날짜를 다시 조회할 일수
 */
@ConfigurationProperties("todayit.place.schedule")
public record PlaceScheduleProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("0 0 3 * * *") String collectCron,
    @DefaultValue("0 0 */6 * * *") String retryCron,
    @DefaultValue("Asia/Seoul") String zone,
    LocalDate incrementalStartDate,
    @DefaultValue("1") int incrementalOverlapDays) {}
