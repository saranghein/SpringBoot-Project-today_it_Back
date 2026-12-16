package com.todayit.place.raw.service;

import com.todayit.place.client.external.PlaceDataSource.Component;
import com.todayit.place.client.external.PlaceDataSource.SourceComponent;
import com.todayit.place.client.external.PlaceDataSource.SourceComponentRequest;
import com.todayit.place.client.external.PlaceDataSource.SourcePageRequest;
import com.todayit.place.client.external.PlaceSourceException;
import com.todayit.place.client.external.PlaceSourceException.Reason;
import com.todayit.place.client.external.culture.CulturePlaceDataSource;
import com.todayit.place.raw.service.model.CultureTarget;
import com.todayit.place.raw.service.model.RawCollectionResult;
import com.todayit.place.service.model.PlaceProvider;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 시설 유형별 목록을 순회하고 동일한 seq의 상세를 한 번 조회해 원본을 저장한다. */
@Service
@ConditionalOnProperty(name = "todayit.place.sources.culture.enabled", havingValue = "true")
public class CultureRawCollectionService {

  /** 수동·정기 수집이 공유하는 시설 유형 설정과 기본값이다. */
  public static final String FACILITIES_PROPERTY =
      "${todayit.place.culture.collection.facilities:performingplace,artgallery,museum,hall,library}";

  private static final Set<String> FACILITIES =
      Set.of("performingplace", "artgallery", "museum", "hall", "library");
  private static final int PAGE_SIZE = 100;
  private final JsonMapper json = JsonMapper.builder().build();
  private final CulturePlaceDataSource source;
  private final PlaceSourceProgressService progress;
  private final CultureDetailProgressService details;

  /**
   * @param source 문화시설 목록·상세 클라이언트
   * @param progress 목록 진행 정보
   * @param details 상세 원본 및 진행 정보
   */
  public CultureRawCollectionService(
      CulturePlaceDataSource source,
      PlaceSourceProgressService progress,
      CultureDetailProgressService details) {
    this.details = details;
    this.source = source;
    this.progress = progress;
  }

  /**
   * 선택한 전체 목록이 유효할 때만 상세 처리를 시작한다. 일시 실패는 다음 실행에서 다시 시도하고 인증·한도 오류는 즉시 중단한다.
   *
   * @param facilities 조회할 공급원 시설 유형
   * @return 상세 수집·저장 집계
   * @throws IllegalArgumentException 시설 유형이 유효하지 않을 때
   * @throws PlaceSourceException 목록 조회나 검증에 실패했을 때
   */
  @Transactional(propagation = Propagation.NEVER)
  public RawCollectionResult collect(List<String> facilities) {
    if (facilities.isEmpty()
        || !FACILITIES.containsAll(facilities)
        || new HashSet<>(facilities).size() != facilities.size()) {
      throw new IllegalArgumentException("문화시설 유형은 허용된 값을 중복 없이 지정해야 합니다.");
    }
    progress.begin(
        PlaceProvider.CULTURE,
        PAGE_SIZE + ":" + String.join(",", facilities.stream().sorted().toList()));
    for (String facility : facilities) {
      progress.collectPages(
          PlaceProvider.CULTURE,
          facility,
          cursor ->
              source.fetchPage(
                  new SourcePageRequest(
                      Component.BASIC, cursor, PAGE_SIZE, Map.of("facility", facility))));
    }
    if (details.hasDuplicates()) {
      progress.finish(PlaceProvider.CULTURE);
      throw new PlaceSourceException(Reason.INVALID_RESPONSE);
    }
    for (CultureTarget target : details.findPending()) {
      String id = target.id();
      ObjectNode payload = json.createObjectNode();
      payload.set("lists", read(target.lists()));
      try {
        SourceComponent component =
            source.fetchComponent(new SourceComponentRequest(id, Component.BASIC, Map.of()));
        JsonNode rows = read(component.payloadJson());
        if (!rows.isArray() || rows.size() != 1 || !id.equals(rows.path(0).path("seq").asText())) {
          throw new PlaceSourceException(Reason.INVALID_RESPONSE);
        }
        payload.set("detail", rows.path(0));
        details.recordResult(id, payload.toString(), component.collectedAt(), null);
      } catch (PlaceSourceException exception) {
        Reason reason = exception.getReason();
        if (reason == Reason.AUTHENTICATION
            || reason == Reason.RATE_LIMIT
            || reason == Reason.BUDGET_EXHAUSTED) {
          return details.getResult(true);
        }
        details.recordResult(id, payload.toString(), null, reason);
      }
    }
    RawCollectionResult result = details.getResult(false);
    if (!result.stoppedEarly()) {
      progress.finish(PlaceProvider.CULTURE);
    }
    return result;
  }

  private JsonNode read(String payload) {
    try {
      return json.readTree(payload);
    } catch (JacksonException exception) {
      throw new PlaceSourceException(Reason.INVALID_RESPONSE);
    }
  }
}
