package com.todayit.place.raw.service;

import com.todayit.place.client.external.PlaceDataSource.Component;
import com.todayit.place.client.external.PlaceDataSource.SourcePageRequest;
import com.todayit.place.client.external.PlaceSourceException;
import com.todayit.place.client.external.PlaceSourceException.Reason;
import com.todayit.place.client.external.redtable.RedtablePlaceDataSource;
import com.todayit.place.service.model.PlaceProvider;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 레드테이블의 독립 목록을 모두 읽은 뒤 식당 ID 단위로 원본을 반영한다. */
@Service
@ConditionalOnProperty(name = "todayit.place.sources.redtable.enabled", havingValue = "true")
public class RedtableRawCollectionService {

  private final RedtablePlaceDataSource source;
  private final RedtableRawCommandService commands;
  private final PlaceSourceProgressService progress;

  /**
   * @param source 레드테이블 목록 클라이언트
   * @param commands 원본 반영과 진행 상태 정리
   * @param progress 목록 진행 상태 저장
   */
  public RedtableRawCollectionService(
      RedtablePlaceDataSource source,
      RedtableRawCommandService commands,
      PlaceSourceProgressService progress) {
    this.progress = progress;
    this.source = source;
    this.commands = commands;
  }

  /**
   * 목록별 마지막 저장 페이지 다음부터 수집한다. 세 목록을 모두 수집하면 단일 SQL로 원본을 반영한다.
   *
   * @return 성공 원본으로 반영한 식당 수
   * @throws PlaceSourceException 목록 페이지가 연속적이지 않거나 응답 건수가 일치하지 않을 때
   */
  @Transactional(propagation = Propagation.NEVER)
  public int collect() {
    progress.begin(PlaceProvider.REDTABLE, "seoul-restaurants");
    for (Component component : Component.values()) {
      progress.collectPages(
          PlaceProvider.REDTABLE,
          component.name(),
          cursor -> source.fetchPage(new SourcePageRequest(component, cursor, 1, Map.of())));
    }
    if (commands.hasDuplicates()) {
      progress.finish(PlaceProvider.REDTABLE);
      throw new PlaceSourceException(Reason.INVALID_RESPONSE);
    }
    return commands.publish();
  }
}
