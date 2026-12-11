package hw5.homework5;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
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
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

import hw5.homework5.QueryInterrogator.JoinableColumn;
import junit.framework.Test;
import junit.framework.TestCase;
import junit.framework.TestSuite;
import junit.textui.TestRunner;

public class MergeListEvaluationTest extends TestCase {

    // Percorsi dei due dataset Parquet
    private static final String FULL_DATASET_PATH = "tables.parquet";
    private static final String FILTERED_DATASET_PATH = "tables_preprocessed.parquet";

    // Dimensioni dei sottocampioni da valutare
    private static final int[] SAMPLE_SIZES = {100, 500, 1000, 5000, 10000};

    // Valori di Top-k da valutare per ogni configurazione
    private static final int[] K_VALUES = {5, 10, 20};

    // Parametri di generazione query
    private static final int NUM_QUERIES = 30;
    private static final int MAX_QUERY_CELLS = 8;
    private static final long RANDOM_SEED = 42L;

    public MergeListEvaluationTest(String testName) {
        super(testName);
    }

    public static Test suite() {
        return new TestSuite(MergeListEvaluationTest.class);
    }

    public static void main(String[] args) {
        TestRunner.run(suite());
    }

    // Classi wrapper per evitare generici annidati
    private static final class QueryTerms extends LinkedHashMap<String, String> {
        private static final long serialVersionUID = 1L;
    }

    private static final class TokenSet extends LinkedHashSet<String> {
        private static final long serialVersionUID = 1L;
    }

    private static final class RawCellList extends ArrayList<String> {
        private static final long serialVersionUID = 1L;
    }

    private static final class ColumnRawMap extends LinkedHashMap<ColumnKey, RawCellList> {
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
        final List<String> rawValues;

