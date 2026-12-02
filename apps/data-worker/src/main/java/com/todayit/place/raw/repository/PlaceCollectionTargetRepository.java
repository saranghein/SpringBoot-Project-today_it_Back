package com.todayit.place.raw.repository;

import com.todayit.place.client.external.PlaceDataSource.SourceItem;
import com.todayit.place.raw.service.model.RawCollectionResult;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 배치 작업별 상세 수집 대상과 완료 상태를 저장한다. */
@Repository
public class PlaceCollectionTargetRepository {

  private final JdbcTemplate jdbc;

  /**
   * @param jdbc worker와 같은 DataSource를 사용하는 JDBC 접근 객체
   */
  public PlaceCollectionTargetRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * 발견한 장소를 대기 상태로 등록한다. 같은 작업의 기존 원문과 상태를 보존한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @param sourceId 공급원 장소 ID
   * @param listPayload 상세 조회에 사용할 목록 항목 JSON 객체
   */
  public void insertPending(
      long jobInstanceId, String provider, String sourceId, String listPayload) {
    jdbc.update(
        """
        INSERT INTO place_collection_target (job_instance_id, provider, source_id, list_payload)
        VALUES (?, ?, ?, CAST(? AS jsonb))
        ON CONFLICT (job_instance_id, provider, source_id) DO NOTHING
        """,
        jobInstanceId,
        provider,
        sourceId,
        listPayload);
  }

  /**
   * 변경된 목록만 수집 대상으로 등록한다. 같은 작업에서 더 최신 목록을 발견하면 대기 대상을 갱신한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @param item 수정일을 검증한 공급원 목록
   */
  public void insertChanged(long jobInstanceId, String provider, SourceItem item) {
    jdbc.update(
        """
        INSERT INTO place_collection_target (job_instance_id, provider, source_id, list_payload)
        SELECT ?, ?, ?, candidate.payload
        FROM (VALUES (CAST(? AS jsonb))) AS candidate(payload)
        WHERE NOT EXISTS (
            SELECT 1 FROM external_place_raw raw
            WHERE raw.provider = ? AND raw.source_id = ? AND raw.status = 'SUCCESS'
              AND raw.payload->'list'->>'modifiedtime' ~ '^[0-9]{8}([0-9]{6})?$'
              AND (raw.payload->'list'->>'modifiedtime' > candidate.payload->>'modifiedtime'
                   OR (raw.payload->'list'->>'modifiedtime' = candidate.payload->>'modifiedtime'
                       AND (length(candidate.payload->>'modifiedtime') = 14
                            OR raw.payload->'list' = candidate.payload)))
        )
        ON CONFLICT (job_instance_id, provider, source_id) DO UPDATE
        SET list_payload = EXCLUDED.list_payload
        WHERE place_collection_target.status = 'PENDING'
          AND EXCLUDED.list_payload->>'modifiedtime' >= place_collection_target.list_payload->>'modifiedtime'
        """,
        jobInstanceId, provider, item.sourceId(), item.payloadJson(), provider, item.sourceId());
  }

