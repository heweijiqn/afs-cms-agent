package com.afs.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class PromptRegistryTest {
    private JdbcTemplate db;
    private PromptRegistry prompts;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:prompt-registry;DB_CLOSE_DELAY=-1;MODE=MySQL;DATABASE_TO_LOWER=TRUE", "sa", "");
        db = new JdbcTemplate(dataSource);
        db.execute("DROP TABLE IF EXISTS ai_prompt_template");
        db.execute("""
                CREATE TABLE IF NOT EXISTS ai_prompt_template (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    prompt_key VARCHAR(64) NOT NULL,
                    version INT NOT NULL,
                    role VARCHAR(32) NOT NULL,
                    content CLOB NOT NULL,
                    variables VARCHAR(512),
                    active INT NOT NULL DEFAULT 0,
                    note VARCHAR(256),
                    ctime TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    UNIQUE (prompt_key, version)
                )
                """);
        prompts = new PromptRegistry(db);
        prompts.seedDefaults();
    }

    @Test
    void editingCreatesAnActiveRevisionAndKeepsThePreviousVersionForRollback() {
        String updated = "严格依据资料回答：{{question}}\n资料：{{context}}\n缺少信息时明确说明。";

        Map<String, Object> saved = prompts.createRevision("rag.answer", 2, updated);

        assertThat(saved.get("version")).isEqualTo(3);
        assertThat(saved.get("active")).isEqualTo(true);
        assertThat(saved.get("content")).isEqualTo(updated);
        assertThat(prompts.activeVersion("rag.answer")).isEqualTo(3);
        assertThat(prompts.render("rag.answer", Map.of("question", "测试问题", "context", "测试片段")))
                .contains("测试问题").contains("测试片段");
        assertThat(prompts.detail("rag.answer", 2).get("active")).isEqualTo(false);

        prompts.activate("rag.answer", 2);
        assertThat(prompts.activeVersion("rag.answer")).isEqualTo(2);
        assertThat(prompts.render("rag.answer", Map.of("question", "回滚问题", "context", "旧片段")))
                .contains("逐句").doesNotContain("严格依据资料回答");
    }

    @Test
    void revisionRejectsMissingOrUnexpectedPlaceholders() {
        assertThatThrownBy(() -> prompts.createRevision(
                "rag.answer", 2, "缺少变量的提示词：{{question}}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("{{context}}");
        assertThatThrownBy(() -> prompts.createRevision(
                "rag.answer", 2, "{{question}} {{context}} {{unknown}}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("{{unknown}}");
        assertThat(prompts.activeVersion("rag.answer")).isEqualTo(2);
        assertThat(db.queryForObject(
                "SELECT COUNT(*) FROM ai_prompt_template WHERE prompt_key = 'rag.answer'", Integer.class))
                .isEqualTo(1);
    }
}
