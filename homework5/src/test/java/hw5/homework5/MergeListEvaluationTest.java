package hw5.homework5;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.custom.CustomAnalyzer;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;

import hw5.homework5.search_engine.QueryInterrogator;
import hw5.homework5.search_engine.QueryInterrogator.JoinableColumn;
import junit.framework.Test;
import junit.framework.TestCase;
import junit.framework.TestSuite;
import junit.textui.TestRunner;

public class MergeListEvaluationTest extends TestCase {

    // Lucene non garantisce l'ordine tra documenti con lo stesso punteggio.
    // In presenza di tie, MAP@k può quindi variare senza indicare un errore
    // nell'overlap calcolato (verificato separatamente da ScoreMatch).
    private static final double MIN_SELF_MAP_AT_K = 0.95;

    // Percorsi dei due dataset Parquet
    private static final String FULL_DATASET_PATH = "tables.parquet";
    private static final String FILTERED_DATASET_PATH = "tables_preprocessed.parquet";

    // Dimensioni dei sottocampioni da valutare
    private static final int[] SAMPLE_SIZES = {100, 500, 1000, 5000, 10000};

    // Valori di Top-k da valutare
    private static final int[] K_VALUES = {5, 10, 20};

    // 3 blocchi disgiunti da max 10.000 tabelle ciascuno (3 seed x 50 query = 150 query per cella)
    private static final long[] RANDOM_SEEDS = {42L, 101L, 2026L};
    private static final int NUM_QUERIES_PER_SEED = 50;
    private static final int MAX_QUERY_CELLS = 8;

    public MergeListEvaluationTest(String testName) {
        super(testName);
    }

    public static Test suite() {
        return new TestSuite(MergeListEvaluationTest.class);
    }

    public static void main(String[] args) {
        TestRunner.run(suite());
    }

    private static final class QueryTerms extends LinkedHashMap<String, String> {
        private static final long serialVersionUID = 1L;
    }

    private static final class StringSet extends LinkedHashSet<String> {
        private static final long serialVersionUID = 1L;
    }

    private static final class ColumnValueMap extends LinkedHashMap<ColumnKey, StringSet> {
        private static final long serialVersionUID = 1L;
    }

    private static final class ColumnGtMap extends HashMap<ColumnKey, GroundTruthEntry> {
        private static final long serialVersionUID = 1L;
    }

    private static final class StringPool extends HashMap<String, String> {
        private static final long serialVersionUID = 1L;

        String deduplicate(String s) {
            String existing = get(s);
            if (existing != null) {
                return existing;
            }
            put(s, s);
            return s;
        }
    }

    private static final class SharedKeyConfig {
        final String fullExpr;
        final String filtExpr;
        final String description;

        SharedKeyConfig(String fullExpr, String filtExpr, String description) {
            this.fullExpr = fullExpr;
            this.filtExpr = filtExpr;
            this.description = description;
        }
    }

    private static final class AnalyzerConfig {
        final String name;
        final Analyzer analyzer;

        AnalyzerConfig(String name, Analyzer analyzer) {
            this.name = name;
            this.analyzer = analyzer;
        }
    }

    private static final class ColumnKey {
        final String tableId;
        final int column;

