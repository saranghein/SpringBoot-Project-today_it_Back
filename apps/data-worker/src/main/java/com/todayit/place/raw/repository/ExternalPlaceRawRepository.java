package com.todayit.place.raw.repository;

import com.todayit.place.raw.entity.ExternalPlaceRaw;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 공급원·장소 유일 제약을 기준으로 PostgreSQL에서 원본을 원자적으로 저장합니다. */
public interface ExternalPlaceRawRepository extends JpaRepository<ExternalPlaceRaw, Long> {

  /**
   * 공급원의 장소 원본을 조회합니다.
   *
   * @param provider 공급원 코드
   * @param sourceId 공급원 장소 ID
   * @return 저장된 원본
   */
  Optional<ExternalPlaceRaw> findByProviderAndSourceId(String provider, String sourceId);

  /**
   * 공급원과 상태가 같은 원본의 첫 묶음을 PK 순서로 조회한다.
   *
   * @param provider 공급원 코드
   * @param status 수집 상태
   * @param pageable 첫 페이지와 최대 조회 건수
   * @return 조건에 일치하는 원본
   */
  List<ExternalPlaceRaw> findByProviderAndStatusOrderByIdAsc(
      String provider, String status, Pageable pageable);

  /**
   * 실패 원본을 마지막 갱신이 오래된 순으로 조회한다. 갱신 시각이 같으면 PK를 사용한다.
   *
   * @param provider 공급원 코드
   * @param pageable 첫 페이지와 최대 조회 건수
   * @return 재수집 대상 원본
   */
  @Query(
      "select raw from ExternalPlaceRaw raw where raw.provider = :provider and raw.status = 'FAILED' order by raw.updatedAt, raw.id")
  List<ExternalPlaceRaw> findOldestFailed(@Param("provider") String provider, Pageable pageable);

  /**
   * 조회 시점의 성공 원본 최대 PK를 반환합니다. 전체 적재 호출자가 이 값을 실행 범위의 상한으로 사용합니다.
   *
   * @param provider 공급원 코드
   * @return 성공 원본의 최대 ID, 대상이 없으면 0
   */
  @Query(
      "select coalesce(max(raw.id), 0) from ExternalPlaceRaw raw where raw.provider = :provider and raw.status = 'SUCCESS'")
  long findSucceededUpperBound(@Param("provider") String provider);

  /**
   * 직전 처리 위치보다 크고 상한 이하인 성공 원본을 PK 순서로 조회합니다.
   *
   * @param provider 공급원 코드
   * @param afterId 직전 묶음의 마지막 원본 ID, 최초 0
   * @param upperBound 실행 시작 시 고정한 ID 상한
   * @param pageable 첫 페이지와 묶음 크기
   * @return ID 오름차순 성공 원본
   */
  @Query(
      "select raw from ExternalPlaceRaw raw where raw.provider = :provider and raw.status = 'SUCCESS' and raw.id > :afterId and raw.id <= :upperBound order by raw.id")
  List<ExternalPlaceRaw> findSucceededAfter(
      @Param("provider") String provider,
      @Param("afterId") long afterId,
      @Param("upperBound") long upperBound,
      Pageable pageable);

  /**
   * 아직 처리하지 않았거나 지역 미등록으로 보류한 성공 원본을 조회한다. 저장 실패가 기록된 원본은 기존 재처리 작업에 맡긴다.
   *
   * @param provider 공급원 코드
   * @param afterId 직전 묶음의 마지막 ID
   * @param upperBound 이번 실행의 ID 상한
   * @param limit 최대 조회 건수
   * @return PK 오름차순의 반영 대기 원본
   */
  @Query(
      value =
          """
          SELECT raw.* FROM external_place_raw raw
          WHERE raw.provider = :provider AND raw.status = 'SUCCESS'
            AND raw.ingestion_status IN ('PENDING', 'REGION_NOT_FOUND')
            AND raw.external_place_raw_id > :afterId AND raw.external_place_raw_id <= :upperBound
            AND NOT EXISTS (
                SELECT 1 FROM place_ingestion_failure failure
                WHERE failure.external_place_raw_id = raw.external_place_raw_id
            )
          ORDER BY raw.external_place_raw_id
          LIMIT :limit
          """,
      nativeQuery = true)
  List<ExternalPlaceRaw> findIngestionPendingAfter(
      @Param("provider") String provider,
      @Param("afterId") long afterId,
      @Param("upperBound") long upperBound,
      @Param("limit") int limit);

  /**
   * 현재 성공 원본의 반영 결과를 기록한다.
   *
   * @param rawId 성공 원본의 PK
   * @param status 반영 결과 또는 보류 상태
   */
  @Modifying
  @Query(
      value =
          """
          UPDATE external_place_raw SET ingestion_status = :status
          WHERE external_place_raw_id = :rawId AND status = 'SUCCESS'
          """,
      nativeQuery = true)
  void updateIngestionStatus(@Param("rawId") long rawId, @Param("status") String status);

  /** 단건·일괄 수집이 공유하는 원본 갱신 및 반영 대기 전이 규칙이다. */
  String UPSERT_SUCCESS_CONFLICT =
      """
      ON CONFLICT (provider, source_id) DO UPDATE
      SET ingestion_status = CASE
              WHEN external_place_raw.payload IS DISTINCT FROM EXCLUDED.payload THEN 'PENDING'
              ELSE external_place_raw.ingestion_status END,
          payload = EXCLUDED.payload, status = 'SUCCESS', error_code = NULL,
          collected_at = EXCLUDED.collected_at, updated_at = CURRENT_TIMESTAMP
      """;

  /**
   * 성공 원본을 교체하며 이전 실패 분류를 지웁니다.
   *
   * @param provider 공급원 코드
   * @param sourceId 공급원 장소 ID
   * @param payload 완전한 원본 JSON
   * @param collectedAt 모든 구성 요소를 성공적으로 수집한 시각
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      value =
          """
      INSERT INTO external_place_raw (provider, source_id, payload, status, collected_at, updated_at)
      VALUES (:provider, :sourceId, CAST(:payload AS jsonb), 'SUCCESS', :collectedAt, CURRENT_TIMESTAMP)
      """
              + UPSERT_SUCCESS_CONFLICT,
      nativeQuery = true)
  void upsertSuccess(
      @Param("provider") String provider,
      @Param("sourceId") String sourceId,
      @Param("payload") String payload,
      @Param("collectedAt") Instant collectedAt);

  /**
   * 첫 실패에는 재수집용 목록을 보존하고, 기존 행에서는 payload와 최근 성공 시각을 변경하지 않습니다.
   *
   * @param provider 공급원 코드
   * @param sourceId 공급원 장소 ID
   * @param listPayload 첫 실패 시 보관할 목록 원본 JSON
   * @param errorCode 안전한 실패 분류
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      value =
          """
      INSERT INTO external_place_raw (provider, source_id, payload, status, error_code, updated_at)
      VALUES (:provider, :sourceId, CAST(:listPayload AS jsonb), 'FAILED', :errorCode, CURRENT_TIMESTAMP)
      ON CONFLICT (provider, source_id) DO UPDATE
      SET status = 'FAILED', error_code = EXCLUDED.error_code, updated_at = CURRENT_TIMESTAMP
      """,
      nativeQuery = true)
  void upsertFailure(
      @Param("provider") String provider,
      @Param("sourceId") String sourceId,
      @Param("listPayload") String listPayload,
      @Param("errorCode") String errorCode);
}
