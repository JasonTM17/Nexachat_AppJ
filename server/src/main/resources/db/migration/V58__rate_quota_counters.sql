-- Durable rate/quota counters for hour/day windows so 15-minute in-memory LRU
-- idle eviction or instance restarts cannot silently reset daily/hourly limits.
CREATE TABLE rate_quota_counters (
    bucket_key   VARCHAR(192) NOT NULL,
    window_start TIMESTAMPTZ  NOT NULL,
    window_end   TIMESTAMPTZ  NOT NULL,
    used_count   BIGINT       NOT NULL DEFAULT 0 CHECK (used_count >= 0),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (bucket_key, window_start)
);

CREATE INDEX idx_rate_quota_counters_window_end
    ON rate_quota_counters (window_end);
