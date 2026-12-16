package com.todayit.place.raw.repository;

import com.todayit.place.raw.service.model.RegionCodes;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 문화시설 주소에 일치하는 기준 지역을 조회한다. */
@Repository
public class CulturePlaceRegionRepository {
  private final JdbcTemplate jdbc;

  /**
   * @param jdbc 워커 DB 접근 도구
   */
  public CulturePlaceRegionRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * @param sido 원본 시도명
   * @param fullSidoName 정규 시도명
   * @param referenceSidoName 기준표 시도명
   * @param remainder 시도 다음 주소
   * @return 가장 구체적으로 일치하는 유일한 지역
   */
  public Optional<RegionCodes> findRegionCodes(
      String sido, String fullSidoName, String referenceSidoName, String remainder) {
    List<RegionMatch> matches =
        jdbc.query(
            """
            SELECT sido_code, sigungu_code,
                   CASE WHEN sido_code = '36' THEN 0 ELSE LENGTH(sigungu_name) END AS match_length
            FROM region
            WHERE sido_name IN (?, ?, ?)
              AND (sigungu_name = ?
                   OR LEFT(?, LENGTH(sigungu_name) + 1) = CONCAT(sigungu_name, ' ')
                   OR (sido_code = '36' AND sigungu_name = sido_name))
            ORDER BY match_length DESC
            LIMIT 2
            """,
            (row, number) ->
                new RegionMatch(
                    new RegionCodes(row.getString("sido_code"), row.getString("sigungu_code")),
                    row.getInt("match_length")),
            sido,
            fullSidoName,
            referenceSidoName,
            remainder,
            remainder);
    if (matches.isEmpty()
        || (matches.size() == 2 && matches.getFirst().length() == matches.getLast().length())) {
      return Optional.empty();
    }
    return Optional.of(matches.getFirst().codes());
  }

  private record RegionMatch(RegionCodes codes, int length) {}
}
