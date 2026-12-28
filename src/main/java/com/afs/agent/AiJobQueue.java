package com.afs.agent;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Durable async job queue used by the AI platform (index rebuilds, eval runs, cache sweeps).
 *
 * <p>Why a table instead of {@code @Async}: index rebuilds take minutes on a 2.7k-row corpus and
 * must survive a restart. The queue gives us at-least-once delivery, exponential backoff, a dead
 * letter state and idempotency keys, which is what makes retries safe.
 */
@Profile("local-cms")
class AiJobQueue {
    private static final Logger log = LoggerFactory.getLogger(AiJobQueue.class);
    private static final int MAX_ATTEMPTS = 3;

    private final JdbcTemplate db;
    private final RagService rag;
    private final AiEvalService eval;
    private final SemanticCache cache;

    AiJobQueue(JdbcTemplate db, RagService rag, AiEvalService eval, SemanticCache cache) {
        this.db = db;
        this.rag = rag;
        this.eval = eval;
        this.cache = cache;
        recoverInterrupted();
        startWorkerLoop();
    }

    /** A local workspace has one worker process, so RUNNING rows at boot belong to a dead JVM. */
    private void recoverInterrupted() {
        Timestamp now = Timestamp.from(Instant.now());
        int recovered = db.update("""
                UPDATE ai_job
                SET status = CASE WHEN attempts >= max_attempts THEN 'DEAD' ELSE 'QUEUED' END,
                    locked_by = NULL,
                    last_error = CASE WHEN attempts >= max_attempts
                        THEN '服务重启时任务中断，且已达到最大重试次数'
                        ELSE '服务重启导致任务中断，已自动重新排队' END,
                    run_after = ?,
                    utime = ?
                WHERE status = 'RUNNING'
                """, now, now);
        if (recovered > 0) {
            log.warn("Recovered {} interrupted AI job(s) after restart", recovered);
        }
    }

