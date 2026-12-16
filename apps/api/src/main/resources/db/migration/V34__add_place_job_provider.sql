-- 이전 TourAPI 워커로 롤백해도 공급원을 생략한 이력 저장을 허용한다.
ALTER TABLE place_job_run ADD COLUMN provider VARCHAR NOT NULL DEFAULT 'TOUR_API';
COMMENT ON COLUMN place_job_run.provider IS '정기 수집·적재 또는 재처리를 실행한 공급원 코드';
