package com.afs.agent.vector;

import com.afs.agent.LocalEmbedding;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Chooses the vector backend from configuration:
 *
 * <pre>
 * afs.rag.vector-store: memory    # default: in-process cosine over the workspace database
 * afs.rag.vector-store: pgvector  # PostgreSQL + pgvector HNSW
 * </pre>
 *
 * <p>Keeping both wired means a broken or unreachable vector database is a one-property rollback
 * rather than a code change.
 */
@Configuration
public class VectorStoreConfiguration {
    private static final Logger log = LoggerFactory.getLogger(VectorStoreConfiguration.class);

    @Bean
    VectorStore vectorStore(JdbcTemplate db,
                            @Value("${afs.rag.vector-store:memory}") String kind,
                            @Value("${afs.rag.pgvector.url:jdbc:postgresql://127.0.0.1:5433/afs_vectors}")
                            String pgUrl,
                            @Value("${afs.rag.pgvector.username:postgres}") String pgUser,
                            @Value("${afs.rag.pgvector.password:}") String pgPassword,
                            @Value("${spring.datasource.url:}") String datasourceUrl) {
        // An in-memory workspace is always a test or scratch run; it must never write to the
        // shared vector database (tests used to truncate the real index this way).
        if (datasourceUrl != null && datasourceUrl.startsWith("jdbc:h2:mem")) {
            log.info("RAG vector store: in-process cosine (in-memory datasource)");
            return new MemoryVectorStore(db);
        }
        if ("pgvector".equalsIgnoreCase(kind)) {
            log.info("RAG vector store: pgvector ({})", pgUrl);
            return new PgVectorStore(pgUrl, pgUser, pgPassword, LocalEmbedding.DIM);
        }
        log.info("RAG vector store: in-process cosine (workspace database)");
        return new MemoryVectorStore(db);
    }
}