    Map<String, Object> enqueue(String type, Map<String, Object> payload, String idempotencyKey) {
        String body = payload == null || payload.isEmpty() ? "{}" : toJson(payload);
        Timestamp now = Timestamp.from(Instant.now());
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Integer exists = db.queryForObject("SELECT COUNT(*) FROM ai_job WHERE idempotency_key = ?",
                    Integer.class, idempotencyKey);
            if (exists != null && exists > 0) {
                Long id = db.queryForObject("SELECT id FROM ai_job WHERE idempotency_key = ?", Long.class,
                        idempotencyKey);
                return Map.of("id", id, "deduplicated", true);
            }
        }
        db.update("""
                INSERT INTO ai_job
                    (job_type, payload, idempotency_key, status, max_attempts, run_after, ctime, utime)
                VALUES (?, ?, ?, 'QUEUED', ?, ?, ?, ?)
                """, type, body, idempotencyKey, MAX_ATTEMPTS, now, now, now);
        Long id = db.queryForObject("SELECT MAX(id) FROM ai_job WHERE job_type = ?", Long.class, type);
        return Map.of("id", id, "deduplicated", false);
    }

    /** Started from the constructor: Spring scheduling is off in the local profile. */
    void startWorkerLoop() {
        Thread worker = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(3_000L);
                    poll();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception failure) {
                    log.warn("AI job worker iteration failed: {}", failure.getMessage());
                }
            }
        }, "ai-job-worker");
        worker.setDaemon(true);
        worker.start();
    }

    @Scheduled(fixedDelay = 3_000L, initialDelay = 25_000L)
    void poll() {
        try {
            runOne();
        } catch (Exception failure) {
            log.warn("AI job poll failed: {}", failure.getMessage());
        }
    }

    /** Claims and executes a single queued job; returns the executed type or null when idle. */
    String runOne() {
        String worker = "ai-worker-" + UUID.randomUUID().toString().substring(0, 8);
        Timestamp now = Timestamp.from(Instant.now());
        // Pick the candidate first: MySQL rejects UPDATE with a subquery on the table being
        // updated (error 1093), which is how this claim silently failed on every poll.
        List<Long> candidates = db.queryForList("""
                SELECT id FROM ai_job WHERE status = 'QUEUED' AND run_after <= ?
                ORDER BY id LIMIT 1
                """, Long.class, now);
        if (candidates.isEmpty()) return null;
        long candidate = candidates.get(0);
        int claimed = db.update("""
                UPDATE ai_job SET status = 'RUNNING', attempts = attempts + 1, locked_by = ?, utime = ?
                WHERE id = ? AND status = 'QUEUED'
                """, worker, now, candidate);
        if (claimed == 0) return null;
        List<Map<String, Object>> rows = db.queryForList("""
                SELECT id, job_type, payload, attempts, max_attempts FROM ai_job
                WHERE locked_by = ? AND status = 'RUNNING' ORDER BY id LIMIT 1
                """, worker);
        if (rows.isEmpty()) return null;
        Map<String, Object> job = rows.get(0);
        long id = ((Number) job.get("id")).longValue();
        String type = String.valueOf(job.get("job_type"));
        int attempts = ((Number) job.get("attempts")).intValue();
        String payload = String.valueOf(job.get("payload"));
        try {
            execute(type, payload);
            db.update("""
                    UPDATE ai_job SET status = 'SUCCEEDED', locked_by = NULL, last_error = NULL, utime = ?
                    WHERE id = ?
                    """, Timestamp.from(Instant.now()), id);
            log.info("AI job #{} ({}) succeeded", id, type);
            return type;
        } catch (Exception failure) {
            boolean dead = attempts >= MAX_ATTEMPTS;
            Timestamp next = Timestamp.from(Instant.now().plus(5L * (1L << Math.min(attempts, 5)), ChronoUnit.SECONDS));
            db.update("""
                    UPDATE ai_job SET status = ?, locked_by = NULL, last_error = ?, run_after = ?, utime = ?
                    WHERE id = ?
                    """, dead ? "DEAD" : "QUEUED", abbreviate(failure.getMessage()), next,
                    Timestamp.from(Instant.now()), id);
            log.warn("AI job #{} ({}) failed on attempt {}: {}", id, type, attempts, failure.getMessage());
            return type;
        }
    }

    Map<String, Object> retry(long id) {
        Timestamp now = Timestamp.from(Instant.now());
        int updated = db.update("""
                UPDATE ai_job SET status = 'QUEUED', attempts = 0, locked_by = NULL,
                       last_error = NULL, run_after = ?, utime = ?
                WHERE id = ? AND status IN ('FAILED', 'DEAD')
                """, now, now, id);
        if (updated == 0) throw new IllegalArgumentException("只有失败或已终止的任务可以重试");
        return Map.of("id", id, "status", "QUEUED");
    }

    private void execute(String type, String payload) {
        switch (type) {
            case "rag.rebuild" -> rag.rebuildIndex();
            case "cache.purge" -> cache.purgeExpired();
            case "eval.run" -> eval.run(suiteFrom(payload));
            default -> throw new IllegalArgumentException("未知任务类型：" + type);
        }
    }

    private static String suiteFrom(String payload) {
        if (payload == null || payload.isBlank()) return AiEvalService.DEFAULT_SUITE;
        int at = payload.indexOf("\"suite\"");
        if (at < 0) return AiEvalService.DEFAULT_SUITE;
        int colon = payload.indexOf(':', at);
        int quote = payload.indexOf('"', colon + 1);
        int end = payload.indexOf('"', quote + 1);
        return quote < 0 || end < 0 ? AiEvalService.DEFAULT_SUITE : payload.substring(quote + 1, end);
    }

    Map<String, Object> stats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        for (String status : new String[]{"QUEUED", "RUNNING", "SUCCEEDED", "DEAD"}) {
            Integer count = db.queryForObject("SELECT COUNT(*) FROM ai_job WHERE status = ?", Integer.class, status);
            stats.put(status.toLowerCase(), count == null ? 0 : count);
            Integer indexCount = db.queryForObject("""
                    SELECT COUNT(*) FROM ai_job WHERE job_type = 'rag.rebuild' AND status = ?
                    """, Integer.class, status);
            String indexKey = switch (status) {
                case "QUEUED" -> "indexQueued";
                case "RUNNING" -> "indexRunning";
                case "SUCCEEDED" -> "indexSucceeded";
                default -> "indexDead";
            };
            stats.put(indexKey, indexCount == null ? 0 : indexCount);
        }
        Integer total = db.queryForObject("SELECT COUNT(*) FROM ai_job", Integer.class);
        stats.put("total", total == null ? 0 : total);
        stats.put("recent", db.queryForList("""
                SELECT id, job_type, status, attempts, max_attempts, payload, last_error, ctime, utime
                FROM ai_job
                ORDER BY id DESC LIMIT 10
                """));
        stats.put("indexJobs", db.queryForList("""
                SELECT id, job_type, status, attempts, max_attempts, payload, last_error, ctime, utime
                FROM ai_job
                WHERE job_type = 'rag.rebuild'
                ORDER BY id DESC
                """));
        return stats;
    }

    private String toJson(Map<String, Object> payload) {
        StringBuilder out = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> entry : payload.entrySet()) {
            if (!first) out.append(',');
            first = false;
            out.append('"').append(entry.getKey()).append("\":\"")
                    .append(String.valueOf(entry.getValue()).replace("\"", "\\\"")).append('"');
        }
        return out.append('}').toString();
    }

    private static String abbreviate(String value) {
        if (value == null) return "";
        return value.length() <= 900 ? value : value.substring(0, 900);
    }
}
