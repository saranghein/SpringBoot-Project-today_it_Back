package com.todayit.place.raw.service;

import com.todayit.place.raw.repository.RedtableRawRepository;
import com.todayit.place.service.model.PlaceProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 식당 원본 반영과 재개 정보 삭제를 한 트랜잭션으로 처리한다. */
@Service
public class RedtableRawCommandService {
  private final RedtableRawRepository repository;
  private final PlaceSourceProgressService progress;

  /**
   * @param repository 식당 원본 저장소
   * @param progress 수집 진행 관리
   */
  public RedtableRawCommandService(
      RedtableRawRepository repository, PlaceSourceProgressService progress) {
    this.repository = repository;
    this.progress = progress;
  }

  /**
   * @return 목록별 식당 중복 여부
   */
  @Transactional(readOnly = true)
  public boolean hasDuplicates() {
    return repository.hasDuplicateRestaurants();
  }

  /**
   * @return 원본에 반영한 식당 수
   */
  @Transactional
  public int publish() {
    int count = repository.publish();
    progress.finish(PlaceProvider.REDTABLE);
    return count;
  }
}
