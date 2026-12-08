package hw5.homework5;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import junit.framework.TestCase;

/**
 * Valutazione end-to-end del recupero delle colonne su un dataset Parquet
 * sintetico e deterministico. Include positivi, colonne quasi corrispondenti
 * (hard negative) e colonne di rumore.
 */
public class SearchMetricsTest extends TestCase {
    private static final int TABLE_COUNT = 300;
    private static final int COLUMN_COUNT = 4;
    private static final int VALUES_PER_COLUMN = 12;
    private static final int RELEVANT_PER_QUERY = 12;
    private static final int HARD_NEGATIVES_PER_QUERY = 2;
    private static final int K = 10;

    private final List<Map<String, String>> queries = new ArrayList<>();
    private final List<Set<String>> relevantTableIds = new ArrayList<>();
    private Path dataDirectory;
    private Path parquetPath;
    private Path indexPath;
    private DatabaseManager database;
    private Indexer indexer;
    private QueryInterrogator interrogator;

    @Override
    protected void setUp() throws Exception {
        dataDirectory = Path.of("target", "test-data").toAbsolutePath();
        Files.createDirectories(dataDirectory);
        parquetPath = dataDirectory.resolve("synthetic_tables.parquet");
        indexPath = dataDirectory.resolve("synthetic-index");

        List<Map<String, Object>> tables = createDataset();
        createParquet(tables);

        database = new DatabaseManager(parquetPath.toString());
        indexer = new Indexer(indexPath.toString());
        indexer.indexParquet(database.getConnection());
        indexer.close();
        indexer = null;

        interrogator = new QueryInterrogator(indexPath.toString());
    }

    @Override
    protected void tearDown() throws Exception {
        if (interrogator != null) interrogator.close();
        if (indexer != null) indexer.close();
        if (database != null) database.close();
    }

    public void testRetrievalQualityOnParquetDataset() throws Exception {
        double precisionSum = 0;
        double recallSum = 0;
        double reciprocalRankSum = 0;

        for (int i = 0; i < queries.size(); i++) {
            List<QueryInterrogator.JoinableColumn> results = interrogator.searchJoinable(queries.get(i), K);
            Set<String> relevant = relevantTableIds.get(i);

            assertFalse("I risultati devono contenere gli ID delle tabelle", results.isEmpty());
            for (var result : results) {
                assertNotNull("ID tabella nullo", result.tableId());
                assertFalse("ID tabella vuoto", result.tableId().isBlank());
            }

            precisionSum += precisionAtK(results, relevant, K);
            recallSum += recallAtK(results, relevant, K);
            reciprocalRankSum += reciprocalRank(results, relevant);
        }

        double precisionAtK = precisionSum / queries.size();
        double recallAtK = recallSum / queries.size();
        double mrr = reciprocalRankSum / queries.size();

        // Il generatore inserisce due hard negative con overlap 6 prima dei
        // positivi con overlap 5. I ranking sono quindi buoni ma non perfetti.
        assertEquals(0.8, precisionAtK, 0.0001);
        assertEquals(2.0 / 3.0, recallAtK, 0.0001);
        assertEquals(1.0 / 3.0, mrr, 0.0001);

        long indexedColumns = interrogator.getReader().numDocs();
        long parquetBytes = Files.size(parquetPath);
        System.out.printf(Locale.ROOT,
                "Dataset Parquet: %d tabelle, %d colonne indicizzate, %d byte%n",
                TABLE_COUNT, indexedColumns, parquetBytes);
        System.out.printf(Locale.ROOT,
                "Qualità media su %d query (k=%d): Precision@k=%.3f, Recall@k=%.3f, MRR=%.3f%n",
                queries.size(), K, precisionAtK, recallAtK, mrr);
    }

    public void testSearchLatencyAndThroughputOnParquetIndex() throws Exception {
        int warmupIterations = 10;
        int measuredIterations = 100;
        Map<String, String> query = queries.get(0);

        for (int i = 0; i < warmupIterations; i++) interrogator.searchJoinable(query, K);

        List<Long> elapsedNanos = new ArrayList<>();
        int returnedRows = 0;
        for (int i = 0; i < measuredIterations; i++) {
            long start = System.nanoTime();
            returnedRows += interrogator.searchJoinable(query, K).size();
            elapsedNanos.add(System.nanoTime() - start);
        }

        List<Long> sorted = elapsedNanos.stream().sorted().collect(Collectors.toList());
        double averageMs = elapsedNanos.stream().mapToLong(Long::longValue).average().orElse(0) / 1_000_000.0;
        double p95Ms = sorted.get((int) Math.ceil(sorted.size() * 0.95) - 1) / 1_000_000.0;
        double queriesPerSecond = measuredIterations * 1_000_000_000.0
                / elapsedNanos.stream().mapToLong(Long::longValue).sum();

        assertEquals(measuredIterations * K, returnedRows);
        assertTrue("Throughput positivo", queriesPerSecond > 0);
        System.out.printf(Locale.ROOT,
                "Ricerca su indice Parquet: media=%.3f ms, p95=%.3f ms, throughput=%.1f query/s%n",
                averageMs, p95Ms, queriesPerSecond);
    }

