package com.todayit.place.client.external.tourapi;

/** TourAPI 요청이 전송되기 전에 호출 예산을 확보한다. */
@FunctionalInterface
public interface TourApiRequestBudget {

  /** 요청 한 건의 예산을 확보하며, 소진 시 요청 전송을 중단한다. */
  void reserve();
}
