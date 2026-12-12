package hw5.homework5;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import hw5.homework5.IrEvaluationSupport.AnalyzedColumnData;
import hw5.homework5.IrEvaluationSupport.AnalyzerConfig;
import hw5.homework5.IrEvaluationSupport.GroundTruthEntry;
import hw5.homework5.IrEvaluationSupport.QueryTerms;
import hw5.homework5.IrEvaluationSupport.SeedRunMetrics;
import hw5.homework5.ParquetSampleLoader.RawColumnData;
import hw5.homework5.ParquetSampleLoader.StringPool;
import hw5.homework5.QueryInterrogator.JoinableColumn;
import junit.framework.Test;
import junit.framework.TestCase;
import junit.framework.TestSuite;
import junit.textui.TestRunner;

/**
 * Suite di unit test veloci su dati sintetici per verificare l'esattezza matematica
 * dell'algoritmo MergeList implementato da {@link Indexer} e {@link QueryInterrogator}.
 */
public class MergeListCorrectnessTest extends TestCase {

    /**
     * Costruisce un'istanza del test JUnit 3.
     *
     * @param testName nome del metodo di test da eseguire
     */
    public MergeListCorrectnessTest(String testName) {
        super(testName);
    }

    /**
     * Restituisce la suite contenente tutti i metodi di test di questa classe.
     *
     * @return oggetto {@link TestSuite} per JUnit
     */
    public static Test suite() {
        return new TestSuite(MergeListCorrectnessTest.class);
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
     * Verifica sullo schema completo ({@code cells}) che:
     * 1) le celle marcate come {@code isHeader = true} vengano escluse;
     * 2) i valori duplicati nella stessa colonna vengano contati una sola volta;
     * 3) tutti e 4 gli Analyzer ottengano {@code ScoreMatch = 100%}, {@code MAP@k = 1.0}
     *    e {@code ContMAE = 0.0} rispetto all'intersezione insiemistica esatta.
     *
     * @throws Exception in caso di errore I/O, SQL o Lucene
     */
    public void testExactSetIntersectionFullSchema() throws Exception {
        Path tempDir = Files.createTempDirectory("mergelist_correctness_full_");
        List<AnalyzerConfig> analyzers = IrEvaluationSupport.buildAllAnalyzerConfigs();

        try (Connection conn = ParquetSampleLoader.openDuckDbConnection();
             Statement stmt = conn.createStatement()) {

            stmt.execute(
                    "CREATE TEMP TABLE synthetic_full AS SELECT * FROM (VALUES " +
                    "('t1', [" +
                    "  {'Coordinates': {'column': 0}, 'cleanedText': 'City', 'isHeader': true}," +
                    "  {'Coordinates': {'column': 0}, 'cleanedText': 'Rome', 'isHeader': false}," +
                    "  {'Coordinates': {'column': 0}, 'cleanedText': 'Milan', 'isHeader': false}," +
                    "  {'Coordinates': {'column': 0}, 'cleanedText': 'Rome', 'isHeader': false}," +
                    "  {'Coordinates': {'column': 1}, 'cleanedText': 'Italy', 'isHeader': false}" +
                    "])," +
                    "('t2', [" +
                    "  {'Coordinates': {'column': 0}, 'cleanedText': 'Rome', 'isHeader': false}," +
                    "  {'Coordinates': {'column': 0}, 'cleanedText': 'Naples', 'isHeader': false}," +
                    "  {'Coordinates': {'column': 1}, 'cleanedText': 'Italy', 'isHeader': false}" +
                    "])," +
                    "('t3', [" +
                    "  {'Coordinates': {'column': 0}, 'cleanedText': 'Rome', 'isHeader': false}," +
                    "  {'Coordinates': {'column': 0}, 'cleanedText': 'Milan', 'isHeader': false}," +
                    "  {'Coordinates': {'column': 0}, 'cleanedText': 'Turin', 'isHeader': false}" +
                    "])" +
                    ") AS v(id, cells)");

            StringPool pool = new StringPool();
            List<RawColumnData> rawCols = ParquetSampleLoader.loadFullColumnsFromTable(conn, "synthetic_full", pool);
            assertEquals("Devono essere caricate 5 colonne distinte", 5, rawCols.size());

            for (int i = 0; i < analyzers.size(); i++) {
                AnalyzerConfig cfg = analyzers.get(i);
                Path indexDir = tempDir.resolve("idx_full_" + i);

                stmt.execute("CREATE OR REPLACE TEMP VIEW dataset AS SELECT * FROM synthetic_full");
                Indexer indexer = new Indexer(indexDir.toString(), cfg.analyzer);
                try {
                    indexer.indexParquet(conn);
                } finally {
                    indexer.close();
                }

                List<AnalyzedColumnData> analyzedCols =
                        IrEvaluationSupport.analyzeColumnsSinglePass(rawCols, cfg.analyzer, pool);

                QueryInterrogator interrogator = new QueryInterrogator(indexDir.toString());
                try {
                    QueryTerms qTerms = new QueryTerms();
                    qTerms.put("rome", "rome");
                    qTerms.put("milan", "milan");

                    List<GroundTruthEntry> gt =
                            IrEvaluationSupport.computeLuceneEquivalentGroundTruth(analyzedCols, qTerms, null, -1);
                    List<JoinableColumn> results = interrogator.searchJoinable(qTerms, 10);

                    SeedRunMetrics metrics = new SeedRunMetrics();
                    IrEvaluationSupport.evaluateLuceneTopDocs(results, gt, 10, 0L, metrics);

                    assertEquals("ScoreMatch non 100% con " + cfg.name, 1.0, metrics.exactScoreRate(), 1e-9);
                    assertEquals("MAP@k non 1.0 con " + cfg.name, 1.0, metrics.avgMapAtK(), 1e-9);
                    assertEquals("ContMAE non zero con " + cfg.name, 0.0, metrics.avgContainmentMae(), 1e-9);
                } finally {
                    interrogator.close();
                }
            }
        } finally {
            IrEvaluationSupport.closeAnalyzers(analyzers);
            ParquetSampleLoader.deleteDirectoryRecursively(tempDir);
        }
    }

    /**
     * Verifica sullo schema preprocessato ({@code columns -> tokens}) l'esattezza
     * dell'intersezione insiemistica, l'esclusione del self-match e il comportamento
     * sui casi limite (query vuota, termini inesistenti, valori nulli o vuoti in {@code normalizza}).
     *
     * @throws Exception in caso di errore I/O, SQL o Lucene
     */
    public void testExactSetIntersectionPreprocessedSchemaAndEdgeCases() throws Exception {
        Path tempDir = Files.createTempDirectory("mergelist_correctness_filt_");
        List<AnalyzerConfig> analyzers = IrEvaluationSupport.buildTokenAnalyzerConfigs();

        try (Connection conn = ParquetSampleLoader.openDuckDbConnection();
             Statement stmt = conn.createStatement()) {

            stmt.execute(
                    "CREATE TEMP TABLE synthetic_filt AS SELECT * FROM (VALUES " +
                    "('t1', [{'col_idx': 0, 'tokens': ['rome', 'milan']}, {'col_idx': 1, 'tokens': ['italy']}])," +
                    "('t2', [{'col_idx': 0, 'tokens': ['rome', 'naples']}, {'col_idx': 1, 'tokens': ['italy']}])," +
                    "('t3', [{'col_idx': 0, 'tokens': ['paris', 'lyon']}])" +
                    ") AS v(id, columns)");

            StringPool pool = new StringPool();
            List<RawColumnData> rawCols = ParquetSampleLoader.loadPreprocessedColumnsFromTable(conn, "synthetic_filt", pool);

            AnalyzerConfig cfg = analyzers.get(0);
            Path indexDir = tempDir.resolve("idx_filt");

            stmt.execute("CREATE OR REPLACE TEMP VIEW dataset AS SELECT * FROM synthetic_filt");
            Indexer indexer = new Indexer(indexDir.toString(), cfg.analyzer);
            try {
                indexer.indexParquet(conn);
            } finally {
                indexer.close();
            }

            List<AnalyzedColumnData> analyzedCols =
                    IrEvaluationSupport.analyzeColumnsSinglePass(rawCols, cfg.analyzer, pool);

            QueryInterrogator interrogator = new QueryInterrogator(indexDir.toString());
            try {
                // Caso 1: Query valida con esclusione self-match
                QueryTerms qTerms = new QueryTerms();
                qTerms.put("rome", "rome");
                qTerms.put("milan", "milan");

                List<GroundTruthEntry> gt =
                        IrEvaluationSupport.computeLuceneEquivalentGroundTruth(analyzedCols, qTerms, "t1", 0);
                List<JoinableColumn> rawResults = interrogator.searchJoinable(qTerms, 5);
                List<JoinableColumn> filteredResults =
                        IrEvaluationSupport.excludeSourceColumn(rawResults, "t1", 0, 5);

                SeedRunMetrics metrics = new SeedRunMetrics();
                IrEvaluationSupport.evaluateLuceneTopDocs(filteredResults, gt, 5, 0L, metrics);
                assertEquals(1.0, metrics.exactScoreRate(), 1e-9);
                assertEquals(1.0, metrics.avgMapAtK(), 1e-9);
                assertEquals(1, filteredResults.size());
                assertEquals("t2", filteredResults.get(0).tableId());

                // Caso 2: Query vuota
                List<JoinableColumn> emptyRes = interrogator.searchJoinable(new QueryTerms(), 5);
                assertTrue("Query vuota deve restituire lista vuota", emptyRes.isEmpty());

                // Caso 3: Termine inesistente nel vocabolario
                QueryTerms unknown = new QueryTerms();
                unknown.put("atlantis_non_existent_token", "atlantis_non_existent_token");
                List<JoinableColumn> noMatchRes = interrogator.searchJoinable(unknown, 5);
                assertTrue("Termine inesistente deve restituire lista vuota", noMatchRes.isEmpty());

                // Caso 4: Normalizzazione con valori vuoti e nulli
                assertFalse(interrogator.normalizza(Arrays.asList("Rome", "  ", null)).isEmpty());
                assertTrue(interrogator.normalizza(Collections.emptyList()).isEmpty());
            } finally {
                interrogator.close();
            }
        } finally {
            IrEvaluationSupport.closeAnalyzers(analyzers);
            ParquetSampleLoader.deleteDirectoryRecursively(tempDir);
        }
    }
}