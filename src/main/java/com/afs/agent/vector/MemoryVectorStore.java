package com.afs.agent.vector;

import com.afs.agent.LocalEmbedding;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Exact cosine scan over the chunks stored in the workspace database.
 *
 * <p>No index, no service: it reads every row of {@code ai_rag_chunk} and scores it. At the
 * current corpus (≈3k chunks) that costs about 10 ms, and it keeps the console usable on a machine
 * with nothing installed. Past ~100k chunks this becomes the bottleneck, which is exactly when
 * the pgvector store is worth switching on.
 */
public class MemoryVectorStore implements VectorStore {
    private final JdbcTemplate db;

    public MemoryVectorStore(JdbcTemplate db) {
        this.db = db;
    }

    @Override
    public String name() {
        return "memory-cosine";
    }

    @Override
    public void replaceAll(List<VectorDoc> documents) {
        // The workspace table is the source of truth: rebuild already wrote it row by row.
    }

    @Override
    public List<VectorHit> search(float[] query, String site, int limit) {
        boolean scoped = site != null && !site.isBlank();
        String sql = "SELECT id, doc_type, doc_id, site, title, chunk_index, content, embedding"
                + " FROM ai_rag_chunk" + (scoped ? " WHERE site = ?" : "");
        Object[] args = scoped ? new Object[]{site} : new Object[]{};
        List<VectorHit> hits = new ArrayList<>();
        db.query(sql, rs -> {
            double vectorScore = LocalEmbedding.cosine(query, LocalEmbedding.decode(rs.getString("embedding")));
            hits.add(new VectorHit(rs.getLong("id"), rs.getString("doc_type"), rs.getString("doc_id"),
                    rs.getString("site"), rs.getString("title"), rs.getInt("chunk_index"),
                    rs.getString("content"), Math.round(vectorScore * 10_000d) / 10_000d));
        }, args);
        if (limit > 0 && hits.size() > limit) {
            hits.sort((left, right) -> Double.compare(right.vectorScore(), left.vectorScore()));
            return new ArrayList<>(hits.subList(0, limit));
        }
        return hits;
    }

    @Override
    public long count() {
        Long total = db.queryForObject("SELECT COUNT(*) FROM ai_rag_chunk", Long.class);
        return total == null ? 0 : total;
    }
}