        RawColumnData(int docId, String tableId, int column, List<String> rawValues) {
            this.docId = docId;
            this.tableId = tableId;
            this.column = column;
            this.rawValues = rawValues;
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
        final List<String> sampledRawValues;

        RawQuerySample(List<String> sampledRawValues) {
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

    private static final class LuceneEvalAccumulator {
        int queryCount = 0;
        double sumPrecisionAtK = 0.0;
        double sumRecallAtK = 0.0;
        double sumMapAtK = 0.0;
        double sumMrr = 0.0;
        double sumContainmentMae = 0.0;
        int totalReturnedDocs = 0;
        int exactLuceneScoreMatches = 0;
        long totalLatencyNanos = 0L;

        void addQueryMetrics(double pAtK, double rAtK, double apAtK, double rr,
                             int returnedDocs, int exactScoreMatches, double containmentMae, long latencyNanos) {
            queryCount++;
            sumPrecisionAtK += pAtK;
            sumRecallAtK += rAtK;
            sumMapAtK += apAtK;
            sumMrr += rr;
            totalReturnedDocs += returnedDocs;
            exactLuceneScoreMatches += exactScoreMatches;
            sumContainmentMae += containmentMae;
            totalLatencyNanos += latencyNanos;
        }

        double avgPrecisionAtK() { return queryCount == 0 ? 0.0 : sumPrecisionAtK / queryCount; }
        double avgRecallAtK() { return queryCount == 0 ? 0.0 : sumRecallAtK / queryCount; }
        double avgMapAtK() { return queryCount == 0 ? 0.0 : sumMapAtK / queryCount; }
        double avgMrr() { return queryCount == 0 ? 0.0 : sumMrr / queryCount; }
        double exactScoreRate() { return totalReturnedDocs == 0 ? 1.0 : (double) exactLuceneScoreMatches / totalReturnedDocs; }
        double avgContainmentMae() { return queryCount == 0 ? 0.0 : sumContainmentMae / queryCount; }
        double avgLatencyMs() { return queryCount == 0 ? 0.0 : (totalLatencyNanos / 1_000_000.0) / queryCount; }
    }

    public void testEvaluateMergeListAcrossAnalyzersAndK() throws Exception {
        if (!Files.exists(Paths.get(FULL_DATASET_PATH))) {
            System.out.println("Test saltato: dataset completo non trovato in " + FULL_DATASET_PATH);
            return;
        }
        if (!Files.exists(Paths.get(FILTERED_DATASET_PATH))) {
            System.out.println("Test saltato: dataset filtrato non trovato in " + FILTERED_DATASET_PATH);
            return;
        }

        Path tempDir = Files.createTempDirectory("mergelist_analyzers_eval_");
        List<AnalyzerConfig> analyzers = buildIndexerAnalyzerConfigs();
        List<String> summaryRows = new ArrayList<>();

        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:");
             Statement stmt = conn.createStatement()) {

            stmt.execute("SET memory_limit = '4GB'");
            stmt.execute("SET threads = 4");
            stmt.execute("SET preserve_insertion_order = false");

            String fullIdExprT = resolveIdExpression(conn, FULL_DATASET_PATH, "t");
            String filtIdExprF = resolveIdExpression(conn, FILTERED_DATASET_PATH, "f");
            String filtIdExprT = resolveIdExpression(conn, FILTERED_DATASET_PATH, "t");

            for (int sampleSize : SAMPLE_SIZES) {
                stmt.execute(String.format(
                        "CREATE OR REPLACE TEMP TABLE sample_ids AS " +
                        "SELECT %s AS resolved_id FROM read_parquet('%s') t " +
                        "ORDER BY hash(%s, %d) LIMIT %d",
                        fullIdExprT, escapeSql(FULL_DATASET_PATH),
                        fullIdExprT, RANDOM_SEED, sampleSize));

                long matchingIds = querySingleLong(conn, String.format(
                        "SELECT count(*) FROM read_parquet('%s') f " +
                        "SEMI JOIN sample_ids s ON %s = s.resolved_id",
                        escapeSql(FILTERED_DATASET_PATH), filtIdExprF));

                String filtSampleIdsTable = "sample_ids";
                if (matchingIds == 0) {
                    filtSampleIdsTable = "filt_sample_ids";
                    stmt.execute(String.format(
                            "CREATE OR REPLACE TEMP TABLE %s AS " +
                            "SELECT %s AS resolved_id FROM read_parquet('%s') t " +
                            "ORDER BY hash(%s, %d) LIMIT %d",
                            filtSampleIdsTable, filtIdExprT, escapeSql(FILTERED_DATASET_PATH),
                            filtIdExprT, RANDOM_SEED, sampleSize));
                }

                StringPool rawPool = new StringPool();
                List<RawColumnData> rawFullColumns = loadRawColumns(conn, FULL_DATASET_PATH, fullIdExprT, "sample_ids", rawPool);
                List<RawColumnData> rawFiltColumns = loadPreprocessedColumns(conn, FILTERED_DATASET_PATH, filtIdExprT, filtSampleIdsTable, rawPool);
                rawPool.clear();

                assertFalse("Nessuna colonna caricata dal campione completo", rawFullColumns.isEmpty());
                assertFalse("Nessuna colonna caricata dal campione filtrato", rawFiltColumns.isEmpty());

                // Genera le query grezze per questo sottocampione (identiche per tutti gli Analyzer e per entrambi i dataset)
                List<RawQuerySample> rawQueries = generateRawQueries(
                        rawFullColumns, NUM_QUERIES, MAX_QUERY_CELLS, RANDOM_SEED + sampleSize);
                assertFalse("Impossibile generare query valide dal campione", rawQueries.isEmpty());

                for (int aIdx = 0; aIdx < analyzers.size(); aIdx++) {
                    AnalyzerConfig cfg = analyzers.get(aIdx);
                    StringPool tokenPool = new StringPool();

                    List<AnalyzedColumnData> fullColumns = analyzeColumns(rawFullColumns, cfg.analyzer, tokenPool);
                    List<AnalyzedColumnData> filtColumns = analyzeColumns(rawFiltColumns, cfg.analyzer, tokenPool);
                    tokenPool.clear();

                    List<QueryTerms> analyzedQueries = analyzeQueries(rawQueries, cfg.analyzer);
                    assertFalse("Nessuna query valida dopo tokenizzazione con " + cfg.name, analyzedQueries.isEmpty());

                    Path fullIndexDir = tempDir.resolve("idx_full_" + sampleSize + "_" + aIdx);
                    Path filtIndexDir = tempDir.resolve("idx_filt_" + sampleSize + "_" + aIdx);

                    // Costruisce gli indici Lucene usando lo stesso Analyzer passato al costruttore di Indexer
                    indexColumnsToLucene(fullColumns, fullIndexDir, cfg.analyzer);
                    indexColumnsToLucene(filtColumns, filtIndexDir, cfg.analyzer);

                    QueryInterrogator fullInterrogator = new QueryInterrogator(fullIndexDir.toString());
                    QueryInterrogator filtInterrogator = new QueryInterrogator(filtIndexDir.toString());

                    try {
                        for (int k : K_VALUES) {
                            LuceneEvalAccumulator luceneFullVsGtFull = new LuceneEvalAccumulator();
                            LuceneEvalAccumulator luceneFiltVsGtFilt = new LuceneEvalAccumulator();
                            LuceneEvalAccumulator luceneFiltVsGtFull = new LuceneEvalAccumulator();

                            for (QueryTerms queryKeys : analyzedQueries) {
                                List<GroundTruthEntry> gtFull = computeLuceneEquivalentGroundTruth(fullColumns, queryKeys);
                                List<GroundTruthEntry> gtFilt = computeLuceneEquivalentGroundTruth(filtColumns, queryKeys);

                                long t0 = System.nanoTime();
                                List<JoinableColumn> resFull = fullInterrogator.searchJoinable(queryKeys, k);
                                long dtFull = System.nanoTime() - t0;

                                long t1 = System.nanoTime();
                                List<JoinableColumn> resFilt = filtInterrogator.searchJoinable(queryKeys, k);
                                long dtFilt = System.nanoTime() - t1;

                                evaluateLuceneTopDocs(resFull, gtFull, k, dtFull, luceneFullVsGtFull);
                                evaluateLuceneTopDocs(resFilt, gtFilt, k, dtFilt, luceneFiltVsGtFilt);
                                evaluateLuceneTopDocs(resFilt, gtFull, k, dtFilt, luceneFiltVsGtFull);
                            }

                            // Verifica coerenza esatta tra MergeList (Lucene) e Brute-Force a parità di dataset e Analyzer
                            assertEquals(
                                    "ScoreMatch non 100% su Full (sample=" + sampleSize + ", analyzer=" + cfg.name + ", k=" + k + ")",
                                    1.0, luceneFullVsGtFull.exactScoreRate(), 1e-9);
                            assertEquals(
                                    "MAP@k non 1.0 su Full (sample=" + sampleSize + ", analyzer=" + cfg.name + ", k=" + k + ")",
                                    1.0, luceneFullVsGtFull.avgMapAtK(), 1e-9);

                            assertEquals(
                                    "ScoreMatch non 100% su Filt (sample=" + sampleSize + ", analyzer=" + cfg.name + ", k=" + k + ")",
                                    1.0, luceneFiltVsGtFilt.exactScoreRate(), 1e-9);
                            assertEquals(
                                    "MAP@k non 1.0 su Filt (sample=" + sampleSize + ", analyzer=" + cfg.name + ", k=" + k + ")",
                                    1.0, luceneFiltVsGtFilt.avgMapAtK(), 1e-9);

                            summaryRows.add(String.format(Locale.US,
                                    "| %6d | %-16s | %2d | %7d | %7d | %6.4f | %6.4f | %6.4f | %6.4f | %9.2f%% | %7.4f | %6.3f ms | %6.3f ms |",
                                    sampleSize,
                                    cfg.name,
                                    k,
                                    fullColumns.size(),
                                    filtColumns.size(),
                                    luceneFiltVsGtFull.avgPrecisionAtK(),
                                    luceneFiltVsGtFull.avgRecallAtK(),
                                    luceneFiltVsGtFull.avgMapAtK(),
                                    luceneFiltVsGtFull.avgMrr(),
                                    luceneFiltVsGtFull.exactScoreRate() * 100.0,
                                    luceneFiltVsGtFull.avgContainmentMae(),
                                    luceneFullVsGtFull.avgLatencyMs(),
                                    luceneFiltVsGtFull.avgLatencyMs()));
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
                stmt.execute("DROP TABLE IF EXISTS sample_ids");
                stmt.execute("DROP TABLE IF EXISTS filt_sample_ids");
                System.gc();
            }
        } finally {
            for (AnalyzerConfig cfg : analyzers) {
                cfg.analyzer.close();
            }
            deleteDirectoryRecursively(tempDir);
        }

        System.out.println("\n======================================== REPORT VALUTAZIONE ANALYZER & TOP-K ========================================");
        System.out.println("| Sample | Analyzer         |  k | DocFull | DocFilt | P@k    | R@k    | MAP@k  | MRR    | ScoreMatch | ContMAE | LatFull   | LatFilt   |");
        System.out.println("|--------|------------------|----|---------|---------|--------|--------|--------|--------|------------|---------|-----------|-----------|");
        for (String row : summaryRows) {
            System.out.println(row);
        }
        System.out.println("=======================================================================================================================\n");
    }

    /**
     * Definisce gli Analyzer passabili ai diversi costruttori di Indexer.
     */
    private List<AnalyzerConfig> buildIndexerAnalyzerConfigs() throws IOException {
        List<AnalyzerConfig> list = new ArrayList<>();

        // 1. Costruttore default di Indexer: cella intera + lowercase
        Analyzer defaultKeywordLower = CustomAnalyzer.builder()
                .withTokenizer("keyword")
                .addTokenFilter("lowercase")
                .build();
        list.add(new AnalyzerConfig("Default(Keyword)", defaultKeywordLower));

        // 2. Costruttore con Whitespace + LowerCase (mantiene numeri e punteggiatura, spezza sugli spazi)
        Analyzer whitespaceLower = CustomAnalyzer.builder()
                .withTokenizer("whitespace")
                .addTokenFilter("lowercase")
                .build();
        list.add(new AnalyzerConfig("Whitespace+Lower", whitespaceLower));

        // 3. Costruttore con SimpleAnalyzer / Letter + LowerCase (solo sequenze di lettere)
        Analyzer simpleLetterLower = CustomAnalyzer.builder()
                .withTokenizer("letter")
                .addTokenFilter("lowercase")
                .build();
        list.add(new AnalyzerConfig("Simple(Letter)", simpleLetterLower));

        // 4. Costruttore con StandardAnalyzer (tokenizzazione standard + rimozione stopword inglesi)
        list.add(new AnalyzerConfig("StandardAnalyzer", new StandardAnalyzer()));

        return list;
    }

    private List<AnalyzedColumnData> analyzeColumns(
            List<RawColumnData> rawColumns, Analyzer analyzer, StringPool pool) throws IOException {
        List<AnalyzedColumnData> result = new ArrayList<>(rawColumns.size());
        for (RawColumnData raw : rawColumns) {
            TokenSet tokens = new TokenSet();
            for (String cellValue : raw.rawValues) {
                extractTokens(analyzer, cellValue, tokens, pool);
            }
            result.add(new AnalyzedColumnData(raw.docId, raw.tableId, raw.column, tokens));
        }
        return result;
    }

    private List<QueryTerms> analyzeQueries(
            List<RawQuerySample> rawQueries, Analyzer analyzer) throws IOException {
        List<QueryTerms> result = new ArrayList<>(rawQueries.size());
        for (RawQuerySample rq : rawQueries) {
            TokenSet tokens = new TokenSet();
            for (String rawCell : rq.sampledRawValues) {
                extractTokens(analyzer, rawCell, tokens, null);
            }
            if (!tokens.isEmpty()) {
                QueryTerms qt = new QueryTerms();
                for (String tok : tokens) {
                    qt.put(tok, tok);
                }
                result.add(qt);
            }
        }
        return result;
    }

    private void extractTokens(
            Analyzer analyzer, String text, TokenSet outTokens, StringPool pool) throws IOException {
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
            List<AnalyzedColumnData> allColumns, QueryTerms queryKeys) {

        Set<String> qSet = queryKeys.keySet();
        int qSize = qSet.size();
        List<GroundTruthEntry> matches = new ArrayList<>();

        for (AnalyzedColumnData col : allColumns) {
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
            LuceneEvalAccumulator acc) {

        if (groundTruth.isEmpty()) {
            double p = topDocsResults.isEmpty() ? 1.0 : 0.0;
            acc.addQueryMetrics(p, 1.0, p, p, topDocsResults.size(), 0, 0.0, latencyNanos);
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

        acc.addQueryMetrics(pAtK, rAtK, apAtK, reciprocalRank, evalLimit, exactScoreMatches, containmentMae, latencyNanos);
    }

    private List<RawQuerySample> generateRawQueries(
            List<RawColumnData> sourceColumns,
            int numQueries,
            int maxCellsPerQuery,
            long seed) {

        Random rng = new Random(seed);
        List<RawColumnData> validSources = sourceColumns.stream()
                .filter(c -> c.rawValues.size() >= 3)
                .collect(Collectors.toList());

        if (validSources.isEmpty()) {
            return Collections.emptyList();
        }

        List<RawQuerySample> queries = new ArrayList<>();
        for (int q = 0; q < numQueries; q++) {
            RawColumnData targetCol = validSources.get(rng.nextInt(validSources.size()));
            List<String> pool = new ArrayList<>(targetCol.rawValues);
            Collections.shuffle(pool, rng);

            int take = Math.min(maxCellsPerQuery, Math.max(2, rng.nextInt(pool.size()) + 1));
            List<String> sampledValues = new ArrayList<>(pool.subList(0, take));

            RawColumnData noiseCol = validSources.get(rng.nextInt(validSources.size()));
            List<String> noisePool = noiseCol.rawValues;
            sampledValues.add(noisePool.get(rng.nextInt(noisePool.size())));

            queries.add(new RawQuerySample(sampledValues));
        }
        return queries;
    }

    private List<RawColumnData> loadRawColumns(
            Connection conn, String parquetPath, String idExprT, String sampleIdsTable, StringPool pool) throws SQLException {
        ColumnRawMap grouped = new ColumnRawMap();
        String sql = String.format(
                "WITH sampled_tables AS (" +
                "  SELECT %s AS table_id, t.cells " +
                "  FROM read_parquet('%s') t " +
                "  SEMI JOIN %s s ON %s = s.resolved_id" +
                ") " +
                "SELECT st.table_id, " +
                "CAST(c.Coordinates.\"column\" AS INTEGER) AS col_idx, " +
                "c.cleanedText AS val " +
                "FROM sampled_tables st, UNNEST(st.cells) AS u(c) " +
                "WHERE COALESCE(c.isHeader, false) = false",
                idExprT, escapeSql(parquetPath), sampleIdsTable, idExprT);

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
                grouped.computeIfAbsent(new ColumnKey(internedId, colIdx), k -> new RawCellList())
                       .add(internedVal);
            }
        }

        List<RawColumnData> result = new ArrayList<>(grouped.size());
        int docId = 0;
        for (ColumnKey key : grouped.keySet()) {
            result.add(new RawColumnData(docId++, key.tableId, key.column, grouped.get(key)));
        }
        return result;
    }

    private List<RawColumnData> loadPreprocessedColumns(
            Connection conn, String parquetPath, String idExprT, String sampleIdsTable, StringPool pool) throws SQLException {
        ColumnRawMap grouped = new ColumnRawMap();
        String sql = String.format(
                "WITH sampled_tables AS (" +
                "  SELECT %s AS table_id, t.columns " +
                "  FROM read_parquet('%s') t " +
                "  SEMI JOIN %s s ON %s = s.resolved_id" +
                ") " +
                "SELECT st.table_id, " +
                "col.col_idx AS col_idx, " +
                "tok AS val " +
                "FROM sampled_tables st, UNNEST(st.columns) AS u(col), UNNEST(col.tokens) AS v(tok)",
                idExprT, escapeSql(parquetPath), sampleIdsTable, idExprT);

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
                grouped.computeIfAbsent(new ColumnKey(internedId, colIdx), k -> new RawCellList())
                       .add(internedVal);
            }
        }

        List<RawColumnData> result = new ArrayList<>(grouped.size());
        int docId = 0;
        for (ColumnKey key : grouped.keySet()) {
            result.add(new RawColumnData(docId++, key.tableId, key.column, grouped.get(key)));
        }
        return result;
    }

    private void indexColumnsToLucene(
            List<AnalyzedColumnData> columns, Path indexDir, Analyzer analyzer) throws Exception {
        try (Directory dir = FSDirectory.open(indexDir);
             IndexWriter writer = new IndexWriter(dir,
                     new IndexWriterConfig(analyzer).setOpenMode(IndexWriterConfig.OpenMode.CREATE))) {
            for (AnalyzedColumnData col : columns) {
                Document doc = new Document();
                doc.add(new StringField("id", col.tableId, Field.Store.YES));
                doc.add(new StoredField("colonna", col.column));
                for (String token : col.analyzedTokens) {
                    doc.add(new TextField("contenuto", token, Field.Store.YES));
                }
                writer.addDocument(doc);
            }
            writer.commit();
        }
    }

    private String resolveIdExpression(Connection conn, String parquetPath, String alias) throws SQLException {
        Set<String> cols = new HashSet<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "DESCRIBE SELECT * FROM read_parquet('" + escapeSql(parquetPath) + "')")) {
            while (rs.next()) {
                cols.add(rs.getString("column_name"));
            }
        }
        String prefix = (alias == null || alias.isEmpty()) ? "" : alias + ".";
        if (cols.contains("id")) {
            return "CAST(" + prefix + "id AS VARCHAR)";
        }
        if (cols.contains("_id")) {
            return "COALESCE(TRY_CAST(" + prefix + "_id.\"$oid\" AS VARCHAR), CAST(" + prefix + "_id AS VARCHAR))";
        }
        throw new IllegalStateException("Nessuna colonna 'id' o '_id' trovata in " + parquetPath);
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