package com.todayit.place.raw.service;

import com.todayit.place.client.external.PlaceSourceException.Reason;
import com.todayit.place.raw.repository.CultureDetailProgressRepository;
import com.todayit.place.raw.service.model.CultureTarget;
import com.todayit.place.raw.service.model.RawCollectionResult;
import com.todayit.place.service.model.PlaceProvider;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 상세 결과를 원본과 함께 커밋하고 일시 실패만 다음 수집 실행에서 재시도한다. */
@Service
public class CultureDetailProgressService {
  private static final int MAX_ATTEMPTS = 3;
  private final CultureDetailProgressRepository repository;
  private final ExternalPlaceRawCommandService raw;

  /**
   * @param repository 시설별 처리 상태
   * @param raw 원본 저장 서비스
   */
  public CultureDetailProgressService(
      CultureDetailProgressRepository repository, ExternalPlaceRawCommandService raw) {
    this.repository = repository;
    this.raw = raw;
  }

  /**
   * @return 동일 유형 내 시설 중복 여부
   */
  @Transactional(readOnly = true)
  public boolean hasDuplicates() {
    return repository.hasDuplicates();
  }

  /**
   * @return 이번 실행에서 시도할 시설
   */
  @Transactional(readOnly = true)
  public List<CultureTarget> findPending() {
    return repository.findPending(MAX_ATTEMPTS);
  }

  /**
   * 상세 저장과 완료 표시를 함께 커밋한다.
   *
   * @param id 시설 식별자
   * @param payload 목록과 수집한 상세 원본
   * @param time 성공 수집 시각
   * @param failure 실패 사유, 성공 시 null
   */
  @Transactional
  public void recordResult(String id, String payload, Instant time, Reason failure) {
    if (failure == null) {
      raw.saveSuccess(PlaceProvider.CULTURE.name(), id, payload, time);
    } else {
      raw.saveFailure(PlaceProvider.CULTURE.name(), id, payload, failure);
    }

    repository.recordResult(id, failure == null, failure == Reason.TRANSIENT);
  }

  /**
   * @param stopped 인증 또는 한도 오류로 중단했는지 여부
   * @return 누적 처리 결과와 재개 필요 여부
   */
  @Transactional(readOnly = true)
  public RawCollectionResult getResult(boolean stopped) {
    return repository.getResult(stopped, MAX_ATTEMPTS);
  }
}
