CREATE TABLE place_source_daily_usage (
    provider VARCHAR NOT NULL,
    service_key_hash VARCHAR(64) NOT NULL,
    budget_date DATE NOT NULL,
    request_count INTEGER NOT NULL CHECK (request_count > 0),
    PRIMARY KEY (provider, service_key_hash, budget_date)
);

-- 장소 작업 공용 잠금 안에서 공급원별 미완료 수집 한 건을 관리한다.
CREATE TABLE place_source_collection (
    provider VARCHAR PRIMARY KEY,
    scope VARCHAR NOT NULL
);

CREATE TABLE place_source_page (
    provider VARCHAR NOT NULL REFERENCES place_source_collection ON DELETE CASCADE,
    section VARCHAR NOT NULL,
    cursor_token VARCHAR NOT NULL,
    next_cursor VARCHAR NOT NULL,
    total_count BIGINT NOT NULL,
    items JSONB NOT NULL,
    PRIMARY KEY (provider, section, cursor_token)
);

CREATE TABLE place_source_detail_done (
    provider VARCHAR NOT NULL REFERENCES place_source_collection ON DELETE CASCADE,
    source_id VARCHAR NOT NULL,
    succeeded BOOLEAN NOT NULL,
    PRIMARY KEY (provider, source_id)
);
