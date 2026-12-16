package com.todayit.place.raw.service;

import com.todayit.place.raw.repository.CulturePlaceRegionRepository;
import com.todayit.place.raw.service.model.RegionCodes;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 문화시설 주소에서 기준 지역표에 등록된 시도·시군구를 찾는다. */
@Service
public class CulturePlaceRegionQueryService {

  private static final Map<String, String> SIDO_ALIASES =
      Map.ofEntries(
          Map.entry("서울", "서울특별시"), Map.entry("부산", "부산광역시"),
          Map.entry("대구", "대구광역시"), Map.entry("인천", "인천광역시"),
          Map.entry("광주", "광주광역시"), Map.entry("대전", "대전광역시"),
          Map.entry("울산", "울산광역시"), Map.entry("세종", "세종특별자치시"),
          Map.entry("경기", "경기도"), Map.entry("강원", "강원특별자치도"),
          Map.entry("강원도", "강원특별자치도"), Map.entry("충북", "충청북도"),
          Map.entry("충남", "충청남도"), Map.entry("전북", "전북특별자치도"),
          Map.entry("전라북도", "전북특별자치도"), Map.entry("전남", "전라남도"),
          Map.entry("경북", "경상북도"), Map.entry("경남", "경상남도"),
          Map.entry("제주", "제주특별자치도"), Map.entry("제주도", "제주특별자치도"));

  private final CulturePlaceRegionRepository repository;

  /**
   * @param repository 기준 지역 DB 조회 도구
   */
  public CulturePlaceRegionQueryService(CulturePlaceRegionRepository repository) {
    this.repository = repository;
  }

  /**
   * 주소의 앞부분이 지역명과 단어 단위로 일치하는 가장 구체적인 행을 찾는다.
   *
   * @param address 공급원이 제공한 주소
   * @return 유일한 최장 일치의 법정동 코드. 미등록 또는 동률이면 빈 값
   */
  @Transactional(readOnly = true)
  public Optional<RegionCodes> findRegionCodes(String address) {
    String[] parts = address.strip().replaceAll("\\s+", " ").split(" ", 2);
    if (parts.length != 2) {
      return Optional.empty();
    }
    String sido = parts[0];
    String fullSidoName = SIDO_ALIASES.getOrDefault(sido, sido);
    String referenceSidoName =
        switch (fullSidoName) {
          case "광주광역시", "전라남도" -> "전남광주통합특별시";
          default -> fullSidoName;
        };
    String remainder = parts[1];
    return repository.findRegionCodes(sido, fullSidoName, referenceSidoName, remainder);
  }
}
