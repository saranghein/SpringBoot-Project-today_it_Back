package com.todayit.place.raw.repository;

import com.todayit.place.raw.service.model.CultureTarget;
import com.todayit.place.raw.service.model.RawCollectionResult;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 문화시설 상세의 성공, 종료 실패 및 일시 실패 횟수를 관리한다. */
@Repository
public class CultureDetailProgressRepository {
  private final JdbcTemplate jdbc;

  /**
   * @param jdbc 워커 DB 접근 도구
   */
  public CultureDetailProgressRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * @param maxAttempts 한 수집에서 허용하는 최대 시도 횟수
   * @return 미처리 시설과 재시도할 시설
   */
  public List<CultureTarget> findPending(int maxAttempts) {
    return jdbc.query(
        """
        SELECT item->>'seq' AS seq, jsonb_object_agg(section, item) AS lists
        FROM place_source_page p CROSS JOIN LATERAL jsonb_array_elements(p.items) item
        LEFT JOIN place_source_detail_done d ON d.provider = p.provider AND d.source_id = item->>'seq'
        WHERE p.provider = 'CULTURE' AND (d.source_id IS NULL OR (d.transient_failures > 0 AND d.transient_failures < ?))
        GROUP BY item->>'seq' ORDER BY seq
        """,
        (row, index) -> new CultureTarget(row.getString(1), row.getString(2)),
        maxAttempts);
  }

  /**
   * @return 같은 유형 안에 중복 시설이 있으면 true
   */
  public boolean hasDuplicates() {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
        SELECT EXISTS (SELECT 1 FROM place_source_page p CROSS JOIN LATERAL jsonb_array_elements(p.items) item
        WHERE provider = 'CULTURE' GROUP BY section, item->>'seq' HAVING COUNT(*) > 1)
        """,
            Boolean.class));
  }

  /**
   * @param id 시설 식별자
   * @param succeeded 성공 여부
   * @param retryable 일시 실패 여부
   */
  public void recordResult(String id, boolean succeeded, boolean retryable) {
    jdbc.update(
        """
        INSERT INTO place_source_detail_done (provider, source_id, succeeded, transient_failures)
        VALUES ('CULTURE', ?, ?, ?)
        ON CONFLICT (provider, source_id) DO UPDATE
        SET succeeded = EXCLUDED.succeeded, transient_failures = CASE WHEN EXCLUDED.transient_failures = 0
        THEN 0 ELSE place_source_detail_done.transient_failures+1 END
        """,
        id,
        succeeded,
        retryable ? 1 : 0);
  }

  /**
   * @param stopped 인증 또는 호출 한도 중단 여부
   * @param maxAttempts 최대 시도 횟수
   * @return 현재 수집 범위의 시설별 최종 결과와 재개 필요 여부
   */
  public RawCollectionResult getResult(boolean stopped, int maxAttempts) {
    return jdbc.queryForObject(
        """
        SELECT count(*), count(*) FILTER (WHERE succeeded), count(*) FILTER (WHERE NOT succeeded),
        count(*) FILTER (WHERE transient_failures > 0 AND transient_failures < ?)
        FROM place_source_detail_done WHERE provider = 'CULTURE'
        """,
        (row, index) ->
            new RawCollectionResult(
                row.getInt(1), row.getInt(2), row.getInt(3), stopped || row.getInt(4) > 0),
        maxAttempts);
  }
}
