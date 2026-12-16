package com.todayit.place.raw.repository;

import static com.todayit.place.raw.repository.ExternalPlaceRawRepository.UPSERT_SUCCESS_CONFLICT;

import com.todayit.place.service.model.PlaceProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 세 목록에서 식당별 원본을 구성해 반영한다. */
@Repository
public class RedtableRawRepository {
  private final JdbcTemplate jdbc;

  /**
   * @param jdbc 워커 DB 접근 도구
   */
  public RedtableRawRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  private static final String PUBLISH =
      """
      WITH redtable_collection AS (
        SELECT section AS component, item->>'RSTR_ID' AS source_id, item AS payload
        FROM place_source_page p CROSS JOIN LATERAL jsonb_array_elements(p.items) item
        WHERE p.provider = 'REDTABLE'
      )
      INSERT INTO external_place_raw (provider, source_id, payload, status, collected_at, updated_at)
      SELECT ?, basic.source_id,
          jsonb_build_object('basic', basic.payload, 'operations', ops.payload,
                             'images', COALESCE(images.payload, '[]'::jsonb)),
          'SUCCESS', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
      FROM redtable_collection basic
      LEFT JOIN redtable_collection ops
          ON ops.component = 'INTRODUCTION' AND ops.source_id = basic.source_id
      LEFT JOIN (
          SELECT source_id, jsonb_agg(DISTINCT payload ORDER BY payload) AS payload
          FROM redtable_collection WHERE component = 'IMAGES' GROUP BY source_id
      ) images ON images.source_id = basic.source_id
      WHERE basic.component = 'BASIC'
      """
          + UPSERT_SUCCESS_CONFLICT;

  /**
   * @return 기본 또는 운영 목록에서 같은 식당이 반복되면 true
   */
  public boolean hasDuplicateRestaurants() {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
        SELECT EXISTS (SELECT 1 FROM place_source_page p CROSS JOIN LATERAL jsonb_array_elements(p.items) item
        WHERE provider = 'REDTABLE' AND section <> 'IMAGES'
        GROUP BY section, item->>'RSTR_ID' HAVING COUNT(*) > 1)
        """,
            Boolean.class));
  }

  /**
   * @return 반영된 식당 수
   */
  public int publish() {
    return jdbc.update(PUBLISH, PlaceProvider.REDTABLE.name());
  }
}
