-- Generated from agent/schema.sql for MySQL 8 by tools/generate-mysql-ddl.py. Do not edit by hand.
-- H2-only constructs rewritten; 0 redundant ALTER TABLE statements removed.
-- Index creation has no IF NOT EXISTS on MySQL; re-runs rely on spring.sql.init.continue-on-error.

CREATE TABLE IF NOT EXISTS optimization_run (
    id VARCHAR(36) PRIMARY KEY,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    plan LONGTEXT NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    reviewer VARCHAR(128),
    reviewed_at DATETIME,
    review_note VARCHAR(500)
);

ALTER TABLE optimization_run ADD COLUMN simulation LONGTEXT;
ALTER TABLE optimization_run ADD COLUMN request_key VARCHAR(36);
ALTER TABLE optimization_run ADD COLUMN proposal_revision INT NOT NULL DEFAULT 1;
ALTER TABLE optimization_run ADD COLUMN proposal_hash VARCHAR(64);
ALTER TABLE optimization_run ADD COLUMN created_by VARCHAR(128);
ALTER TABLE optimization_run ADD COLUMN execution LONGTEXT;
CREATE UNIQUE INDEX optimization_run_request_key ON optimization_run(request_key);

CREATE TABLE IF NOT EXISTS optimization_ledger (
    ledger_key VARCHAR(128) PRIMARY KEY,
    run_id VARCHAR(36) NOT NULL REFERENCES optimization_run(id),
    proposal_revision INT NOT NULL,
    proposal_hash VARCHAR(64),
    idempotency_key VARCHAR(64),
    request_hash VARCHAR(64) NOT NULL,
    action_type VARCHAR(24) NOT NULL,
    before_budget DECIMAL(14,2),
    after_budget DECIMAL(14,2),
    currency VARCHAR(12),
    actor VARCHAR(128) NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'COMMITTED',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE UNIQUE INDEX idx_optimization_ledger_idem ON optimization_ledger(idempotency_key);
CREATE INDEX idx_optimization_ledger_run ON optimization_ledger(run_id, created_at);

CREATE TABLE IF NOT EXISTS agent_safety_policy (
    id INT PRIMARY KEY,
    safety_mode VARCHAR(24) NOT NULL DEFAULT 'COPILOT',
    kill_switch BOOLEAN NOT NULL DEFAULT FALSE,
    kill_reason VARCHAR(240),
    daily_budget_delta_cap DECIMAL(14,2) NOT NULL DEFAULT 500.00,
    max_single_change_pct INT NOT NULL DEFAULT 20,
    max_llm_calls_per_day INT NOT NULL DEFAULT 200,
    updated_by VARCHAR(128),
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS optimization_audit (
    seq BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id VARCHAR(36) NOT NULL REFERENCES optimization_run(id),
    stage VARCHAR(32) NOT NULL,
    actor VARCHAR(128) NOT NULL,
    occurred_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE optimization_audit MODIFY COLUMN stage VARCHAR(32) NOT NULL;

CREATE TABLE IF NOT EXISTS agent_checkpoint (
    thread_id VARCHAR(128) NOT NULL,
    checkpoint_id VARCHAR(64) NOT NULL,
    node_id VARCHAR(64) NOT NULL,
    next_node_id VARCHAR(64),
    state_json LONGTEXT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (thread_id, checkpoint_id)
);
CREATE INDEX idx_agent_checkpoint_thread ON agent_checkpoint(thread_id, created_at);

CREATE TABLE IF NOT EXISTS agent_execution_trace (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id VARCHAR(64),
    session_id VARCHAR(64),
    graph_name VARCHAR(64) NOT NULL,
    node_name VARCHAR(64) NOT NULL,
    status VARCHAR(24) NOT NULL,
    model_name VARCHAR(200),
    input_tokens INT NOT NULL DEFAULT 0,
    output_tokens INT NOT NULL DEFAULT 0,
    total_tokens INT NOT NULL DEFAULT 0,
    tool_calls INT NOT NULL DEFAULT 0,
    duration_ms BIGINT NOT NULL DEFAULT 0,
    summary LONGTEXT,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_agent_trace_run ON agent_execution_trace(run_id);
CREATE INDEX idx_agent_trace_session ON agent_execution_trace(session_id);

CREATE TABLE IF NOT EXISTS agent_chat_session (
    id VARCHAR(36) PRIMARY KEY,
    title VARCHAR(200) NOT NULL,
    campaign_id VARCHAR(128),
    run_id VARCHAR(36),
    actor VARCHAR(128) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS agent_chat_message (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id VARCHAR(36) NOT NULL REFERENCES agent_chat_session(id) ON DELETE CASCADE,
    role VARCHAR(24) NOT NULL,
    content LONGTEXT NOT NULL,
    meta_json LONGTEXT,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_agent_chat_msg_session ON agent_chat_message(session_id, id);

CREATE TABLE IF NOT EXISTS channel_credential (
    provider VARCHAR(24) NOT NULL, alias VARCHAR(80) NOT NULL, encrypted LONGTEXT NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (provider, alias)
);

CREATE TABLE IF NOT EXISTS local_api_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, kind VARCHAR(24) NOT NULL,
    site VARCHAR(80) NOT NULL, payload LONGTEXT NOT NULL, created_at DATETIME DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS local_api_setting (
    kind VARCHAR(24) NOT NULL, site VARCHAR(80) NOT NULL, name VARCHAR(100) NOT NULL,
    setting_value LONGTEXT NOT NULL, PRIMARY KEY(kind, site, name)
);

CREATE TABLE IF NOT EXISTS ad_alert_rule (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    metric VARCHAR(32) NOT NULL,
    operator VARCHAR(8) NOT NULL,
    threshold DECIMAL(14,4) NOT NULL,
    severity VARCHAR(16) NOT NULL DEFAULT 'WARN',
    channel VARCHAR(24) NOT NULL DEFAULT 'FEISHU',
    webhook_url VARCHAR(500),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    updated_by VARCHAR(128),
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ad_alert_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    rule_id BIGINT,
    rule_name VARCHAR(120) NOT NULL,
    campaign_id VARCHAR(128) NOT NULL,
    campaign_name VARCHAR(200),
    platform VARCHAR(32),
    severity VARCHAR(16) NOT NULL DEFAULT 'WARN',
    metric_value DECIMAL(14,4),
    threshold DECIMAL(14,4),
    message VARCHAR(500) NOT NULL,
    channel VARCHAR(24) NOT NULL DEFAULT 'FEISHU',
    delivery_status VARCHAR(24) NOT NULL DEFAULT 'SENT',
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    handled_by VARCHAR(128),
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_ad_alert_event_status ON ad_alert_event(status, created_at);

CREATE TABLE IF NOT EXISTS ad_dayparting_schedule (
    scope_key VARCHAR(128) PRIMARY KEY,
    label VARCHAR(160) NOT NULL,
    platform VARCHAR(32),
    timezone VARCHAR(64) NOT NULL DEFAULT 'UTC+8',
    matrix_bits VARCHAR(168) NOT NULL,
    preset_name VARCHAR(64),
    updated_by VARCHAR(128),
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ad_patrol_schedule (
    id INT PRIMARY KEY,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    interval_minutes INT NOT NULL DEFAULT 60,
    daily_brief_hour INT NOT NULL DEFAULT 9,
    channel VARCHAR(24) NOT NULL DEFAULT 'FEISHU',
    webhook_url VARCHAR(500),
    auto_propose BOOLEAN NOT NULL DEFAULT FALSE,
    last_run_at DATETIME,
    updated_by VARCHAR(128),
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ad_daily_brief (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    brief_date VARCHAR(32) NOT NULL,
    title VARCHAR(200) NOT NULL,
    summary_markdown LONGTEXT NOT NULL,
    metrics_json LONGTEXT,
    channel VARCHAR(24) NOT NULL DEFAULT 'INBOX',
    delivery_status VARCHAR(32) NOT NULL DEFAULT 'GENERATED',
    delivery_detail VARCHAR(400),
    created_by VARCHAR(128),
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ad_creative_draft (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    campaign_id VARCHAR(128),
    campaign_name VARCHAR(200),
    platform VARCHAR(32) NOT NULL DEFAULT 'Google',
    style VARCHAR(32) NOT NULL DEFAULT 'PAIN_POINT',
    headline VARCHAR(240) NOT NULL,
    hook_text VARCHAR(400),
    body_text LONGTEXT NOT NULL,
    cta_text VARCHAR(120),
    status VARCHAR(24) NOT NULL DEFAULT 'DRAFT',
    created_by VARCHAR(128),
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ad_cohort_observation (
    campaign_id VARCHAR(128) NOT NULL, platform VARCHAR(32) NOT NULL,
    cohort_date VARCHAR(10) NOT NULL, age_day INT NOT NULL,
    acquisitions INT NOT NULL, spend_usd DECIMAL(24,6) NOT NULL,
    revenue_usd DECIMAL(24,6) NOT NULL, active_users INT,
    PRIMARY KEY(campaign_id,cohort_date,age_day)
);
CREATE TABLE IF NOT EXISTS ad_fx_rate (
    currency VARCHAR(3) NOT NULL, rate_date VARCHAR(10) NOT NULL,
    rate DECIMAL(24,8) NOT NULL, source VARCHAR(200) NOT NULL,
    PRIMARY KEY(currency,rate_date)
);
CREATE TABLE IF NOT EXISTS ad_experiment_observation (
    draft_id BIGINT NOT NULL, variant VARCHAR(80) NOT NULL, report_date VARCHAR(10) NOT NULL,
    impressions BIGINT NOT NULL, clicks BIGINT NOT NULL, conversions BIGINT NOT NULL,
    spend_usd DECIMAL(24,6) NOT NULL, revenue_usd DECIMAL(24,6) NOT NULL,
    PRIMARY KEY(draft_id,variant,report_date)
);
CREATE TABLE IF NOT EXISTS ad_account_snapshot (
    account_id VARCHAR(128) NOT NULL, platform VARCHAR(32) NOT NULL, report_date VARCHAR(10) NOT NULL,
    currency VARCHAR(3) NOT NULL, balance DECIMAL(24,6) NOT NULL, daily_spend DECIMAL(24,6) NOT NULL,
    account_status VARCHAR(32) NOT NULL, rejected_ads INT NOT NULL,
    PRIMARY KEY(account_id,platform,report_date)
);
CREATE TABLE IF NOT EXISTS ad_landing_observation (
    campaign_id VARCHAR(128) NOT NULL, report_date VARCHAR(10) NOT NULL, url VARCHAR(2048) NOT NULL,
    ttfb_ms DOUBLE NOT NULL, sessions BIGINT NOT NULL, bounces BIGINT NOT NULL, conversions BIGINT NOT NULL,
    PRIMARY KEY(campaign_id,report_date)
);
CREATE TABLE IF NOT EXISTS ad_automation_claim (
    claim_key VARCHAR(240) PRIMARY KEY, created_at DATETIME DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ad_localization_draft (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    campaign_id VARCHAR(128),
    campaign_name VARCHAR(200),
    target_country VARCHAR(32) NOT NULL DEFAULT 'US',
    target_language VARCHAR(32) NOT NULL DEFAULT 'en-US',
    platform VARCHAR(32) NOT NULL DEFAULT 'Google',
    headline VARCHAR(300) NOT NULL,
    hook_text VARCHAR(400),
    body_text LONGTEXT NOT NULL,
    cta_text VARCHAR(120),
    compliance_status VARCHAR(24) NOT NULL DEFAULT 'COMPLIANT',
    compliance_score INT NOT NULL DEFAULT 95,
    risk_tags LONGTEXT,
    compliance_advice LONGTEXT,
    status VARCHAR(24) NOT NULL DEFAULT 'DRAFT',
    created_by VARCHAR(128),
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_ad_localization_status ON ad_localization_draft(status, created_at);

CREATE TABLE IF NOT EXISTS ad_smart_automation_rule (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(160) NOT NULL,
    rule_type VARCHAR(32) NOT NULL,
    scope_platform VARCHAR(32) NOT NULL DEFAULT 'ALL',
    condition_json LONGTEXT NOT NULL,
    action_type VARCHAR(32) NOT NULL,
    action_params_json LONGTEXT,
    dry_run BOOLEAN NOT NULL DEFAULT TRUE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    trigger_count INT NOT NULL DEFAULT 0,
    last_triggered_at DATETIME,
    updated_by VARCHAR(128),
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ad_automation_execution_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    rule_id BIGINT,
    rule_name VARCHAR(160) NOT NULL,
    campaign_id VARCHAR(128) NOT NULL,
    campaign_name VARCHAR(200),
    platform VARCHAR(32),
    trigger_reason VARCHAR(400) NOT NULL,
    action_taken VARCHAR(100) NOT NULL,
    is_simulated BOOLEAN NOT NULL DEFAULT TRUE,
    execution_status VARCHAR(24) NOT NULL DEFAULT 'SUCCESS',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_ad_auto_log_time ON ad_automation_execution_log(created_at);
-- Previous builds logged SUCCESS without proving an action occurred.
UPDATE ad_automation_execution_log SET execution_status='LEGACY_UNVERIFIED' WHERE execution_status='SUCCESS';

