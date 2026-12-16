package com.todayit.place.raw.service;

import com.todayit.place.client.external.PlaceDataSource.SourcePage;
import com.todayit.place.client.external.PlaceSourceException;
import com.todayit.place.client.external.PlaceSourceException.Reason;
import com.todayit.place.raw.repository.PlaceSourceProgressRepository;
import com.todayit.place.raw.repository.PlaceSourceProgressRepository.Page;
import com.todayit.place.service.model.PlaceProvider;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/** 장소 공용 잠금 안에서 공급원별 목록 페이지 진행 상태를 보존한다. */
@Service
public class PlaceSourceProgressService {
  private final PlaceSourceProgressRepository repository;
  private final JsonMapper json = JsonMapper.builder().build();

  /**
   * @param repository 페이지 저장소
   */
  public PlaceSourceProgressService(PlaceSourceProgressRepository repository) {
    this.repository = repository;
  }

  /**
   * @param provider 공급원 코드
   * @param scope 수집 범위와 페이지 설정을 식별하는 값
   */
  @Transactional
  public void begin(PlaceProvider provider, String scope) {
    repository.begin(provider.name(), scope);
  }

  /**
   * 저장된 마지막 페이지 다음부터 조회하고 페이지 내용과 다음 위치를 한 문장으로 저장한다.
   *
   * @param provider 공급원 코드
   * @param section 목록 구분
   * @param fetch 커서별 조회 함수
   * @throws PlaceSourceException 목록이 변경되거나 순회가 진행되지 않을 때
   */
  @Transactional(propagation = Propagation.NEVER)
  public void collectPages(
      PlaceProvider provider, String section, Function<String, SourcePage> fetch) {
    List<Page> pages = repository.findPages(provider.name(), section);
    Set<String> visited = new HashSet<>();
    long received = 0;
    long expected = -1;
    String cursor = "";
    for (Page page : pages) {
      visited.add(page.cursor());
      received += page.size();
      expected = page.total();
      if (page.next().isEmpty()) {
        return;
      }
    }
    for (Page page : pages) {
      if (!visited.contains(page.next())) {
        cursor = page.next();
      }
    }
    do {
      if (!visited.add(cursor)) {
        finish(provider);
        throw new PlaceSourceException(Reason.INVALID_RESPONSE);
      }
      SourcePage page = fetch.apply(cursor);
      if (expected < 0) {
        expected = page.totalCount();
      }
      received += page.items().size();
      if (expected != page.totalCount()
          || received > expected
          || (page.items().isEmpty() && !page.nextCursor().isEmpty())
          || page.nextCursor().isEmpty() != (received == expected)) {
        finish(provider);
        throw new PlaceSourceException(Reason.INVALID_RESPONSE);
      }
      ArrayNode items = json.createArrayNode();
      page.items().forEach(item -> items.add(json.readTree(item.payloadJson())));
      repository.savePage(
          provider.name(),
          section,
          new Page(cursor, page.nextCursor(), expected, items.size()),
          items.toString());
      cursor = page.nextCursor();
    } while (!cursor.isEmpty());
  }

  /**
   * @param provider 완료 또는 무효화할 공급원
   */
  public void finish(PlaceProvider provider) {
    repository.delete(provider.name());
  }
}