        ColumnKey(String tableId, int column) {
            this.tableId = tableId;
            this.column = column;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ColumnKey)) return false;
            ColumnKey that = (ColumnKey) o;
            return column == that.column && Objects.equals(tableId, that.tableId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(tableId, column);
        }
    }

    private static final class RawColumnData {
        final int docId;
        final String tableId;
        final int column;
        final List<String> distinctRawValues;

        RawColumnData(int docId, String tableId, int column, List<String> distinctRawValues) {
            this.docId = docId;
            this.tableId = tableId;
            this.column = column;
            this.distinctRawValues = distinctRawValues;
        }
    }

    private static final class AnalyzedColumnData {
        final int docId;
        final String tableId;
        final int column;
        final Set<String> analyzedTokens;

        AnalyzedColumnData(int docId, String tableId, int column, Set<String> analyzedTokens) {
            this.docId = docId;
            this.tableId = tableId;
            this.column = column;
            this.analyzedTokens = analyzedTokens;
        }
    }

    private static final class RawQuerySample {
        final String sourceTableId;
        final int sourceColumn;
        final List<String> sampledRawValues;

        RawQuerySample(String sourceTableId, int sourceColumn, List<String> sampledRawValues) {
            this.sourceTableId = sourceTableId;
            this.sourceColumn = sourceColumn;
            this.sampledRawValues = sampledRawValues;
        }
    }

    private static final class GroundTruthEntry {
        final int docId;
        final String tableId;
        final int column;
        final int overlap;
        final double containment;

        GroundTruthEntry(int docId, String tableId, int column, int overlap, double containment) {
            this.docId = docId;
            this.tableId = tableId;
            this.column = column;
            this.overlap = overlap;
            this.containment = containment;
        }
    }

    private static final class SeedRunMetrics {
        int queryCount = 0;
        double sumPrecisionAtK = 0.0;
        double sumRecallAtK = 0.0;
        double sumMapAtK = 0.0;
        double sumMrr = 0.0;
        double sumContainmentMae = 0.0;
        int totalReturnedDocs = 0;
        int exactLuceneScoreMatches = 0;
        long totalLatencyNanos = 0L;
        int latencySamples = 0;

        void addLatency(long latencyNanos) {
            totalLatencyNanos += latencyNanos;
            latencySamples++;
        }

        void addQueryMetrics(double pAtK, double rAtK, double apAtK, double rr,
                             int returnedDocs, int exactScoreMatches, double containmentMae) {
            queryCount++;
            sumPrecisionAtK += pAtK;
            sumRecallAtK += rAtK;
            sumMapAtK += apAtK;
            sumMrr += rr;
            totalReturnedDocs += returnedDocs;
            exactLuceneScoreMatches += exactScoreMatches;
            sumContainmentMae += containmentMae;
        }

        double avgPrecisionAtK() { return queryCount == 0 ? 1.0 : sumPrecisionAtK / queryCount; }
        double avgRecallAtK() { return queryCount == 0 ? 1.0 : sumRecallAtK / queryCount; }
        double avgMapAtK() { return queryCount == 0 ? 1.0 : sumMapAtK / queryCount; }
        double avgMrr() { return queryCount == 0 ? 1.0 : sumMrr / queryCount; }
        double exactScoreRate() { return totalReturnedDocs == 0 ? 1.0 : (double) exactLuceneScoreMatches / totalReturnedDocs; }
        double avgContainmentMae() { return queryCount == 0 ? 0.0 : sumContainmentMae / queryCount; }
        double avgLatencyMs() { return latencySamples == 0 ? 0.0 : (totalLatencyNanos / 1_000_000.0) / latencySamples; }
    }

    private static final class MultiSeedAggregator {
        final List<Double> docFullList = new ArrayList<>();
        final List<Double> docFiltList = new ArrayList<>();
        final List<Double> pList = new ArrayList<>();
        final List<Double> rList = new ArrayList<>();
        final List<Double> mapList = new ArrayList<>();
        final List<Double> mrrList = new ArrayList<>();
        final List<Double> scoreMatchList = new ArrayList<>();
        final List<Double> contMaeList = new ArrayList<>();
        final List<Double> latFiltList = new ArrayList<>();

        void addSeedRun(int docFull, int docFilt, SeedRunMetrics filtVsFullGt) {
            docFullList.add((double) docFull);
            docFiltList.add((double) docFilt);
            pList.add(filtVsFullGt.avgPrecisionAtK());
            rList.add(filtVsFullGt.avgRecallAtK());
            mapList.add(filtVsFullGt.avgMapAtK());
            mrrList.add(filtVsFullGt.avgMrr());
            scoreMatchList.add(filtVsFullGt.exactScoreRate() * 100.0);
            contMaeList.add(filtVsFullGt.avgContainmentMae());
            latFiltList.add(filtVsFullGt.avgLatencyMs());
        }

        static double mean(List<Double> values) {
            if (values.isEmpty()) return 0.0;
            double sum = 0.0;
            for (double v : values) sum += v;
            return sum / values.size();
        }

        static double std(List<Double> values) {
            if (values.size() <= 1) return 0.0;
            double m = mean(values);
            double sumSq = 0.0;
            for (double v : values) {
                double d = v - m;
                sumSq += d * d;
            }
            return Math.sqrt(sumSq / (values.size() - 1));
        }
    }

    public void testEvaluateRealIndexerAndFilteringImpact() throws Exception {
        if (!Files.exists(Paths.get(FULL_DATASET_PATH))) {
            System.out.println("Test saltato: dataset completo non trovato in " + FULL_DATASET_PATH);
            return;
        }
        if (!Files.exists(Paths.get(FILTERED_DATASET_PATH))) {
            System.out.println("Test saltato: dataset filtrato non trovato in " + FILTERED_DATASET_PATH);
            return;
        }

        System.out.println("[1/4] Inizializzazione DuckDB e verifica chiave comune tra i due Parquet...");
        System.out.flush();

        Path tempDir = Files.createTempDirectory("mergelist_real_indexer_eval_");
        List<AnalyzerConfig> analyzers = buildIndexerAnalyzerConfigs();
        Map<String, MultiSeedAggregator> aggregators = new LinkedHashMap<>();

        int maxSampleSize = SAMPLE_SIZES[SAMPLE_SIZES.length - 1];
        int totalPoolTarget = maxSampleSize * RANDOM_SEEDS.length;

        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:");
             Statement stmt = conn.createStatement()) {

            stmt.execute("SET memory_limit = '6GB'");
            stmt.execute("SET threads = 4");
            stmt.execute("SET preserve_insertion_order = false");

            SharedKeyConfig sharedKey = resolveSharedKey(conn, FULL_DATASET_PATH, FILTERED_DATASET_PATH);
            System.out.println("      Chiave di join selezionata: " + sharedKey.description);
            System.out.flush();

            long tScan = System.currentTimeMillis();
            System.out.println("[2/4] Campionamento ID su colonna singola (" + totalPoolTarget + " tabelle)...");
            System.out.flush();

            // 1. Legge SOLO la colonna ID dal Parquet (niente t.cells, niente SORT globale)
            stmt.execute(String.format(
                    "CREATE OR REPLACE TEMP TABLE master_pool_ids AS " +
                    "SELECT DISTINCT resolved_id FROM (" +
                    "  SELECT %s AS resolved_id FROM read_parquet('%s') t " +
                    "  WHERE %s IS NOT NULL " +
                    "  USING SAMPLE %d ROWS (reservoir, 42)" +
                    ") LIMIT %d",
                    sharedKey.fullExpr, escapeSql(FULL_DATASET_PATH),
                    sharedKey.fullExpr, totalPoolTarget + 5000, totalPoolTarget));

            long fullMatchedRows = querySingleLong(conn, String.format(
                    "SELECT count(*) FROM read_parquet('%s') t SEMI JOIN master_pool_ids s ON %s = s.resolved_id",
                    escapeSql(FULL_DATASET_PATH), sharedKey.fullExpr));
            long filtMatchedRows = querySingleLong(conn, String.format(
                    "SELECT count(*) FROM read_parquet('%s') t SEMI JOIN master_pool_ids s ON %s = s.resolved_id",
                    escapeSql(FILTERED_DATASET_PATH), sharedKey.filtExpr));

            System.out.println(String.format(
                    "      ID campionati in %.1fs -> righe corrispondenti: Full=%d, Filt=%d",
                    (System.currentTimeMillis() - tScan) / 1000.0, fullMatchedRows, filtMatchedRows));
            System.out.flush();

            assertTrue("Nessun ID in comune tra full e preprocessed", filtMatchedRows > 0);
            assertTrue(
                    "La chiave '" + sharedKey.description + "' non è univoca in tables.parquet (" + fullMatchedRows + " righe per " + totalPoolTarget + " ID). " +
                    "Esporta anche '_id' in tables_preprocessed.parquet per avere una chiave 1-a-1.",
                    fullMatchedRows <= totalPoolTarget * 2L);

            // 2. Materializza solo le righe selezionate (leggendo i due Parquet una sola volta)
            stmt.execute(String.format(
                    "CREATE OR REPLACE TEMP TABLE master_full_tables AS " +
                    "SELECT %s AS id, t.cells FROM read_parquet('%s') t " +
                    "SEMI JOIN master_pool_ids s ON %s = s.resolved_id",
                    sharedKey.fullExpr, escapeSql(FULL_DATASET_PATH), sharedKey.fullExpr));

            stmt.execute(String.format(
                    "CREATE OR REPLACE TEMP TABLE master_filt_tables AS " +
                    "SELECT %s AS id, t.columns FROM read_parquet('%s') t " +
                    "SEMI JOIN master_pool_ids s ON %s = s.resolved_id",
                    sharedKey.filtExpr, escapeSql(FILTERED_DATASET_PATH), sharedKey.filtExpr));

            List<String> allPoolIds = new ArrayList<>(totalPoolTarget);
            try (ResultSet rs = stmt.executeQuery("SELECT DISTINCT id FROM master_full_tables")) {
                while (rs.next()) {
                    String id = rs.getString(1);
                    if (id != null) {
                        allPoolIds.add(id);
                    }
                }
            }
            Collections.shuffle(allPoolIds, new Random(42L));

            System.out.println(String.format(
                    "[3/4] Pool estratto in %.1fs: %d tabelle Full, %d tabelle Filt. Avvio benchmark...",
                    (System.currentTimeMillis() - tScan) / 1000.0, allPoolIds.size(), filtMatchedRows));
            System.out.flush();

            int seedBlockSize = allPoolIds.size() / RANDOM_SEEDS.length;
            assertTrue("Pool insufficiente per dividere in " + RANDOM_SEEDS.length + " seed", seedBlockSize >= SAMPLE_SIZES[0]);

            stmt.execute("CREATE OR REPLACE TEMP TABLE active_sample_ids (resolved_id VARCHAR)");

            for (int sampleSize : SAMPLE_SIZES) {
                for (int sIdx = 0; sIdx < RANDOM_SEEDS.length; sIdx++) {
                    long seed = RANDOM_SEEDS[sIdx];
                    int blockStart = sIdx * seedBlockSize;
                    int takeCount = Math.min(sampleSize, seedBlockSize);
                    List<String> currentIds = allPoolIds.subList(blockStart, blockStart + takeCount);

                    stmt.execute("DELETE FROM active_sample_ids");
                    try (PreparedStatement ps = conn.prepareStatement("INSERT INTO active_sample_ids VALUES (?)")) {
                        for (String id : currentIds) {
                            ps.setString(1, id);
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }

                    stmt.execute(
                            "CREATE OR REPLACE TEMP TABLE sampled_full_tables AS " +
                            "SELECT t.id, t.cells FROM master_full_tables t " +
                            "SEMI JOIN active_sample_ids s ON t.id = s.resolved_id");

                    stmt.execute(
                            "CREATE OR REPLACE TEMP TABLE sampled_filt_tables AS " +
                            "SELECT t.id, t.columns FROM master_filt_tables t " +
                            "SEMI JOIN active_sample_ids s ON t.id = s.resolved_id");

                    StringPool rawPool = new StringPool();
                    List<RawColumnData> rawFullColumns = loadRawColumnsFromTemp(conn, rawPool);
                    List<RawColumnData> rawFiltColumns = loadPreprocessedColumnsFromTemp(conn, rawPool);
                    rawPool.clear();

                    assertFalse("Nessuna colonna caricata dal campione completo", rawFullColumns.isEmpty());
                    assertFalse("Nessuna colonna caricata dal campione filtrato", rawFiltColumns.isEmpty());

                    if (sIdx == 0 && sampleSize == SAMPLE_SIZES[0]) {
                        verifyKeyAndRepresentationAlignment(rawFullColumns, rawFiltColumns);
                    }

                    System.out.println(String.format(
                            "  -> Sample=%5d | Seed=%4d | DocFull=%6d | DocFilt=%6d",
                            sampleSize, seed, rawFullColumns.size(), rawFiltColumns.size()));
                    System.out.flush();

                    List<RawQuerySample> rawQueries = generateRawQueries(
                            rawFullColumns, NUM_QUERIES_PER_SEED, MAX_QUERY_CELLS, seed + sampleSize);
                    assertFalse("Impossibile generare query valide dal campione", rawQueries.isEmpty());

                    for (int aIdx = 0; aIdx < analyzers.size(); aIdx++) {
                        AnalyzerConfig cfg = analyzers.get(aIdx);
                        StringPool tokenPool = new StringPool();

                        List<AnalyzedColumnData> fullColumns = analyzeColumnsSinglePass(rawFullColumns, cfg.analyzer, tokenPool);
                        List<AnalyzedColumnData> filtColumns = analyzeColumnsSinglePass(rawFiltColumns, cfg.analyzer, tokenPool);
                        tokenPool.clear();

                        Path fullIndexDir = tempDir.resolve("idx_full_" + sampleSize + "_" + seed + "_" + aIdx);
                        Path filtIndexDir = tempDir.resolve("idx_filt_" + sampleSize + "_" + seed + "_" + aIdx);

                        stmt.execute("CREATE OR REPLACE TEMP VIEW dataset AS SELECT * FROM sampled_full_tables");
                        Indexer fullIndexer = new Indexer(fullIndexDir.toString(), cfg.analyzer);
                        try {
                            fullIndexer.indexParquet(conn);
                        } finally {
                            fullIndexer.close();
                        }

                        stmt.execute("CREATE OR REPLACE TEMP VIEW dataset AS SELECT * FROM sampled_filt_tables");
                        Indexer filtIndexer = new Indexer(filtIndexDir.toString(), cfg.analyzer);
                        try {
                            filtIndexer.indexParquet(conn);
                        } finally {
                            filtIndexer.close();
                        }

                        stmt.execute("DROP VIEW IF EXISTS dataset");

                        QueryInterrogator fullInterrogator = new QueryInterrogator(fullIndexDir.toString());
                        QueryInterrogator filtInterrogator = new QueryInterrogator(filtIndexDir.toString());

                        try {
                            List<QueryTerms> analyzedQueries = buildNormalizedAnalyzedQueries(
                                    rawQueries, fullInterrogator, cfg.analyzer);

                            for (int k : K_VALUES) {
                                SeedRunMetrics fullVsFullGt = new SeedRunMetrics();
                                SeedRunMetrics filtVsFiltGt = new SeedRunMetrics();
                                SeedRunMetrics filtVsFullGt = new SeedRunMetrics();

                                for (int qIdx = 0; qIdx < rawQueries.size(); qIdx++) {
                                    RawQuerySample rq = rawQueries.get(qIdx);
                                    QueryTerms queryKeys = analyzedQueries.get(qIdx);
                                    if (queryKeys.isEmpty()) {
                                        continue;
                                    }

                                    List<GroundTruthEntry> gtFull = computeLuceneEquivalentGroundTruth(
                                            fullColumns, queryKeys, rq.sourceTableId, rq.sourceColumn);
                                    List<GroundTruthEntry> gtFilt = computeLuceneEquivalentGroundTruth(
                                            filtColumns, queryKeys, rq.sourceTableId, rq.sourceColumn);

                                    long t0 = System.nanoTime();
                                    List<JoinableColumn> rawResFull = fullInterrogator.searchJoinable(queryKeys, k + 1);
                                    long dtFull = System.nanoTime() - t0;

                                    long t1 = System.nanoTime();
                                    List<JoinableColumn> rawResFilt = filtInterrogator.searchJoinable(queryKeys, k + 1);
                                    long dtFilt = System.nanoTime() - t1;

                                    List<JoinableColumn> resFull = excludeSourceColumn(rawResFull, rq.sourceTableId, rq.sourceColumn, k);
                                    List<JoinableColumn> resFilt = excludeSourceColumn(rawResFilt, rq.sourceTableId, rq.sourceColumn, k);

                                    evaluateLuceneTopDocs(resFull, gtFull, k, dtFull, fullVsFullGt);
                                    evaluateLuceneTopDocs(resFilt, gtFilt, k, dtFilt, filtVsFiltGt);
                                    evaluateLuceneTopDocs(resFilt, gtFull, k, dtFilt, filtVsFullGt);
                                }

                                assertTrue(
                                        "ScoreMatch troppo basso su Full (sample=" + sampleSize + ", seed=" + seed + ", analyzer=" + cfg.name + ", k=" + k + "): " + fullVsFullGt.exactScoreRate(),
                                        fullVsFullGt.exactScoreRate() >= MIN_SELF_MAP_AT_K);
                                assertTrue(
                                        "MAP@k troppo basso su Full (sample=" + sampleSize + ", seed=" + seed + ", analyzer=" + cfg.name + ", k=" + k + "): " + fullVsFullGt.avgMapAtK(),
                                        fullVsFullGt.avgMapAtK() >= MIN_SELF_MAP_AT_K);

                                assertTrue(
                                        "ScoreMatch troppo basso su Filt (sample=" + sampleSize + ", seed=" + seed + ", analyzer=" + cfg.name + ", k=" + k + "): " + filtVsFiltGt.exactScoreRate(),
                                        filtVsFiltGt.exactScoreRate() >= MIN_SELF_MAP_AT_K);
                                assertTrue(
                                        "MAP@k troppo basso su Filt (sample=" + sampleSize + ", seed=" + seed + ", analyzer=" + cfg.name + ", k=" + k + "): " + filtVsFiltGt.avgMapAtK(),
                                        filtVsFiltGt.avgMapAtK() >= MIN_SELF_MAP_AT_K);

                                String key = sampleSize + "|" + cfg.name + "|" + k;
                                MultiSeedAggregator agg = aggregators.computeIfAbsent(key, x -> new MultiSeedAggregator());
                                agg.addSeedRun(fullColumns.size(), filtColumns.size(), filtVsFullGt);
                            }
                        } finally {
                            fullInterrogator.close();
                            filtInterrogator.close();
                            deleteDirectoryRecursively(fullIndexDir);
                            deleteDirectoryRecursively(filtIndexDir);
                            fullColumns = null;
                            filtColumns = null;
                        }
                    }

                    rawFullColumns = null;
                    rawFiltColumns = null;
                    stmt.execute("DROP TABLE IF EXISTS sampled_full_tables");
                    stmt.execute("DROP TABLE IF EXISTS sampled_filt_tables");
                    System.gc();
                }
            }
        } finally {
            for (AnalyzerConfig cfg : analyzers) {
                cfg.analyzer.close();
            }
            deleteDirectoryRecursively(tempDir);
        }

        System.out.println("\n[4/4] ==================== ACCORDO INDICE FILTRATO vs GT COMPLETA (NO SELF-MATCH, " + RANDOM_SEEDS.length + " SEED x " + NUM_QUERIES_PER_SEED + " QUERY) ====================");
        System.out.println("| Sample | Analyzer         |  k | DocFull | DocFilt | P@k (mean±std)  | R@k (mean±std)  | MAP@k (mean±std)| MRR (mean±std)  | ScoreMatch | ContMAE | LatFilt   |");
        System.out.println("|--------|------------------|----|---------|---------|-----------------|-----------------|-----------------|-----------------|------------|---------|-----------|");
        for (Map.Entry<String, MultiSeedAggregator> entry : aggregators.entrySet()) {
            String[] parts = entry.getKey().split("\\|");
            int sampleSize = Integer.parseInt(parts[0]);
            String analyzerName = parts[1];
            int k = Integer.parseInt(parts[2]);
            MultiSeedAggregator agg = entry.getValue();

            System.out.println(String.format(Locale.US,
                    "| %6d | %-16s | %2d | %7.0f | %7.0f | %6.3f ± %6.3f | %6.3f ± %6.3f | %6.3f ± %6.3f | %6.3f ± %6.3f | %9.2f%% | %7.4f | %6.3f ms |",
                    sampleSize,
                    analyzerName,
                    k,
                    MultiSeedAggregator.mean(agg.docFullList),
                    MultiSeedAggregator.mean(agg.docFiltList),
                    MultiSeedAggregator.mean(agg.pList), MultiSeedAggregator.std(agg.pList),
                    MultiSeedAggregator.mean(agg.rList), MultiSeedAggregator.std(agg.rList),
                    MultiSeedAggregator.mean(agg.mapList), MultiSeedAggregator.std(agg.mapList),
                    MultiSeedAggregator.mean(agg.mrrList), MultiSeedAggregator.std(agg.mrrList),
                    MultiSeedAggregator.mean(agg.scoreMatchList),
                    MultiSeedAggregator.mean(agg.contMaeList),
                    MultiSeedAggregator.mean(agg.latFiltList)));
        }
        System.out.println("=========================================================================================================================================================\n");
        System.out.flush();
    }

    private SharedKeyConfig resolveSharedKey(
            Connection conn, String fullPath, String filtPath) throws SQLException {
        Map<String, String> fullCols = describeParquet(conn, fullPath);
        Map<String, String> filtCols = describeParquet(conn, filtPath);

        if (fullCols.containsKey("_id") && filtCols.containsKey("_id")) {
            String fExpr = buildColumnExpr("t", "_id", fullCols.get("_id"));
            String pExpr = buildColumnExpr("t", "_id", filtCols.get("_id"));
            return new SharedKeyConfig(fExpr, pExpr, "_id (presente in entrambi)");
        }
        if (fullCols.containsKey("id") && filtCols.containsKey("id")) {
            String fExpr = buildColumnExpr("t", "id", fullCols.get("id"));
            String pExpr = buildColumnExpr("t", "id", filtCols.get("id"));
            return new SharedKeyConfig(fExpr, pExpr, "id (presente in entrambi)");
        }
        throw new IllegalStateException(
                "Nessuna colonna ID in comune tra i due Parquet. Full=" + fullCols.keySet() + ", Filt=" + filtCols.keySet());
    }

    private Map<String, String> describeParquet(Connection conn, String parquetPath) throws SQLException {
        Map<String, String> cols = new HashMap<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "DESCRIBE SELECT * FROM read_parquet('" + escapeSql(parquetPath) + "')")) {
            while (rs.next()) {
                cols.put(rs.getString("column_name"), rs.getString("column_type").toUpperCase(Locale.ROOT));
            }
        }
        return cols;
    }

    private String buildColumnExpr(String alias, String colName, String colType) {
        String prefix = (alias == null || alias.isEmpty()) ? "" : alias + ".";
        if (colType != null && colType.startsWith("STRUCT")) {
            return "COALESCE(TRY_CAST(" + prefix + colName + ".\"$oid\" AS VARCHAR), CAST(" + prefix + colName + " AS VARCHAR))";
        }
        return "CAST(" + prefix + colName + " AS VARCHAR)";
    }

    private void verifyKeyAndRepresentationAlignment(List<RawColumnData> fullCols, List<RawColumnData> filtCols) {
        Map<String, Set<Integer>> fullColsByTable = new HashMap<>();
        for (RawColumnData c : fullCols) {
            fullColsByTable.computeIfAbsent(c.tableId, k -> new HashSet<>()).add(c.column);
        }

        int matchedTables = 0;
        int unmatchedColIdx = 0;
        for (RawColumnData fc : filtCols) {
            Set<Integer> origIndices = fullColsByTable.get(fc.tableId);
            if (origIndices != null) {
                matchedTables++;
                if (!origIndices.contains(fc.column)) {
                    unmatchedColIdx++;
                }
            }
        }
        System.out.println(String.format(
                "Diagnostica chiavi (sample=100): colonne Filt in tabelle comuni=%d, col_idx non corrispondenti=%d",
                matchedTables, unmatchedColIdx));
        if (!fullCols.isEmpty() && !filtCols.isEmpty()) {
            System.out.println("Campione Full[0]: " + fullCols.get(0).distinctRawValues.stream().limit(4).collect(Collectors.toList()));
            System.out.println("Campione Filt[0]: " + filtCols.get(0).distinctRawValues.stream().limit(4).collect(Collectors.toList()));
        }
        System.out.flush();
    }

    private List<JoinableColumn> excludeSourceColumn(
            List<JoinableColumn> candidates, String sourceTableId, int sourceColumn, int k) {
        List<JoinableColumn> filtered = new ArrayList<>(k);
        for (JoinableColumn cand : candidates) {
            if (cand.tableId().equals(sourceTableId) && cand.column() == sourceColumn) {
                continue;
            }
            filtered.add(cand);
            if (filtered.size() == k) {
                break;
            }
        }
        return filtered;
    }

    private List<AnalyzerConfig> buildIndexerAnalyzerConfigs() throws IOException {
        List<AnalyzerConfig> list = new ArrayList<>();

        Analyzer defaultKeywordLower = CustomAnalyzer.builder()
                .withTokenizer("keyword")
                .addTokenFilter("lowercase")
                .build();
        list.add(new AnalyzerConfig("Default(Keyword)", defaultKeywordLower));

        Analyzer whitespaceLower = CustomAnalyzer.builder()
                .withTokenizer("whitespace")
                .addTokenFilter("lowercase")
                .build();
        list.add(new AnalyzerConfig("Whitespace+Lower", whitespaceLower));

        Analyzer simpleLetterLower = CustomAnalyzer.builder()
                .withTokenizer("letter")
                .addTokenFilter("lowercase")
                .build();
        list.add(new AnalyzerConfig("Simple(Letter)", simpleLetterLower));

        list.add(new AnalyzerConfig("StandardAnalyzer", new StandardAnalyzer()));

        return list;
    }

    private List<AnalyzedColumnData> analyzeColumnsSinglePass(
            List<RawColumnData> rawColumns, Analyzer analyzer, StringPool pool) throws IOException {
        List<AnalyzedColumnData> result = new ArrayList<>(rawColumns.size());
        for (RawColumnData raw : rawColumns) {
            StringSet tokens = new StringSet();
            for (String cellValue : raw.distinctRawValues) {
                extractTokensSinglePass(analyzer, cellValue, tokens, pool);
            }
            result.add(new AnalyzedColumnData(raw.docId, raw.tableId, raw.column, tokens));
        }
        return result;
    }

    private List<QueryTerms> buildNormalizedAnalyzedQueries(
            List<RawQuerySample> rawQueries, QueryInterrogator interrogator, Analyzer analyzer) throws IOException {
        List<QueryTerms> result = new ArrayList<>(rawQueries.size());
        for (RawQuerySample rq : rawQueries) {
            // Le query del benchmark contengono valori del dataset, non operatori
            // booleani: un valore reale che inizia con '+' o '-' deve restare letterale.
            Map<String, String> normalizedMap = normalizeLiteralValues(rq.sampledRawValues);
            StringSet tokens = new StringSet();
            for (String normVal : normalizedMap.keySet()) {
                extractTokensSinglePass(analyzer, normVal, tokens, null);
            }
            QueryTerms qt = new QueryTerms();
            for (String tok : tokens) {
                qt.put(tok, tok);
            }
            result.add(qt);
        }
        return result;
    }

    private Map<String, String> normalizeLiteralValues(List<String> values) {
        Map<String, String> normalized = new LinkedHashMap<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            normalized.putIfAbsent(value.toLowerCase(Locale.ROOT), value);
        }
        return normalized;
    }

    private void extractTokensSinglePass(
            Analyzer analyzer, String text, StringSet outTokens, StringPool pool) throws IOException {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        TokenStream ts = analyzer.tokenStream("contenuto", text);
        try {
            CharTermAttribute termAttr = ts.addAttribute(CharTermAttribute.class);
            ts.reset();
            while (ts.incrementToken()) {
                String tok = termAttr.toString();
                if (!tok.isEmpty()) {
                    outTokens.add(pool != null ? pool.deduplicate(tok) : tok);
                }
            }
            ts.end();
        } finally {
            ts.close();
        }
    }

    private List<GroundTruthEntry> computeLuceneEquivalentGroundTruth(
            List<AnalyzedColumnData> allColumns,
            QueryTerms queryKeys,
            String excludeTableId,
            int excludeColumn) {

        Set<String> qSet = queryKeys.keySet();
        int qSize = qSet.size();
        List<GroundTruthEntry> matches = new ArrayList<>();

        for (AnalyzedColumnData col : allColumns) {
            if (col.tableId.equals(excludeTableId) && col.column == excludeColumn) {
                continue;
            }
            if (col.analyzedTokens.isEmpty()) {
                continue;
            }
            int overlap = 0;
            if (qSize <= col.analyzedTokens.size()) {
                for (String token : qSet) {
                    if (col.analyzedTokens.contains(token)) {
                        overlap++;
                    }
                }
            } else {
                for (String token : col.analyzedTokens) {
                    if (qSet.contains(token)) {
                        overlap++;
                    }
                }
            }

            if (overlap > 0) {
                matches.add(new GroundTruthEntry(
                        col.docId,
                        col.tableId,
                        col.column,
                        overlap,
                        (double) overlap / qSize));
            }
        }

        matches.sort(Comparator
                .comparingInt((GroundTruthEntry e) -> e.overlap).reversed()
                .thenComparingInt(e -> e.docId));

        return matches;
    }

    private void evaluateLuceneTopDocs(
            List<JoinableColumn> topDocsResults,
            List<GroundTruthEntry> groundTruth,
            int k,
            long latencyNanos,
            SeedRunMetrics acc) {

        acc.addLatency(latencyNanos);

        if (groundTruth.isEmpty()) {
            if (!topDocsResults.isEmpty()) {
                acc.addQueryMetrics(0.0, 1.0, 0.0, 0.0, topDocsResults.size(), 0, 0.0);
            }
            return;
        }

        ColumnGtMap gtMap = new ColumnGtMap();
        for (GroundTruthEntry entry : groundTruth) {
            gtMap.put(new ColumnKey(entry.tableId, entry.column), entry);
        }

        int idealK = Math.min(k, groundTruth.size());
        int cutoffScore = groundTruth.get(idealK - 1).overlap;

        Set<ColumnKey> relevantTopK = groundTruth.stream()
                .filter(e -> e.overlap >= cutoffScore)
                .map(e -> new ColumnKey(e.tableId, e.column))
                .collect(Collectors.toSet());

        int evalLimit = Math.min(k, topDocsResults.size());
        int hitsAtK = 0;
        int exactScoreMatches = 0;
        double sumPrecisionsForAp = 0.0;
        double reciprocalRank = 0.0;
        double sumContainmentError = 0.0;

        for (int i = 0; i < evalLimit; i++) {
            JoinableColumn cand = topDocsResults.get(i);
            ColumnKey key = new ColumnKey(cand.tableId(), cand.column());
            int rank = i + 1;

            if (relevantTopK.contains(key)) {
                hitsAtK++;
                sumPrecisionsForAp += (double) hitsAtK / rank;
                if (reciprocalRank == 0.0) {
                    reciprocalRank = 1.0 / rank;
                }
            }

            GroundTruthEntry gtEntry = gtMap.get(key);
            int trueScore = (gtEntry != null) ? gtEntry.overlap : 0;
            double trueContainment = (gtEntry != null) ? gtEntry.containment : 0.0;

            if (cand.overlap() == trueScore) {
                exactScoreMatches++;
            }
            sumContainmentError += Math.abs(cand.containment() - trueContainment);
        }

        double pAtK = evalLimit == 0 ? 0.0 : (double) hitsAtK / evalLimit;
        double rAtK = idealK == 0 ? 1.0 : Math.min(1.0, (double) hitsAtK / idealK);
        double apAtK = idealK == 0 ? 1.0 : sumPrecisionsForAp / idealK;
        double containmentMae = evalLimit == 0 ? 0.0 : sumContainmentError / evalLimit;

        acc.addQueryMetrics(pAtK, rAtK, apAtK, reciprocalRank, evalLimit, exactScoreMatches, containmentMae);
    }

    private List<RawQuerySample> generateRawQueries(
            List<RawColumnData> sourceColumns,
            int numQueries,
            int maxCellsPerQuery,
            long seed) {

        Random rng = new Random(seed);
        List<RawColumnData> validSources = sourceColumns.stream()
                .filter(c -> c.distinctRawValues.size() >= 3)
                .collect(Collectors.toList());

        if (validSources.isEmpty()) {
            return Collections.emptyList();
        }

        List<RawQuerySample> queries = new ArrayList<>(numQueries);
        for (int q = 0; q < numQueries; q++) {
            RawColumnData targetCol = validSources.get(rng.nextInt(validSources.size()));
            List<String> pool = new ArrayList<>(targetCol.distinctRawValues);
            Collections.shuffle(pool, rng);

            int take = Math.min(maxCellsPerQuery, Math.max(2, rng.nextInt(pool.size()) + 1));
            List<String> sampledValues = new ArrayList<>(pool.subList(0, take));

            RawColumnData noiseCol = validSources.get(rng.nextInt(validSources.size()));
            List<String> noisePool = noiseCol.distinctRawValues;
            sampledValues.add(noisePool.get(rng.nextInt(noisePool.size())));

            queries.add(new RawQuerySample(targetCol.tableId, targetCol.column, sampledValues));
        }
        return queries;
    }

    private List<RawColumnData> loadRawColumnsFromTemp(
            Connection conn, StringPool pool) throws SQLException {
        ColumnValueMap grouped = new ColumnValueMap();
        String sql =
                "SELECT t.id AS table_id, " +
                "CAST(c.Coordinates.\"column\" AS INTEGER) AS col_idx, " +
                "c.cleanedText AS val " +
                "FROM sampled_full_tables t, UNNEST(t.cells) AS u(c) " +
                "WHERE COALESCE(c.isHeader, false) = false";

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                String tableId = rs.getString("table_id");
                int colIdx = rs.getInt("col_idx");
                String val = rs.getString("val");
                if (tableId == null || val == null || val.trim().isEmpty()) {
                    continue;
                }
                String internedId = pool.deduplicate(tableId);
                String internedVal = pool.deduplicate(val);
                grouped.computeIfAbsent(new ColumnKey(internedId, colIdx), k -> new StringSet())
                       .add(internedVal);
            }
        }

        List<RawColumnData> result = new ArrayList<>(grouped.size());
        int docId = 0;
        for (ColumnKey key : grouped.keySet()) {
            result.add(new RawColumnData(docId++, key.tableId, key.column, new ArrayList<>(grouped.get(key))));
        }
        return result;
    }

    private List<RawColumnData> loadPreprocessedColumnsFromTemp(
            Connection conn, StringPool pool) throws SQLException {
        ColumnValueMap grouped = new ColumnValueMap();
        String sql =
                "SELECT t.id AS table_id, " +
                "col.col_idx AS col_idx, " +
                "tok AS val " +
                "FROM sampled_filt_tables t, UNNEST(t.columns) AS u(col), UNNEST(col.tokens) AS v(tok)";

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                String tableId = rs.getString("table_id");
                int colIdx = rs.getInt("col_idx");
                String val = rs.getString("val");
                if (tableId == null || val == null || val.trim().isEmpty()) {
                    continue;
                }
                String internedId = pool.deduplicate(tableId);
                String internedVal = pool.deduplicate(val);
                grouped.computeIfAbsent(new ColumnKey(internedId, colIdx), k -> new StringSet())
                       .add(internedVal);
            }
        }

        List<RawColumnData> result = new ArrayList<>(grouped.size());
        int docId = 0;
        for (ColumnKey key : grouped.keySet()) {
            result.add(new RawColumnData(docId++, key.tableId, key.column, new ArrayList<>(grouped.get(key))));
        }
        return result;
    }

    private long querySingleLong(Connection conn, String sql) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private static void deleteDirectoryRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder())
                .forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                    }
                });
        } catch (IOException ignored) {
        }
    }

    private static String escapeSql(String value) {
        return value.replace("'", "''");
    }
}
