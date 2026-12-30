-- Generated from ai/schema.sql for MySQL 8 by tools/generate-mysql-ddl.py. Do not edit by hand.
-- H2-only constructs rewritten; 0 redundant ALTER TABLE statements removed.
-- Index creation has no IF NOT EXISTS on MySQL; re-runs rely on spring.sql.init.continue-on-error.

-- AI platform layer: retrieval, prompt registry, semantic cache, async jobs, eval.
-- All tables are additive and idempotent so the local workspace upgrades in place.

CREATE TABLE IF NOT EXISTS ai_rag_chunk (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    doc_type VARCHAR(32) NOT NULL,
    doc_id VARCHAR(128) NOT NULL,
    site VARCHAR(128),
    title VARCHAR(512),
    chunk_index INT NOT NULL,
    content LONGTEXT NOT NULL,
    tokens INT NOT NULL DEFAULT 0,
    embedding VARCHAR(8192) NOT NULL,
    ctime TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX ai_rag_chunk_doc ON ai_rag_chunk(doc_id);
CREATE INDEX ai_rag_chunk_site ON ai_rag_chunk(site);

CREATE TABLE IF NOT EXISTS ai_prompt_template (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    prompt_key VARCHAR(64) NOT NULL,
    version INT NOT NULL,
    role VARCHAR(32) NOT NULL,
    content LONGTEXT NOT NULL,
    variables VARCHAR(512),
    active INT NOT NULL DEFAULT 0,
    note VARCHAR(256),
    ctime TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (prompt_key, version)
);

CREATE TABLE IF NOT EXISTS ai_semantic_cache (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    model VARCHAR(128) NOT NULL,
    prompt_hash VARCHAR(64) NOT NULL,
    prompt LONGTEXT NOT NULL,
    embedding VARCHAR(8192) NOT NULL,
    answer LONGTEXT NOT NULL,
    hits INT NOT NULL DEFAULT 0,
    tokens_saved INT NOT NULL DEFAULT 0,
    ctime TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    last_hit_at TIMESTAMP,
    UNIQUE (model, prompt_hash)
);
ALTER TABLE ai_semantic_cache ADD COLUMN cache_scope VARCHAR(128) NOT NULL DEFAULT 'legacy';
CREATE INDEX ai_semantic_cache_scope ON ai_semantic_cache(cache_scope, ctime);

CREATE TABLE IF NOT EXISTS ai_job (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    job_type VARCHAR(64) NOT NULL,
    payload LONGTEXT,
    idempotency_key VARCHAR(128),
    status VARCHAR(16) NOT NULL DEFAULT 'QUEUED',
    attempts INT NOT NULL DEFAULT 0,
    max_attempts INT NOT NULL DEFAULT 3,
    run_after TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    locked_by VARCHAR(64),
    last_error VARCHAR(1024),
    ctime TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    utime TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (idempotency_key)
);
CREATE INDEX ai_job_status ON ai_job(status, run_after);

CREATE TABLE IF NOT EXISTS ai_eval_suite (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(64) NOT NULL UNIQUE,
    description VARCHAR(512),
    ctime TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ai_eval_case (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    suite_id BIGINT NOT NULL,
    question VARCHAR(1024) NOT NULL,
    expected_keywords VARCHAR(512),
    site VARCHAR(128)
);

CREATE TABLE IF NOT EXISTS ai_eval_run (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    suite_id BIGINT NOT NULL,
    metrics LONGTEXT,
    cases INT NOT NULL,
    passed INT NOT NULL,
    avg_latency_ms INT NOT NULL,
    cache_hit_rate DOUBLE DEFAULT 0,
    ctime TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ai_index_meta (
    k VARCHAR(64) PRIMARY KEY,
    v VARCHAR(512) NOT NULL,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX adsense_data_resource ON adsense_data(ad_resource_id, `date`);
CREATE INDEX tiktok_data_campaign ON tiktok_data(campaign_id, `date`);
CREATE INDEX taboola_data_campaign ON taboola_data(campaign_id, `date`);
CREATE INDEX google_data_campaign ON google_data(campaign_id, `date`);
CREATE INDEX meta_data_campaign ON meta_data(campaign_id, `date`);
CREATE INDEX ad_data_ad ON ad_data(ad_id, day_time);
CREATE INDEX feedback_site ON feedback(site, ctime);
CREATE INDEX tiktok_data_channel ON tiktok_data(channel_id, `date`);
CREATE INDEX taboola_data_channel ON taboola_data(channel_id, `date`);
CREATE INDEX google_data_channel ON google_data(channel_id, `date`);
CREATE INDEX meta_data_channel ON meta_data(channel_id, `date`);
CREATE INDEX adsense_data_custom_channel ON adsense_data(custom_channel_id, `date`);
