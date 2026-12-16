package com.todayit.place.raw.service;

import com.todayit.place.raw.service.model.PlaceNormalizationResult;
import com.todayit.place.raw.service.model.RawPlaceSnapshot;

/** 공급원 원본을 서비스 장소의 공통 형식으로 변환한다. */
public interface PlaceNormalizer {

  /**
   * @return 이 구현이 처리하는 공급원 코드
   */
  String provider();

  /**
   * @param raw 저장된 공급원 원본
   * @return 정제, 검수 또는 제외 결과
   */
  PlaceNormalizationResult normalize(RawPlaceSnapshot raw);
}
