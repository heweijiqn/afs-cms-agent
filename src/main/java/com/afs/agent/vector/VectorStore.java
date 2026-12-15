package com.afs.agent.vector;

import java.util.List;

/**
 * Vector index behind {@code RagService}.
 *
 * <p>Two interchangeable implementations: an in-process cosine scan over the workspace database
 * (default, zero infrastructure) and pgvector/PostgreSQL with an HNSW index (real ANN, survives
 * restarts, can be shared by several processes). Selection is configuration only — the retrieval
 * pipeline, hybrid re-scoring and the score gate stay identical for both.
 */
public interface VectorStore {

    record VectorDoc(String docType, String docId, String site, String title, int chunkIndex,
                     String content, float[] embedding) {}

    record VectorHit(long chunkId, String docType, String docId, String site, String title,
                     int chunkIndex, String content, double vectorScore) {}

    /** Stable identifier reported by {@code /cms/ai/platform/overview}. */
    String name();

    /** Replaces the whole index; called on every rebuild so the two stores never drift. */
    void replaceAll(List<VectorDoc> documents) throws Exception;

    /**
     * @param limit maximum hits to return; a non-positive value means "return everything"
     *              (exact scan), which is what the in-process store does by default.
     */
    List<VectorHit> search(float[] query, String site, int limit) throws Exception;

    long count();
}
