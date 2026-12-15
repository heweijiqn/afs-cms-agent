package com.afs.agent.vector;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * pgvector-backed store: PostgreSQL with the {@code vector} extension and an HNSW index.
 *
 * <p>Chunks are written in one transaction on rebuild and queried with the cosine distance
 * operator {@code <=>}, which the HNSW index answers in logarithmic time instead of a full scan.
 * The connection is created on demand from configuration — the main application datasource stays
 * H2/MySQL, so the vector database is genuinely additive and can be switched off at any time.
 */
public class PgVectorStore implements VectorStore {
    private static final Logger log = LoggerFactory.getLogger(PgVectorStore.class);

    private final String url;
    private final String username;
    private final String password;
    private final int dimensions;
    private volatile boolean schemaReady;

    public PgVectorStore(String url, String username, String password, int dimensions) {
        this.url = url;
        this.username = username;
        this.password = password;
        this.dimensions = dimensions;
    }

    @Override
    public String name() {
        return "pgvector-hnsw";
    }

    private Connection open() throws SQLException {
        String guessedUser = username == null || username.isBlank() ? null : username;
        return DriverManager.getConnection(url, guessedUser, password == null ? "" : password);
    }

    private void ensureSchema(Connection connection) throws SQLException {
        if (schemaReady) return;
        synchronized (this) {
            if (schemaReady) return;
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE EXTENSION IF NOT EXISTS vector");
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS rag_chunk (
                            id BIGSERIAL PRIMARY KEY,
                            doc_type VARCHAR(32) NOT NULL,
                            doc_id VARCHAR(160) NOT NULL,
                            site VARCHAR(160),
                            title VARCHAR(512),
                            chunk_index INT NOT NULL,
                            content TEXT NOT NULL,
                            embedding vector(%d) NOT NULL
                        )""".formatted(dimensions));
                // HNSW with cosine distance: the operator the search query uses.
                statement.execute("""
                        CREATE INDEX IF NOT EXISTS rag_chunk_embedding_idx
                        ON rag_chunk USING hnsw (embedding vector_cosine_ops)""");
                statement.execute("CREATE INDEX IF NOT EXISTS rag_chunk_site_idx ON rag_chunk (site)");
            }
            schemaReady = true;
            log.info("pgvector schema ready at {}", url);
        }
    }

    @Override
    public void replaceAll(List<VectorDoc> documents) throws SQLException {
        long started = System.currentTimeMillis();
        try (Connection connection = open()) {
            ensureSchema(connection);
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("TRUNCATE TABLE rag_chunk");
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO rag_chunk (doc_type, doc_id, site, title, chunk_index, content, embedding)
                    VALUES (?, ?, ?, ?, ?, ?, CAST(? AS vector))
                    """)) {
                for (VectorDoc document : documents) {
                    insert.setString(1, document.docType());
                    insert.setString(2, document.docId());
                    insert.setString(3, document.site());
                    insert.setString(4, document.title());
                    insert.setInt(5, document.chunkIndex());
                    insert.setString(6, document.content());
                    insert.setString(7, literal(document.embedding()));
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            connection.commit();
        }
        log.info("pgvector index rebuilt: {} chunks in {} ms", documents.size(),
                System.currentTimeMillis() - started);
    }

    @Override
    public List<VectorHit> search(float[] query, String site, int limit) throws SQLException {
        String literal = literal(query);
        boolean scoped = site != null && !site.isBlank();
        int bounded = limit > 0 ? limit : 64;
        String sql = """
                SELECT id, doc_type, doc_id, site, title, chunk_index, content,
                       1 - (embedding <=> CAST(? AS vector)) AS vector_score
                FROM rag_chunk
                """ + (scoped ? " WHERE site = ? " : " ")
                + " ORDER BY embedding <=> CAST(? AS vector) LIMIT ?";
        List<VectorHit> hits = new ArrayList<>();
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            int index = 1;
            statement.setString(index++, literal);
            if (scoped) statement.setString(index++, site);
            statement.setString(index++, literal);
            statement.setInt(index, bounded);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    hits.add(new VectorHit(rs.getLong("id"), rs.getString("doc_type"), rs.getString("doc_id"),
                            rs.getString("site"), rs.getString("title"), rs.getInt("chunk_index"),
                            rs.getString("content"),
                            Math.round(rs.getDouble("vector_score") * 10_000d) / 10_000d));
                }
            }
        }
        return hits;
    }

    @Override
    public long count() {
        try (Connection connection = open(); Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM rag_chunk")) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException failure) {
            return 0;
        }
    }

    /** pgvector accepts the text form {@code [0.1,0.2,...]}. */
    private static String literal(float[] vector) {
        StringBuilder text = new StringBuilder(vector.length * 8).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) text.append(',');
            text.append(vector[i]);
        }
        return text.append(']').toString();
    }
}
