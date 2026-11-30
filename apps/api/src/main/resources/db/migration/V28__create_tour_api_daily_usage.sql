CREATE TABLE tour_api_daily_usage (
    service_key_hash VARCHAR(64) NOT NULL,
    budget_date DATE NOT NULL,
    request_count INTEGER NOT NULL,
    CONSTRAINT pk_tour_api_daily_usage PRIMARY KEY (service_key_hash, budget_date),
    CONSTRAINT ck_tour_api_daily_usage_request_count CHECK (request_count > 0)
);

COMMENT ON TABLE tour_api_daily_usage IS 'TourAPI 인증키별 일일 요청 예약 건수';
COMMENT ON COLUMN tour_api_daily_usage.service_key_hash IS '원본 인증키를 저장하지 않는 SHA-256 식별자';
COMMENT ON COLUMN tour_api_daily_usage.budget_date IS '설정한 호출 예산 시간대의 날짜';
