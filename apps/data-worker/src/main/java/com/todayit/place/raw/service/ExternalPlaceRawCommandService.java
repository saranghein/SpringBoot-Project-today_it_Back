package com.todayit.place.raw.service;

import com.todayit.place.client.external.PlaceDataSource.SourceItem;
import com.todayit.place.client.external.PlaceSourceException.Reason;
import com.todayit.place.raw.repository.ExternalPlaceRawRepository;
import com.todayit.place.raw.repository.PlaceCollectionCheckpointRepository;
import com.todayit.place.raw.repository.PlaceCollectionTargetRepository;
import com.todayit.place.raw.service.command.TourApiCollectionScope;
import com.todayit.place.raw.service.model.RawIngestionStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 외부 호출이 끝난 결과만 짧은 DB 트랜잭션으로 저장합니다. */
@Service
public class ExternalPlaceRawCommandService {

  private final ExternalPlaceRawRepository repository;
  private final PlaceCollectionTargetRepository collectionTargets;
  private final PlaceCollectionCheckpointRepository checkpoints;

  /**
   * @param repository 원본 저장소
   * @param collectionTargets 배치 작업별 수집 대상 저장소
   * @param checkpoints 범위별 수집 기준점 저장소
   */
  public ExternalPlaceRawCommandService(
      ExternalPlaceRawRepository repository,
      PlaceCollectionTargetRepository collectionTargets,
      PlaceCollectionCheckpointRepository checkpoints) {
    this.repository = repository;
    this.collectionTargets = collectionTargets;
    this.checkpoints = checkpoints;
  }

  /**
   * 동일 공급원·장소의 완전한 성공 원본을 저장합니다.
   *
   * @param provider 공급원 코드
   * @param sourceId 공급원 장소 ID
   * @param payload 완전한 원본 JSON
   * @param collectedAt 수집 완료 시각
   */
  @Transactional
  public void saveSuccess(String provider, String sourceId, String payload, Instant collectedAt) {
    repository.upsertSuccess(provider, sourceId, payload, collectedAt);
  }

  /**
   * 적재 트랜잭션에서 현재 성공 원본의 반영 결과를 기록한다.
   *
   * @param rawId 원본 PK
   * @param status 반영 상태
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recordIngestionStatus(long rawId, RawIngestionStatus status) {
    repository.updateIngestionStatus(rawId, status.name());
  }

  /**
   * 배치 작업에서 읽은 목록 페이지의 장소들을 한 트랜잭션으로 등록한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @param items 검증한 목록 페이지의 장소
   */
  @Transactional
  public void registerTargets(long jobInstanceId, String provider, List<SourceItem> items) {
    for (SourceItem item : items) {
      collectionTargets.insertPending(jobInstanceId, provider, item.sourceId(), item.payloadJson());
    }
  }

  /**
   * 기존 성공 원본과 수정일을 비교해 증분 수집 대상을 등록한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @param items 검증한 동기화 목록
   */
  @Transactional
  public void registerChangedTargets(long jobInstanceId, String provider, List<SourceItem> items) {
    for (SourceItem item : items) {
      collectionTargets.insertChanged(jobInstanceId, provider, item);
    }
  }

  /**
   * 중단 중에 저장된 최신 원본을 확인하고 남은 상세 실패를 재시도 대상으로 돌린다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   */
  @Transactional
  public void restoreIncrementalTargets(long jobInstanceId, String provider) {
    collectionTargets.restoreIncrementalTargets(jobInstanceId, provider);
  }

  /**
   * 상세 수집을 완료한 범위의 체크포인트를 함께 저장한다.
   *
   * @param provider 공급원 코드
   * @param scopes 상세 수집을 완료한 범위
   * @param through 상세 수집을 완료한 마지막 날짜
   */
  @Transactional
  public void advanceCheckpoints(
      String provider, List<TourApiCollectionScope> scopes, LocalDate through) {
    checkpoints.advance(provider, scopes, through);
  }

  /**
   * 목록 단계에서 중단된 작업의 부분 목록을 지운다. 상세 수집 결과가 남아 있는 작업은 보호한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @throws IllegalStateException 상세 수집 결과가 이미 기록된 작업일 때
   */
  @Transactional
  public void resetTargetList(long jobInstanceId, String provider) {
    if (collectionTargets.hasFinished(jobInstanceId, provider)) {
      throw new IllegalStateException("상세 수집 결과가 있는 작업은 목록을 다시 확보할 수 없습니다.");
    }
    collectionTargets.deletePending(jobInstanceId, provider);
  }

  /**
   * 대기 대상의 완료 상태와 검증된 성공 원본을 함께 커밋한다. 이미 처리된 대상은 기존 원본을 유지한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @param sourceId 공급원 장소 ID
   * @param payload 완전한 원본 JSON
   * @param collectedAt 수집 완료 시각
   * @return 대기 대상을 완료하고 원본을 저장했으면 true
   */
  @Transactional
  public boolean completeTarget(
      long jobInstanceId, String provider, String sourceId, String payload, Instant collectedAt) {
    if (!collectionTargets.completePending(jobInstanceId, provider, sourceId)) {
      return false;
    }
    repository.upsertSuccess(provider, sourceId, payload, collectedAt);
    return true;
  }

  /**
   * 대상의 개별 상세 실패와 원본 실패 상태를 함께 커밋한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @param sourceId 공급원 장소 ID
   * @param listPayload 첫 실패에서 저장할 재수집용 목록 JSON
   * @param reason 상세 조회 실패 분류
   * @return 대기 대상을 실패로 변경하고 원본에 기록했으면 true
   */
  @Transactional
  public boolean failTarget(
      long jobInstanceId, String provider, String sourceId, String listPayload, Reason reason) {
    if (!collectionTargets.failPending(jobInstanceId, provider, sourceId)) {
      return false;
    }
    repository.upsertFailure(provider, sourceId, listPayload, reason.name());
    return true;
  }

  /**
   * 이전 성공 원본을 보존하며 실패를 기록합니다. DB 오류는 수집 실패로 치환하지 않고 전파합니다.
   *
   * @param provider 공급원 코드
   * @param sourceId 공급원 장소 ID
   * @param listPayload 첫 수집 실패 시 재수집을 위한 목록 원본
   * @param reason 비밀정보가 없는 실패 분류
   */
  @Transactional
  public void saveFailure(String provider, String sourceId, String listPayload, Reason reason) {
    repository.upsertFailure(provider, sourceId, listPayload, reason.name());
  }
}
