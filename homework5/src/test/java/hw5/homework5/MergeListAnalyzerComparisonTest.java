package hw5.homework5;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import hw5.homework5.IrEvaluationSupport.AnalyzedColumnData;
import hw5.homework5.IrEvaluationSupport.AnalyzerConfig;
import hw5.homework5.IrEvaluationSupport.GroundTruthEntry;
import hw5.homework5.IrEvaluationSupport.MultiSeedAggregator;
import hw5.homework5.IrEvaluationSupport.QueryTerms;
import hw5.homework5.IrEvaluationSupport.RawQuerySample;
import hw5.homework5.IrEvaluationSupport.SeedRunMetrics;
import hw5.homework5.ParquetSampleLoader.SamplePair;
import hw5.homework5.ParquetSampleLoader.StringPool;
import hw5.homework5.QueryInterrogator.JoinableColumn;
import junit.framework.Test;
import junit.framework.TestCase;
import junit.framework.TestSuite;
import junit.textui.TestRunner;

/**
 * Suite di valutazione dedicata al confronto tra i 4 Analyzer Lucene
 * ({@code Default(Keyword)}, {@code Whitespace+Lower}, {@code Simple(Letter)}, {@code StandardAnalyzer})
 * su dimensione fissa di sottocampione, misurando qualità IR, vocabolario, tempi di build e latenza.
 */
public class MergeListAnalyzerComparisonTest extends TestCase {

    /** Numero di tabelle campionate per ciascun seed nel confronto analyzer. */
    private static final int SAMPLE_SIZE = 5000;
    /** Soglie di taglio top-k valutate. */
    private static final int[] K_VALUES = {5, 10, 20};
    /** Seed deterministici usati per costruire 3 partizioni disgiunte del dataset. */
    private static final long[] RANDOM_SEEDS = {42L, 101L, 2026L};
    /** Numero di query sintetiche generate per ciascun seed. */
    private static final int NUM_QUERIES_PER_SEED = 50;
    /** Numero massimo di celle campionate per comporre ciascuna query. */
    private static final int MAX_QUERY_CELLS = 8;
    /** Percorso del file CSV in cui vengono esportate tutte le metriche aggregate. */
    private static final Path CSV_OUTPUT_PATH = Paths.get("target", "mergelist_analyzer_comparison.csv");

    /**
     * Costruisce un'istanza del test JUnit 3.
     *
     * @param testName nome del metodo di test da eseguire
     */
    public MergeListAnalyzerComparisonTest(String testName) {
        super(testName);
    }

    /**
     * Restituisce la suite contenente tutti i metodi di test di questa classe.
     *
     * @return oggetto {@link TestSuite} per JUnit
     */
    public static Test suite() {
        return new TestSuite(MergeListAnalyzerComparisonTest.class);
    }

    /**
     * Entry-point per l'esecuzione diretta della suite da riga di comando.
     *
     * @param args argomenti da riga di comando (non utilizzati)
     */
    public static void main(String[] args) {
        TestRunner.run(suite());
    }

