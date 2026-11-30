CREATE TABLE place_collection_target (
    job_instance_id BIGINT NOT NULL,
    provider VARCHAR NOT NULL,
    source_id VARCHAR NOT NULL,
    list_payload JSONB NOT NULL,
    status VARCHAR NOT NULL DEFAULT 'PENDING',
    CONSTRAINT pk_place_collection_target PRIMARY KEY (job_instance_id, provider, source_id),
    CONSTRAINT fk_place_collection_target_job_instance FOREIGN KEY (job_instance_id)
        REFERENCES batch_job_instance (job_instance_id) ON DELETE RESTRICT,
    CONSTRAINT ck_place_collection_target_provider CHECK (btrim(provider) <> ''),
    CONSTRAINT ck_place_collection_target_source_id CHECK (btrim(source_id) <> ''),
    CONSTRAINT ck_place_collection_target_payload CHECK (jsonb_typeof(list_payload) = 'object'),
    CONSTRAINT ck_place_collection_target_status CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED'))
);

CREATE INDEX ix_place_collection_target_pending
    ON place_collection_target (job_instance_id, provider, source_id)
    WHERE status = 'PENDING';

COMMENT ON TABLE place_collection_target IS '배치 작업별 외부 장소 목록 원본과 상세 수집 상태';
COMMENT ON COLUMN place_collection_target.job_instance_id IS '동일 작업 재시작 시 유지되는 배치 작업 인스턴스 ID';
COMMENT ON COLUMN place_collection_target.list_payload IS '상세 조회에 사용하는 공급원 목록의 장소 원문';
COMMENT ON COLUMN place_collection_target.status IS '상세 수집 상태: PENDING, COMPLETED, FAILED';
