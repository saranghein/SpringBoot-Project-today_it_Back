package com.todayit.place.raw.repository;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 공급원별로 미완료 수집 범위와 페이지를 보관한다. */
@Repository
public class PlaceSourceProgressRepository {
  private final JdbcTemplate jdbc;

  /**
   * @param jdbc 워커 DB 접근 도구
   */
  public PlaceSourceProgressRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * @param provider 공급원 코드
   * @param scope 수집 범위
   */
  public void begin(String provider, String scope) {
    jdbc.update(
        "DELETE FROM place_source_collection WHERE provider = ? AND scope <> ?", provider, scope);
    jdbc.update(
        "INSERT INTO place_source_collection (provider, scope) VALUES (?, ?) ON CONFLICT DO NOTHING",
        provider,
        scope);
  }

  /**
   * @param provider 공급원 코드
   * @param section 목록 종류
   * @return 수집한 페이지별 진행 정보
   */
  public List<Page> findPages(String provider, String section) {
    return jdbc.query(
        """
        SELECT cursor_token, next_cursor, total_count, jsonb_array_length(items)
        FROM place_source_page WHERE provider = ? AND section = ?
        """,
        (row, index) -> new Page(row.getString(1), row.getString(2), row.getLong(3), row.getInt(4)),
        provider,
        section);
  }

  /**
   * @param provider 공급원 코드
   * @param section 목록 종류
   * @param page 페이지 진행 정보
   * @param items 원본 JSON 배열
   */
  public void savePage(String provider, String section, Page page, String items) {
    jdbc.update(
        """
        INSERT INTO place_source_page (provider, section, cursor_token, next_cursor, total_count, items)
        VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb))
        """,
        provider,
        section,
        page.cursor(),
        page.next(),
        page.total(),
        items);
  }

  /**
   * @param provider 진행 정보를 삭제할 공급원
   */
  public void delete(String provider) {
    jdbc.update("DELETE FROM place_source_collection WHERE provider = ?", provider);
  }

  /**
   * @param cursor 요청 커서
   * @param next 다음 커서
   * @param total 전체 건수
   * @param size 현재 페이지 건수
   */
  public record Page(String cursor, String next, long total, int size) {}
}
