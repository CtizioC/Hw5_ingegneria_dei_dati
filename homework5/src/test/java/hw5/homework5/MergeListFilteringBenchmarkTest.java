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
 * Suite di valutazione dedicata alla scalabilità (da 100 a 10.000 tabelle) e all'impatto
 * della riduzione del corpus (-40% colonne) introdotta dal preprocessing.
 */
public class MergeListFilteringBenchmarkTest extends TestCase {

    /** Dimensioni crescenti dei sottocampioni di tabelle da valutare. */
    private static final int[] SAMPLE_SIZES = {100, 500, 1000, 5000, 10000};
    /** Soglie di taglio top-k valutate. */
    private static final int[] K_VALUES = {5, 10, 20};
    /** Seed deterministici usati per costruire 3 partizioni disgiunte del dataset. */
    private static final long[] RANDOM_SEEDS = {42L, 101L, 2026L};
    /** Numero di query sintetiche generate per ciascun seed. */
    private static final int NUM_QUERIES_PER_SEED = 50;
    /** Numero massimo di celle campionate per comporre ciascuna query. */
    private static final int MAX_QUERY_CELLS = 8;
    /** Percorso del file CSV in cui vengono esportate tutte le metriche aggregate. */
    private static final Path CSV_OUTPUT_PATH = Paths.get("target", "mergelist_filtering_benchmark.csv");

    /**
     * Costruisce un'istanza del test JUnit 3.
     *
     * @param testName nome del metodo di test da eseguire
     */
    public MergeListFilteringBenchmarkTest(String testName) {
        super(testName);
    }