    private List<Map<String, Object>> createDataset() {
        List<Map<String, Object>> tables = new ArrayList<>();
        List<List<List<String>>> columnsByTable = new ArrayList<>();
        for (int t = 0; t < TABLE_COUNT; t++) {
            List<List<String>> columns = new ArrayList<>();
            for (int c = 0; c < COLUMN_COUNT; c++) columns.add(new ArrayList<>());
            columnsByTable.add(columns);
        }

        for (int family = 0; family < 3; family++) {
            List<String> terms = queryTerms(family);
            Map<String, String> query = new LinkedHashMap<>();
            terms.forEach(term -> query.put(term, term));
            queries.add(query);

            Set<String> relevant = new LinkedHashSet<>();
            relevantTableIds.add(relevant);
            int fixtureColumn = family * (RELEVANT_PER_QUERY + HARD_NEGATIVES_PER_QUERY);

            for (int candidate = 0; candidate < RELEVANT_PER_QUERY; candidate++) {
                int table = fixtureColumn + candidate;
                relevant.add(tableId(table));
                List<String> values = columnsByTable.get(table).get(0);
                for (int term = 0; term < terms.size(); term++) {
                    // Ogni positivo condivide 5/6 valori della query.
                    if (term != candidate % terms.size()) values.add(terms.get(term));
                }
                values.add("related-" + family + "-" + candidate);
                values.add("related-extra-" + family + "-" + candidate);
            }

            for (int negative = 0; negative < HARD_NEGATIVES_PER_QUERY; negative++) {
                int table = fixtureColumn + RELEVANT_PER_QUERY + negative;
                // Sembrano ottimi per overlap, ma appartengono a tabelle di
                // controllo e sono esplicitamente non rilevanti.
                columnsByTable.get(table).get(0).addAll(terms);
                columnsByTable.get(table).get(0).add("control-" + family + "-" + negative);
            }
        }

        // Riempie ogni colonna fino a 12 celle con valori distinti e
        // deterministici, senza contaminare le tre query note.
        for (int t = 0; t < TABLE_COUNT; t++) {
            for (int c = 0; c < COLUMN_COUNT; c++) {
                List<String> values = columnsByTable.get(t).get(c);
                int row = 0;
                while (values.size() < VALUES_PER_COLUMN) {
                    values.add("noise-" + t + "-" + c + "-" + row++);
                }
            }
        }

        for (int t = 0; t < TABLE_COUNT; t++) {
            Map<String, Object> table = new LinkedHashMap<>();
            table.put("_id", Map.of("$oid", tableId(t)));
            List<Map<String, Object>> cells = new ArrayList<>();
            for (int c = 0; c < COLUMN_COUNT; c++) {
                List<String> values = columnsByTable.get(t).get(c);
                for (int row = 0; row < values.size(); row++) {
                    Map<String, Object> coordinates = Map.of("row", row, "column", c);
                    Map<String, Object> cell = new LinkedHashMap<>();
                    cell.put("cleanedText", values.get(row));
                    cell.put("isHeader", false);
                    cell.put("Coordinates", coordinates);
                    cells.add(cell);
                }
            }
            table.put("cells", cells);
            tables.add(table);
        }
        return tables;
    }

    private void createParquet(List<Map<String, Object>> tables) throws Exception {
        Path jsonPath = dataDirectory.resolve("synthetic_tables.json");
        new com.fasterxml.jackson.databind.ObjectMapper().writeValue(jsonPath.toFile(), tables);
        String json = sqlPath(jsonPath);
        String parquet = sqlPath(parquetPath);
        try (Connection connection = DriverManager.getConnection("jdbc:duckdb:");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE synthetic AS SELECT * FROM read_json_auto('" + json + "')");
            statement.execute("COPY synthetic TO '" + parquet + "' (FORMAT PARQUET)");
        }
    }

    private static String sqlPath(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/').replace("'", "''");
    }

    private static String tableId(int table) {
        return String.format(Locale.ROOT, "synthetic-table-%04d", table);
    }

    private static List<String> queryTerms(int family) {
        List<String> terms = new ArrayList<>();
        for (char term = 'a'; term <= 'f'; term++) terms.add("query-" + family + "-" + term);
        return terms;
    }

    private static double precisionAtK(List<QueryInterrogator.JoinableColumn> results,
            Set<String> relevant, int k) {
        long found = results.stream().limit(k).filter(result -> relevant.contains(result.tableId())).count();
        return (double) found / k;
    }

    private static double recallAtK(List<QueryInterrogator.JoinableColumn> results,
            Set<String> relevant, int k) {
        long found = results.stream().limit(k).map(QueryInterrogator.JoinableColumn::tableId)
                .distinct().filter(relevant::contains).count();
        return (double) found / relevant.size();
    }

    private static double reciprocalRank(List<QueryInterrogator.JoinableColumn> results,
            Set<String> relevant) {
        for (int rank = 0; rank < results.size(); rank++) {
            if (relevant.contains(results.get(rank).tableId())) return 1.0 / (rank + 1);
        }
        return 0;
    }
}
