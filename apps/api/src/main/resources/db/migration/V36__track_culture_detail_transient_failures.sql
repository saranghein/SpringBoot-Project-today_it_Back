-- 기존 완료 행과 재시도 대상이 아닌 결과는 0으로 유지한다.
ALTER TABLE place_source_detail_done
    ADD COLUMN transient_failures INTEGER NOT NULL DEFAULT 0 CHECK (transient_failures >= 0);