    /**
     * Restituisce la suite contenente tutti i metodi di test di questa classe.
     *
     * @return oggetto {@link TestSuite} per JUnit
     */
    public static Test suite() {
        return new TestSuite(MergeListFilteringBenchmarkTest.class);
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
     * Esegue il benchmark su tutte le combinazioni {@code SampleSize × Seed × Analyzer × k},
     * confrontando l'indice filtrato contro la ground truth del dataset completo.
     *
     * @throws Exception in caso di errore durante il campionamento, l'indicizzazione o la ricerca
     */
    public void testScalabilityAndFilteringImpact() throws Exception {
        if (!ParquetSampleLoader.datasetsExist()) {
            System.out.println("Test saltato: dataset Parquet non trovati.");
            return;
        }

        Path tempDir = Files.createTempDirectory("mergelist_filtering_bench_");
        List<AnalyzerConfig> analyzers = IrEvaluationSupport.buildTokenAnalyzerConfigs();
        Map<String, MultiSeedAggregator> aggregators = new LinkedHashMap<>();

        int maxSampleSize = SAMPLE_SIZES[SAMPLE_SIZES.length - 1];
        int totalPoolTarget = maxSampleSize * RANDOM_SEEDS.length;

        try (Connection conn = ParquetSampleLoader.openDuckDbConnection()) {
            List<String> allPoolIds = ParquetSampleLoader.initializeMasterPool(conn, totalPoolTarget, 42L);
            int seedBlockSize = allPoolIds.size() / RANDOM_SEEDS.length;

            for (int sampleSize : SAMPLE_SIZES) {
                for (int sIdx = 0; sIdx < RANDOM_SEEDS.length; sIdx++) {
                    long seed = RANDOM_SEEDS[sIdx];
                    int blockStart = sIdx * seedBlockSize;
                    List<String> sliceIds = allPoolIds.subList(blockStart, blockStart + Math.min(sampleSize, seedBlockSize));

                    SamplePair sample = ParquetSampleLoader.loadSampleSlice(conn, sliceIds);
                    List<RawQuerySample> rawQueries = IrEvaluationSupport.generateRawQueries(
                            sample.fullColumns, NUM_QUERIES_PER_SEED, MAX_QUERY_CELLS, seed + sampleSize);

                    System.out.println(String.format(Locale.US,
                            "[FilteringBenchmark] Sample=%5d | Seed=%4d | DocFull=%6d | DocFilt=%6d",
                            sampleSize, seed, sample.fullColumns.size(), sample.filtColumns.size()));
                    System.out.flush();

                    for (int aIdx = 0; aIdx < analyzers.size(); aIdx++) {
                        AnalyzerConfig cfg = analyzers.get(aIdx);
                        StringPool tokenPool = new StringPool();

                        List<AnalyzedColumnData> fullCols =
                                IrEvaluationSupport.analyzeColumnsSinglePass(sample.fullColumns, cfg.analyzer, tokenPool);
                        List<AnalyzedColumnData> filtCols =
                                IrEvaluationSupport.analyzeColumnsSinglePass(sample.filtColumns, cfg.analyzer, tokenPool);
                        tokenPool.clear();

                        Path fullIndexDir = tempDir.resolve("idx_full_" + sampleSize + "_" + seed + "_" + aIdx);
                        Path filtIndexDir = tempDir.resolve("idx_filt_" + sampleSize + "_" + seed + "_" + aIdx);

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

                                String key = sampleSize + "|" + cfg.name + "|" + k;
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
            }
        } finally {
            IrEvaluationSupport.closeAnalyzers(analyzers);
            ParquetSampleLoader.deleteDirectoryRecursively(tempDir);
        }

        printAndExportBenchmarkTables(aggregators);
    }

    /**
     * Stampa su console le due tabelle riassuntive (riduzione del corpus / scalabilità temporale
     * e qualità del retrieval al crescere della scala) ed esporta i dati in {@link #CSV_OUTPUT_PATH}.
     *
     * @param aggregators mappa {@code "SampleSize|Analyzer|k" -> MultiSeedAggregator} con i dati aggregati
     * @throws Exception in caso di errore durante la scrittura del file CSV
     */
    private void printAndExportBenchmarkTables(Map<String, MultiSeedAggregator> aggregators) throws Exception {
        System.out.println("\n=== TABELLA 1: RIDUZIONE DEL CORPUS E SCALABILITA' TEMPORALE (StandardAnalyzer, k=10) ===");
        System.out.println("| Sample | DocFull | DocFilt | Riduzione | BuildFull  | BuildFilt  | LatFull   | LatFilt   |");
        System.out.println("|--------|---------|---------|-----------|------------|------------|-----------|-----------|");

        for (Map.Entry<String, MultiSeedAggregator> entry : aggregators.entrySet()) {
            String[] parts = entry.getKey().split("\\|");
            if (!"StandardAnalyzer".equals(parts[1]) || !"10".equals(parts[2])) {
                continue;
            }
            int sampleSize = Integer.parseInt(parts[0]);
            MultiSeedAggregator agg = entry.getValue();
            double docFull = MultiSeedAggregator.mean(agg.docFullList);
            double docFilt = MultiSeedAggregator.mean(agg.docFiltList);
            double reductionPct = docFull == 0 ? 0.0 : (1.0 - docFilt / docFull) * 100.0;

            System.out.println(String.format(Locale.US,
                    "| %6d | %7.0f | %7.0f | %8.1f%% | %7.1f ms | %7.1f ms | %6.3f ms | %6.3f ms |",
                    sampleSize,
                    docFull,
                    docFilt,
                    reductionPct,
                    MultiSeedAggregator.mean(agg.buildFullMsList),
                    MultiSeedAggregator.mean(agg.buildFiltMsList),
                    MultiSeedAggregator.mean(agg.latFullList),
                    MultiSeedAggregator.mean(agg.latFiltList)));
        }

        System.out.println("\n=== TABELLA 2: QUALITA' DEL RETRIEVAL AL VARIARE DELLA SCALA (3 Seed x " + NUM_QUERIES_PER_SEED + " Query) ===");
        System.out.println("| Sample | Analyzer         |  k | P@k (mean ± std) | R@k (mean ± std) | MAP@k (mean ± std) | MRR (mean ± std) | ScoreMatch | ContMAE |");
        System.out.println("|--------|------------------|----|------------------|------------------|--------------------|------------------|------------|---------|");

        List<String> csvHeaders = Arrays.asList(
                "Sample", "Analyzer", "k", "DocFull", "DocFilt", "Reduction_pct",
                "P_mean", "P_std", "R_mean", "R_std", "MAP_mean", "MAP_std", "MRR_mean", "MRR_std",
                "ScoreMatch_pct", "ContMAE", "BuildFull_ms", "BuildFilt_ms", "LatFull_ms", "LatFilt_ms");
        List<List<String>> csvRows = new ArrayList<>();

        for (Map.Entry<String, MultiSeedAggregator> entry : aggregators.entrySet()) {
            String[] parts = entry.getKey().split("\\|");
            int sampleSize = Integer.parseInt(parts[0]);
            String analyzerName = parts[1];
            int k = Integer.parseInt(parts[2]);
            MultiSeedAggregator agg = entry.getValue();

            double docFull = MultiSeedAggregator.mean(agg.docFullList);
            double docFilt = MultiSeedAggregator.mean(agg.docFiltList);
            double reductionPct = docFull == 0 ? 0.0 : (1.0 - docFilt / docFull) * 100.0;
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
                    "| %6d | %-16s | %2d | %6.3f \u00B1 %6.3f  | %6.3f \u00B1 %6.3f  | %6.3f \u00B1 %6.3f    | %6.3f \u00B1 %6.3f  | %9.2f%% | %7.4f |",
                    sampleSize, analyzerName, k, pMean, pStd, rMean, rStd, mapMean, mapStd, mrrMean, mrrStd, scoreMatch, contMae));

            csvRows.add(Arrays.asList(
                    String.valueOf(sampleSize),
                    analyzerName,
                    String.valueOf(k),
                    String.format(Locale.US, "%.0f", docFull),
                    String.format(Locale.US, "%.0f", docFilt),
                    String.format(Locale.US, "%.2f", reductionPct),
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
                    String.format(Locale.US, "%.3f", MultiSeedAggregator.mean(agg.latFullList)),
                    String.format(Locale.US, "%.3f", MultiSeedAggregator.mean(agg.latFiltList))
            ));
        }

        IrEvaluationSupport.writeCsv(CSV_OUTPUT_PATH, csvHeaders, csvRows);
        System.out.println("\n[CSV] Risultati esportati in: " + CSV_OUTPUT_PATH.toAbsolutePath() + "\n");
        System.out.flush();
    }
}