    /**
     * Esegue il benchmark comparativo sui 4 Analyzer attraverso i 3 seed disgiunti,
     * costruendo gli indici reali su disco e raccogliendo metriche IR e prestazionali.
     *
     * @throws Exception in caso di errore durante il campionamento, l'indicizzazione o la ricerca
     */
    public void testCompareLuceneAnalyzers() throws Exception {
        if (!ParquetSampleLoader.datasetsExist()) {
            System.out.println("Test saltato: dataset Parquet non trovati.");
            return;
        }

        Path tempDir = Files.createTempDirectory("mergelist_analyzer_cmp_");
        List<AnalyzerConfig> analyzers = IrEvaluationSupport.buildAllAnalyzerConfigs();
        Map<String, MultiSeedAggregator> aggregators = new LinkedHashMap<>();

        int totalPoolTarget = SAMPLE_SIZE * RANDOM_SEEDS.length;

        try (Connection conn = ParquetSampleLoader.openDuckDbConnection()) {
            List<String> allPoolIds = ParquetSampleLoader.initializeMasterPool(conn, totalPoolTarget, 42L);
            int seedBlockSize = allPoolIds.size() / RANDOM_SEEDS.length;

            for (int sIdx = 0; sIdx < RANDOM_SEEDS.length; sIdx++) {
                long seed = RANDOM_SEEDS[sIdx];
                int blockStart = sIdx * seedBlockSize;
                List<String> sliceIds = allPoolIds.subList(blockStart, blockStart + Math.min(SAMPLE_SIZE, seedBlockSize));

                SamplePair sample = ParquetSampleLoader.loadSampleSlice(conn, sliceIds);
                List<RawQuerySample> rawQueries = IrEvaluationSupport.generateRawQueries(
                        sample.fullColumns, NUM_QUERIES_PER_SEED, MAX_QUERY_CELLS, seed + SAMPLE_SIZE);

                System.out.println(String.format(Locale.US,
                        "[AnalyzerComparison] Seed=%d | DocFull=%d | DocFilt=%d",
                        seed, sample.fullColumns.size(), sample.filtColumns.size()));
                System.out.flush();

                for (int aIdx = 0; aIdx < analyzers.size(); aIdx++) {
                    AnalyzerConfig cfg = analyzers.get(aIdx);
                    StringPool tokenPool = new StringPool();

                    List<AnalyzedColumnData> fullCols =
                            IrEvaluationSupport.analyzeColumnsSinglePass(sample.fullColumns, cfg.analyzer, tokenPool);
                    List<AnalyzedColumnData> filtCols =
                            IrEvaluationSupport.analyzeColumnsSinglePass(sample.filtColumns, cfg.analyzer, tokenPool);
                    tokenPool.clear();

                    Path fullIndexDir = tempDir.resolve("idx_full_" + seed + "_" + aIdx);
                    Path filtIndexDir = tempDir.resolve("idx_filt_" + seed + "_" + aIdx);

                    ParquetSampleLoader.prepareIndexerView(conn, false);
                    long tBuildFull = System.nanoTime();
                    Indexer fullIndexer = new Indexer(fullIndexDir.toString(), cfg.analyzer);
                    try {
                        fullIndexer.indexParquet(conn);
                    } finally {
                        fullIndexer.close();
                    }
                    double buildFullMs = (System.nanoTime() - tBuildFull) / 1_000_000.0;

                    ParquetSampleLoader.prepareIndexerView(conn, true);
                    long tBuildFilt = System.nanoTime();
                    Indexer filtIndexer = new Indexer(filtIndexDir.toString(), cfg.analyzer);
                    try {
                        filtIndexer.indexParquet(conn);
                    } finally {
                        filtIndexer.close();
                    }
                    double buildFiltMs = (System.nanoTime() - tBuildFilt) / 1_000_000.0;

                    int vocabFilt = IrEvaluationSupport.countDistinctIndexTerms(filtIndexDir, "contenuto");
                    long sizeFiltKb = IrEvaluationSupport.computeDirectorySizeKb(filtIndexDir);

                    QueryInterrogator fullInterrogator = new QueryInterrogator(fullIndexDir.toString());
                    QueryInterrogator filtInterrogator = new QueryInterrogator(filtIndexDir.toString());

                    try {
                        List<QueryTerms> analyzedQueries = IrEvaluationSupport.buildNormalizedAnalyzedQueries(
                                rawQueries, fullInterrogator, cfg.analyzer);

                        for (int k : K_VALUES) {
                            SeedRunMetrics fullRun = new SeedRunMetrics();
                            fullRun.buildTimeMs = buildFullMs;

                            SeedRunMetrics filtVsFullGt = new SeedRunMetrics();
                            filtVsFullGt.buildTimeMs = buildFiltMs;
                            filtVsFullGt.vocabTerms = vocabFilt;
                            filtVsFullGt.indexSizeKb = sizeFiltKb;

                            for (int qIdx = 0; qIdx < rawQueries.size(); qIdx++) {
                                RawQuerySample rq = rawQueries.get(qIdx);
                                QueryTerms qKeys = analyzedQueries.get(qIdx);
                                if (qKeys.isEmpty()) {
                                    continue;
                                }

                                List<GroundTruthEntry> gtFull = IrEvaluationSupport.computeLuceneEquivalentGroundTruth(
                                        fullCols, qKeys, rq.sourceTableId, rq.sourceColumn);

                                long t0 = System.nanoTime();
                                List<JoinableColumn> rawResFull = fullInterrogator.searchJoinable(qKeys, k + 1);
                                long dtFull = System.nanoTime() - t0;

                                long t1 = System.nanoTime();
                                List<JoinableColumn> rawResFilt = filtInterrogator.searchJoinable(qKeys, k + 1);
                                long dtFilt = System.nanoTime() - t1;

                                List<JoinableColumn> resFull = IrEvaluationSupport.excludeSourceColumn(
                                        rawResFull, rq.sourceTableId, rq.sourceColumn, k);
                                List<JoinableColumn> resFilt = IrEvaluationSupport.excludeSourceColumn(
                                        rawResFilt, rq.sourceTableId, rq.sourceColumn, k);

                                IrEvaluationSupport.evaluateLuceneTopDocs(resFull, gtFull, k, dtFull, fullRun);
                                IrEvaluationSupport.evaluateLuceneTopDocs(resFilt, gtFull, k, dtFilt, filtVsFullGt);
                            }

                            String key = cfg.name + "|" + k;
                            MultiSeedAggregator agg = aggregators.computeIfAbsent(key, x -> new MultiSeedAggregator());
                            agg.addSeedRun(fullCols.size(), filtCols.size(), fullRun, filtVsFullGt);
                        }
                    } finally {
                        fullInterrogator.close();
                        filtInterrogator.close();
                        ParquetSampleLoader.deleteDirectoryRecursively(fullIndexDir);
                        ParquetSampleLoader.deleteDirectoryRecursively(filtIndexDir);
                    }
                }

                ParquetSampleLoader.dropSampleTables(conn);
                System.gc();
            }
        } finally {
            IrEvaluationSupport.closeAnalyzers(analyzers);
            ParquetSampleLoader.deleteDirectoryRecursively(tempDir);
        }

        printAndExportAnalyzerTables(aggregators);
    }

