package com.todayit.place.raw.service.model;

/** 수집 결과와 별도로 원본의 서비스 장소 반영 결과를 기록한다. */
public enum RawIngestionStatus {
  APPLIED,
  EXCLUDED,
  REVIEW_REQUIRED,
  REGION_NOT_FOUND
}
