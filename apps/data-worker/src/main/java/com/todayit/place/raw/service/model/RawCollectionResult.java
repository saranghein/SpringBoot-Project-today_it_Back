package com.todayit.place.raw.service.model;

/**
 * 외부 수집 결과다. 문화시설 재개 시 시설별 마지막 결과를 집계한다. 인증·쿼터 중단 이후의 미시도 건수는 포함하지 않는다.
 *
 * @param attempted 실제 시도 건수
 * @param succeeded 성공 저장 건수
 * @param failed 실패한 시도 건수
 * @param stoppedEarly 인증·한도 중단 또는 일시 실패 재시도로 재개가 필요한지 여부
 */
public record RawCollectionResult(int attempted, int succeeded, int failed, boolean stoppedEarly) {

  /**
   * 중단 없이 선택 범위를 처리한 결과를 만든다. 개별 실패가 있어도 순회 자체는 완료될 수 있다.
   *
   * @param attempted 시도 건수
   * @param succeeded 성공 건수
   * @param failed 실패 건수
   */
  public RawCollectionResult(int attempted, int succeeded, int failed) {
    this(attempted, succeeded, failed, false);
  }
}