    /**
     * Stampa su console le due tabelle riassuntive (qualità del retrieval e costi di indicizzazione)
     * ed esporta i risultati completi nel file CSV {@link #CSV_OUTPUT_PATH}.
     *
     * @param aggregators mappa {@code "Analyzer|k" -> MultiSeedAggregator} con i dati aggregati
     * @throws Exception in caso di errore durante la scrittura del file CSV
     */
    private void printAndExportAnalyzerTables(Map<String, MultiSeedAggregator> aggregators) throws Exception {
        System.out.println("\n=== TABELLA A: CONFRONTO ANALYZER - QUALITA' RETRIEVAL (Sample=" + SAMPLE_SIZE + ", 3 Seed x " + NUM_QUERIES_PER_SEED + " Query) ===");
        System.out.println("| Analyzer         |  k | P@k (mean ± std) | R@k (mean ± std) | MAP@k (mean ± std) | MRR (mean ± std) | ScoreMatch | ContMAE |");
        System.out.println("|------------------|----|------------------|------------------|--------------------|------------------|------------|---------|");

        List<String> csvHeaders = Arrays.asList(
                "Sample", "Analyzer", "k", "DocFull", "DocFilt",
                "P_mean", "P_std", "R_mean", "R_std", "MAP_mean", "MAP_std", "MRR_mean", "MRR_std",
                "ScoreMatch_pct", "ContMAE", "BuildFull_ms", "BuildFilt_ms", "VocabFilt_terms", "SizeFilt_KB",
                "LatFull_ms", "LatFilt_ms");
        List<List<String>> csvRows = new ArrayList<>();

        for (Map.Entry<String, MultiSeedAggregator> entry : aggregators.entrySet()) {
            String[] parts = entry.getKey().split("\\|");
            String analyzerName = parts[0];
            int k = Integer.parseInt(parts[1]);
            MultiSeedAggregator agg = entry.getValue();

            double pMean = MultiSeedAggregator.mean(agg.pList);
            double pStd = MultiSeedAggregator.std(agg.pList);
            double rMean = MultiSeedAggregator.mean(agg.rList);
            double rStd = MultiSeedAggregator.std(agg.rList);
            double mapMean = MultiSeedAggregator.mean(agg.mapList);
            double mapStd = MultiSeedAggregator.std(agg.mapList);
            double mrrMean = MultiSeedAggregator.mean(agg.mrrList);
            double mrrStd = MultiSeedAggregator.std(agg.mrrList);
            double scoreMatch = MultiSeedAggregator.mean(agg.scoreMatchList);
            double contMae = MultiSeedAggregator.mean(agg.contMaeList);

            System.out.println(String.format(Locale.US,
                    "| %-16s | %2d | %6.3f \u00B1 %6.3f  | %6.3f \u00B1 %6.3f  | %6.3f \u00B1 %6.3f    | %6.3f \u00B1 %6.3f  | %9.2f%% | %7.4f |",
                    analyzerName, k, pMean, pStd, rMean, rStd, mapMean, mapStd, mrrMean, mrrStd, scoreMatch, contMae));

            csvRows.add(Arrays.asList(
                    String.valueOf(SAMPLE_SIZE),
                    analyzerName,
                    String.valueOf(k),
                    String.format(Locale.US, "%.0f", MultiSeedAggregator.mean(agg.docFullList)),
                    String.format(Locale.US, "%.0f", MultiSeedAggregator.mean(agg.docFiltList)),
                    String.format(Locale.US, "%.4f", pMean),
                    String.format(Locale.US, "%.4f", pStd),
                    String.format(Locale.US, "%.4f", rMean),
                    String.format(Locale.US, "%.4f", rStd),
                    String.format(Locale.US, "%.4f", mapMean),
                    String.format(Locale.US, "%.4f", mapStd),
                    String.format(Locale.US, "%.4f", mrrMean),
                    String.format(Locale.US, "%.4f", mrrStd),
                    String.format(Locale.US, "%.2f", scoreMatch),
                    String.format(Locale.US, "%.5f", contMae),
                    String.format(Locale.US, "%.2f", MultiSeedAggregator.mean(agg.buildFullMsList)),
                    String.format(Locale.US, "%.2f", MultiSeedAggregator.mean(agg.buildFiltMsList)),
                    String.format(Locale.US, "%.0f", MultiSeedAggregator.mean(agg.vocabFiltList)),
                    String.format(Locale.US, "%.0f", MultiSeedAggregator.mean(agg.sizeFiltKbList)),
                    String.format(Locale.US, "%.3f", MultiSeedAggregator.mean(agg.latFullList)),
                    String.format(Locale.US, "%.3f", MultiSeedAggregator.mean(agg.latFiltList))
            ));
        }

        System.out.println("\n=== TABELLA B: CONFRONTO ANALYZER - COSTI DI INDICIZZAZIONE E LATENZA (k=10) ===");
        System.out.println("| Analyzer         | DocFull | DocFilt | BuildFull  | BuildFilt  | VocabFilt | SizeFilt | LatFull   | LatFilt   |");
        System.out.println("|------------------|---------|---------|------------|------------|-----------|----------|-----------|-----------|");
        for (Map.Entry<String, MultiSeedAggregator> entry : aggregators.entrySet()) {
            String[] parts = entry.getKey().split("\\|");
            if (!"10".equals(parts[1])) {
                continue;
            }
            MultiSeedAggregator agg = entry.getValue();
            System.out.println(String.format(Locale.US,
                    "| %-16s | %7.0f | %7.0f | %7.1f ms | %7.1f ms | %9.0f | %5.0f KB | %6.3f ms | %6.3f ms |",
                    parts[0],
                    MultiSeedAggregator.mean(agg.docFullList),
                    MultiSeedAggregator.mean(agg.docFiltList),
                    MultiSeedAggregator.mean(agg.buildFullMsList),
                    MultiSeedAggregator.mean(agg.buildFiltMsList),
                    MultiSeedAggregator.mean(agg.vocabFiltList),
                    MultiSeedAggregator.mean(agg.sizeFiltKbList),
                    MultiSeedAggregator.mean(agg.latFullList),
                    MultiSeedAggregator.mean(agg.latFiltList)));
        }

        IrEvaluationSupport.writeCsv(CSV_OUTPUT_PATH, csvHeaders, csvRows);
        System.out.println("\n[CSV] Risultati esportati in: " + CSV_OUTPUT_PATH.toAbsolutePath() + "\n");
        System.out.flush();
    }
}