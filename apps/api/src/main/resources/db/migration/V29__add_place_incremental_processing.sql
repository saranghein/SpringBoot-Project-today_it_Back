CREATE TABLE place_collection_checkpoint (
    provider VARCHAR NOT NULL,
    sido_code VARCHAR(2) NOT NULL,
    sigungu_code VARCHAR(3) NOT NULL,
    content_type_id VARCHAR(2) NOT NULL,
    collected_through DATE NOT NULL,
    CONSTRAINT pk_place_collection_checkpoint
        PRIMARY KEY (provider, sido_code, sigungu_code, content_type_id)
);

COMMENT ON TABLE place_collection_checkpoint IS '공급원·수집 범위별로 상세 수집을 완료한 마지막 수정일';
COMMENT ON COLUMN place_collection_checkpoint.sigungu_code IS '시도 전체를 수집하면 빈 문자열';

ALTER TABLE external_place_raw
    ADD COLUMN ingestion_status VARCHAR NOT NULL DEFAULT 'PENDING',
    ADD CONSTRAINT ck_external_place_raw_ingestion_status
        CHECK (ingestion_status IN ('PENDING', 'APPLIED', 'EXCLUDED', 'REVIEW_REQUIRED', 'REGION_NOT_FOUND'));

CREATE INDEX ix_external_place_raw_ingestion_pending
    ON external_place_raw (provider, external_place_raw_id)
    WHERE status = 'SUCCESS' AND ingestion_status = 'PENDING';

COMMENT ON COLUMN external_place_raw.ingestion_status IS '현재 원본의 서비스 장소 반영 및 보류 상태';