  /**
   * 다른 수집에서 더 최신 원본을 확보한 대상은 완료하고, 남은 상세 실패는 다시 대기로 돌린다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void restoreIncrementalTargets(long jobInstanceId, String provider) {
    jdbc.update(
        """
        UPDATE place_collection_target target
        SET status = CASE WHEN EXISTS (
            SELECT 1 FROM external_place_raw raw
            WHERE raw.provider = target.provider AND raw.source_id = target.source_id
              AND raw.status = 'SUCCESS'
              AND raw.payload->'list'->>'modifiedtime' ~ '^[0-9]{14}$'
              AND raw.payload->'list'->>'modifiedtime' > target.list_payload->>'modifiedtime'
        ) THEN 'COMPLETED' ELSE 'PENDING' END
        WHERE target.job_instance_id = ? AND target.provider = ?
          AND target.status IN ('PENDING', 'FAILED')
        """,
        jobInstanceId,
        provider);
  }

  /**
   * 원본 저장 트랜잭션에서 대기 중인 대상만 완료로 변경한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @param sourceId 공급원 장소 ID
   * @return 대기 대상을 완료로 변경했으면 true
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean completePending(long jobInstanceId, String provider, String sourceId) {
    return finishPending(jobInstanceId, provider, sourceId, "COMPLETED");
  }

  /**
   * 실패 원본 저장 트랜잭션에서 대기 중인 대상만 실패로 변경한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @param sourceId 공급원 장소 ID
   * @return 대기 대상을 실패로 변경했으면 true
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean failPending(long jobInstanceId, String provider, String sourceId) {
    return finishPending(jobInstanceId, provider, sourceId, "FAILED");
  }

  /**
   * 대기 상태인 상세 수집 대상만 완료 또는 실패로 전이해 이미 커밋한 결과를 보존한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @param sourceId 공급원 장소 ID
   * @param status 적용할 종료 상태
   * @return 대기 대상 한 건의 상태가 바뀌었으면 true
   */
  private boolean finishPending(
      long jobInstanceId, String provider, String sourceId, String status) {
    return jdbc.update(
            """
            UPDATE place_collection_target
            SET status = ?
            WHERE job_instance_id = ? AND provider = ? AND source_id = ? AND status = 'PENDING'
            """,
            status,
            jobInstanceId,
            provider,
            sourceId)
        == 1;
  }

  /**
   * 같은 작업과 공급원의 대기 대상만 원천 ID 순으로 제한 조회한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @param limit 조회할 묶음 크기
   * @return 상세 조회에 필요한 목록 항목
   */
  public List<SourceItem> findPending(long jobInstanceId, String provider, int limit) {
    return jdbc.query(
        """
        SELECT source_id, list_payload FROM place_collection_target
        WHERE job_instance_id = ? AND provider = ? AND status = 'PENDING'
        ORDER BY source_id
        LIMIT ?
        """,
        (row, index) -> new SourceItem(row.getString("source_id"), row.getString("list_payload")),
        jobInstanceId,
        provider,
        limit);
  }

  /**
   * 작업 인스턴스 전체에서 커밋한 상세 수집 결과를 집계한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @return 완료·실패 상태의 상세 수집 집계
   */
  public RawCollectionResult summarize(long jobInstanceId, String provider) {
    return jdbc.queryForObject(
        """
        SELECT count(*) FILTER (WHERE status = 'COMPLETED') AS completed,
               count(*) FILTER (WHERE status = 'FAILED') AS failed
        FROM place_collection_target
        WHERE job_instance_id = ? AND provider = ?
        """,
        (row, index) -> {
          int completed = row.getInt("completed");
          int failed = row.getInt("failed");
          return new RawCollectionResult(completed + failed, completed, failed);
        },
        jobInstanceId,
        provider);
  }

  /**
   * 상세 수집의 결과가 기록된 대상이 있는지 확인한다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   * @return 완료 또는 실패 대상의 존재 여부
   */
  public boolean hasFinished(long jobInstanceId, String provider) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
            SELECT EXISTS (
                SELECT 1 FROM place_collection_target
                WHERE job_instance_id = ? AND provider = ? AND status <> 'PENDING'
            )
            """,
            Boolean.class,
            jobInstanceId,
            provider));
  }

  /**
   * 목록 단계에서 다시 확보할 대기 목록을 지운다.
   *
   * @param jobInstanceId 배치 작업 인스턴스 ID
   * @param provider 공급원 코드
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void deletePending(long jobInstanceId, String provider) {
    jdbc.update(
        "DELETE FROM place_collection_target WHERE job_instance_id = ? AND provider = ? AND status = 'PENDING'",
        jobInstanceId,
        provider);
  }
}
