package com.todayit.place.raw.repository;

import com.todayit.place.raw.service.command.TourApiCollectionScope;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 수집 범위별로 상세 수집을 완료한 날짜를 저장한다. */
@Repository
public class PlaceCollectionCheckpointRepository {

  private final JdbcTemplate jdbc;

  /**
   * @param jdbc worker 데이터베이스 접근 객체
   */
  public PlaceCollectionCheckpointRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * @param provider 공급원 코드
   * @param scope 법정동과 관광타입으로 지정한 수집 범위
   * @return 상세 수집 완료일, 최초 증분 전에 비어 있음
   */
  public Optional<LocalDate> findCollectedThrough(String provider, TourApiCollectionScope scope) {
    return jdbc
        .query(
            """
            SELECT collected_through FROM place_collection_checkpoint
            WHERE provider = ? AND sido_code = ? AND sigungu_code = ? AND content_type_id = ?
            """,
            (row, index) -> row.getObject("collected_through", LocalDate.class),
            provider,
            scope.sidoCode(),
            scope.sigunguCode(),
            scope.contentTypeId())
        .stream()
        .findFirst();
  }

  /**
   * 상세 수집을 끝낸 범위의 체크포인트를 함께 전진시킨다. 같은 작업을 재개해도 날짜를 되돌리지 않는다.
   *
   * @param provider 공급원 코드
   * @param scopes 상세 수집을 완료한 범위
   * @param through 상세 수집 완료일
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void advance(String provider, List<TourApiCollectionScope> scopes, LocalDate through) {
    for (TourApiCollectionScope scope : scopes) {
      jdbc.update(
          """
          INSERT INTO place_collection_checkpoint
              (provider, sido_code, sigungu_code, content_type_id, collected_through)
          VALUES (?, ?, ?, ?, ?)
          ON CONFLICT (provider, sido_code, sigungu_code, content_type_id) DO UPDATE
          SET collected_through = GREATEST(
              place_collection_checkpoint.collected_through, EXCLUDED.collected_through)
          """,
          provider,
          scope.sidoCode(),
          scope.sigunguCode(),
          scope.contentTypeId(),
          through);
    }
  }
}
