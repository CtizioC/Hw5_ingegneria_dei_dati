package hw5.homework5;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.custom.CustomAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.PostingsEnum;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.Bits;
import org.apache.lucene.util.BytesRef;

import junit.framework.TestCase;

/** End-to-end benchmark and correctness checks for the existing application search. */
public class SearchMetricsTest extends TestCase {
    private static final long SEED = 20261209L;
    private static final int TOP_K = 10;
    private static final int QUERY_REPETITIONS = 5;
    private static final List<Integer> QUERY_CARDINALITIES = List.of(1, 5, 20);
    private static final Comparator<Hit> BEST_FIRST = Comparator.comparingInt(Hit::overlap)
            .reversed().thenComparingInt(Hit::docId);
    private static final Comparator<Hit> WORST_FIRST = BEST_FIRST.reversed();

    public SearchMetricsTest() {
        super("testSearchMetricsPipeline");
    }

    public SearchMetricsTest(String name) {
        super(name);
    }

    public void testSearchMetricsPipeline() throws Exception {
        Path tempRoot = Files.createTempDirectory("hw5-search-metrics-");
        try (Analyzer analyzer = newIndexAnalyzer()) {
            testAlgorithmEdgeCases(tempRoot.resolve("edge-index"), analyzer);

            Path originalParquet = locateParquet();
            long tableCount = countTables(originalParquet, tempRoot.resolve("duckdb-count"));
            assertTrue("Il dataset deve contenere almeno 50.000 tabelle", tableCount >= 50_000);

            System.out.printf(Locale.ROOT,
                    "%n=== Ricerca applicativa su Parquet | seed=%d | dataset=%s | tabelle=%s ===%n",
                    SEED, originalParquet.toAbsolutePath(), format(tableCount));
            System.out.printf("Criterio: colonna rilevante se overlap >= 1 (inclusa la sorgente, "
                    + "come nel metodo esistente); valori null/vuoti esclusi; top-%d%n", TOP_K);
            System.out.println("Campione | |Q|   | algoritmo       | P@10   | R@10   | nDCG@10 | MRR"
                    + "   | exact top-K | candidati (BF) | media ms | mediana ms | p95 ms");

            long sampleStart = System.nanoTime();
            Path sample1k = tempRoot.resolve("sample-1000.parquet");
            createSample(originalParquet, sample1k, 1_000, (int) SEED, tempRoot.resolve("duckdb-sampling"),
                    tableCount);
            System.out.printf(Locale.ROOT, "Preparazione campione 1K: %.1f ms%n",
                    elapsedMillis(sampleStart));

            // Correctness on the small sample is a gate: larger benchmarks run only after it passes.
            evaluateSample(1_000, sample1k, tempRoot, analyzer);

            sampleStart = System.nanoTime();
            Path sample50k = tempRoot.resolve("sample-50000.parquet");
            createSample(originalParquet, sample50k, 50_000, (int) (SEED + 50_000),
                    tempRoot.resolve("duckdb-sampling"), tableCount);
            System.out.printf(Locale.ROOT, "Preparazione campione 50K: %.1f ms%n",
                    elapsedMillis(sampleStart));

            for (int size : List.of(5_000, 10_000)) {
                Path sample = tempRoot.resolve("sample-" + size + ".parquet");
                sampleStart = System.nanoTime();
                createSample(sample50k, sample, size, (int) (SEED + size),
                        tempRoot.resolve("duckdb-sampling"), 50_000);
                System.out.printf(Locale.ROOT, "Preparazione campione %s: %.1f ms%n",
                        format(size), elapsedMillis(sampleStart));
                evaluateSample(size, sample, tempRoot, analyzer);
            }
            evaluateSample(50_000, sample50k, tempRoot, analyzer);
            System.out.println("=== Pipeline completata: ricerca applicativa confrontata con Brute Force. ===");
        } finally {
            deleteQuietly(tempRoot);
        }
    }

    private static void testAlgorithmEdgeCases(Path indexPath, Analyzer analyzer) throws Exception {
        Files.createDirectories(indexPath.getParent());
        try (Directory directory = FSDirectory.open(indexPath);
                IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
            addFixtureColumn(writer, "source", 0, Arrays.asList("alpha", "alpha", "", "  ", null, "BETA"));
            addFixtureColumn(writer, "tie-first", 0, List.of("alpha", "beta", "alpha"));
            addFixtureColumn(writer, "tie-second", 0, List.of("alpha", "beta"));
            addFixtureColumn(writer, "frequent", 0, List.of("alpha", "gamma"));
            addFixtureColumn(writer, "rare", 0, List.of("beta", "delta"));
            addFixtureColumn(writer, "empty", 0, List.of("", "   "));
        }

        QueryInterrogator interrogator = quiet(() -> new QueryInterrogator(indexPath.toString()));
        try {
            List<String> raw = Arrays.asList("alpha", "beta", "alpha", "", " ", null);
            List<QueryInterrogator.JoinableColumn> result = interrogator.searchJoinable(
                    interrogator.normalizza(raw), 10);
            assertEquals(List.of("source", "tie-first", "tie-second", "frequent", "rare"),
                    result.stream().map(QueryInterrogator.JoinableColumn::tableId).toList());
            assertEquals(List.of(2, 2, 2, 1, 1),
                    result.stream().map(QueryInterrogator.JoinableColumn::overlap).toList());
            assertTrue("I duplicati nella query non devono aumentare l'overlap",
                    result.stream().allMatch(hit -> hit.overlap() <= 2));
            List<QueryInterrogator.JoinableColumn> frequent = interrogator.searchJoinable(
                    interrogator.normalizza(List.of("alpha")), 10);
            assertEquals(List.of("source", "tie-first", "tie-second", "frequent"),
                    frequent.stream().map(QueryInterrogator.JoinableColumn::tableId).toList());
            List<QueryInterrogator.JoinableColumn> rare = interrogator.searchJoinable(
                    interrogator.normalizza(List.of("delta")), 10);
            assertEquals(List.of("rare"), rare.stream().map(QueryInterrogator.JoinableColumn::tableId).toList());
            assertTrue(interrogator.searchJoinable(interrogator.normalizza(List.of("", "  ", "missing")), 10)
                    .isEmpty());
        } finally {
            interrogator.close();
        }
    }

    private static void addFixtureColumn(IndexWriter writer, String tableId, int column,
            Collection<String> values) throws IOException {
        Document document = new Document();
        document.add(new StringField("id", tableId, Field.Store.YES));
        document.add(new StoredField("colonna", column));
        for (String value : values) {
            if (value != null) {
                document.add(new TextField("contenuto", value, Field.Store.YES));
            }
        }
        writer.addDocument(document);
    }

    private static void evaluateSample(int sampleSize, Path parquet, Path tempRoot,
            Analyzer analyzer) throws Exception {
        Path indexPath = tempRoot.resolve("index-" + sampleSize);
        long indexStart = System.nanoTime();
        try (Connection connection = openDataset(parquet, tempRoot.resolve("duckdb-index-" + sampleSize))) {
            Indexer indexer = quiet(() -> new Indexer(indexPath.toString(), CustomAnalyzer.builder()
			    .withTokenizer("keyword")
			    .addTokenFilter("lowercase")
			    .build()));
            try {
                quiet(() -> {
                    indexer.indexParquet(connection);
                    return null;
                });
            } finally {
                indexer.close();
            }
        }
        double indexBuildMs = elapsedMillis(indexStart);
        long heapAfter = usedHeapBytes();
        long indexBytes = directorySize(indexPath);
        long openStart = System.nanoTime();
        QueryInterrogator interrogator = quiet(() -> new QueryInterrogator(indexPath.toString()));
        double openIndexMs = elapsedMillis(openStart);
        try {
            IndexReader reader = interrogator.getReader();
            assertTrue("Indice vuoto per il campione " + sampleSize, reader.numDocs() > 0);
            List<QueryCase> queries = chooseQueries(reader, analyzer, sampleSize);
            assertEquals("Una query per cardinalita' richiesta", QUERY_CARDINALITIES.size(), queries.size());

            System.out.printf(Locale.ROOT,
                    "%n[SETUP] %s tabelle | colonne=%s | build indice=%.1f ms | apertura indice=%.1f ms"
                            + " | heap JVM usato dopo l'indice=%.2f MB | dimensione indice=%.2f MB%n",
                    format(sampleSize), format(reader.numDocs()), indexBuildMs, openIndexMs,
                    heapAfter / (1024.0 * 1024.0), indexBytes / (1024.0 * 1024.0));

            Map<String, Measurements> measurements = new LinkedHashMap<>();
            for (int cardinality : QUERY_CARDINALITIES) {
                for (String algorithm : List.of("BruteForce", "InvertedSimple", "searchJoinable")) {
                    measurements.put(measurementKey(algorithm, cardinality), new Measurements());
                }
            }
            Map<ColumnKey, Integer> docIds = readDocIds(reader);

            for (QueryCase query : queries) {
                int cardinality = query.terms().size();
                Measurements bruteStats = measurements.get(measurementKey("BruteForce", cardinality));
                ExactResult oracle = null;
                for (int run = 0; run < QUERY_REPETITIONS; run++) {
                    long start = System.nanoTime();
                    ExactResult measuredOracle = bruteForce(reader, analyzer, query.terms());
                    long elapsed = System.nanoTime() - start;
                    if (oracle == null) {
                        oracle = measuredOracle;
                    } else {
                        assertSameTopK(oracle.topK(), measuredOracle.topK(), "BruteForce", query);
                        assertEquals("Conteggio rilevanti instabile", oracle.relevantCount(),
                                measuredOracle.relevantCount());
                    }
                    bruteStats.observe(measuredOracle.topK(), measuredOracle.relevantCount(),
                            measuredOracle.candidatesExamined(), elapsed, true);
                }

                List<Hit> appTopK = List.of();
                for (int run = 0; run < QUERY_REPETITIONS; run++) {
                    long start = System.nanoTime();
                    List<QueryInterrogator.JoinableColumn> result =
                            interrogator.searchJoinable(query.keys(), TOP_K);
                    long elapsed = System.nanoTime() - start;
                    List<Hit> hits = result.stream().map(hit -> new Hit(
                            docIds.get(new ColumnKey(hit.tableId(), hit.column())), hit.overlap())).toList();
                    assertSameTopK(oracle.topK(), hits, "searchJoinable", query);
                    appTopK = hits;
                    measurements.get(measurementKey("searchJoinable", cardinality)).observe(
                            hits, oracle.relevantCount(), oracle.candidatesExamined(), elapsed, true);
                }

                List<Hit> invertedTopK = List.of();
                for (int run = 0; run < QUERY_REPETITIONS; run++) {
                    long start = System.nanoTime();
                    SearchOutput result = invertedSimple(reader, query.terms());
                    long elapsed = System.nanoTime() - start;
                    assertSameTopK(oracle.topK(), result.topK(), "InvertedSimple", query);
                    invertedTopK = result.topK();
                    measurements.get(measurementKey("InvertedSimple", cardinality)).observe(
                            result.topK(), oracle.relevantCount(),
                            result.candidatesExamined(), elapsed, true);
                }
                assertSameTopK(oracle.topK(), appTopK, "searchJoinable", query);
                assertSameTopK(oracle.topK(), invertedTopK, "InvertedSimple", query);
            }

            for (Map.Entry<String, Measurements> entry : measurements.entrySet()) {
                String[] parts = entry.getKey().split("\\|");
                entry.getValue().print(sampleSize, parts[0], Integer.parseInt(parts[1]));
            }
            System.out.printf("[OK] %s tabelle: searchJoinable e InvertedSimple esatti rispetto a Brute Force.%n",
                    format(sampleSize));
        } finally {
            interrogator.close();
        }
    }

    private static String measurementKey(String algorithm, int cardinality) {
        return algorithm + "|" + cardinality;
    }

    private static Map<ColumnKey, Integer> readDocIds(IndexReader reader) throws IOException {
        Map<ColumnKey, Integer> docIds = new HashMap<>();
        var storedFields = reader.storedFields();
        for (int docId = 0; docId < reader.maxDoc(); docId++) {
            Document document = storedFields.document(docId);
            docIds.put(new ColumnKey(document.get("id"),
                    document.getField("colonna").numericValue().intValue()), docId);
        }
        return docIds;
    }

    private static List<QueryCase> chooseQueries(IndexReader reader, Analyzer analyzer, int sampleSize)
            throws Exception {
        Random random = new Random(SEED + sampleSize);
        int selectedDoc = -1;
        List<String> sourceTerms = List.of();
        int eligibleSeen = 0;
        var storedFields = reader.storedFields();
        for (int docId = 0; docId < reader.maxDoc(); docId++) {
            Document document = storedFields.document(docId);
            LinkedHashMap<String, String> distinct = new LinkedHashMap<>();
            for (String raw : document.getValues("contenuto")) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                String normalized = normalize(analyzer, raw);
                if (!normalized.isBlank()) {
                    distinct.putIfAbsent(normalized, raw);
                }
            }
            if (distinct.size() < QUERY_CARDINALITIES.get(QUERY_CARDINALITIES.size() - 1)) {
                continue;
            }
            eligibleSeen++;
            if (random.nextInt(eligibleSeen) == 0) {
                selectedDoc = docId;
                sourceTerms = List.copyOf(distinct.keySet());
            }
        }
        assertTrue("Nessuna colonna sorgente con almeno 20 valori distinti/non vuoti nel campione "
                + sampleSize, selectedDoc >= 0);

        sourceTerms = sourceTerms.stream()
                .sorted(Comparator.comparingInt((String term) -> docFrequency(reader, term)).reversed()
                        .thenComparing(Comparator.naturalOrder()))
                .toList();
        List<QueryCase> queries = new ArrayList<>();
        for (int cardinality : QUERY_CARDINALITIES) {
            List<String> terms = stratifiedTerms(sourceTerms, cardinality);
            queries.add(new QueryCase(selectedDoc, terms, normalizeQuery(analyzer, terms)));
        }
        return queries;
    }

    private static int docFrequency(IndexReader reader, String term) {
        try {
            return reader.docFreq(new Term("contenuto", term));
        } catch (IOException e) {
            throw new IllegalStateException("Impossibile leggere la frequenza del termine: " + term, e);
        }
    }

    private static List<String> stratifiedTerms(List<String> terms, int count) {
        if (count > terms.size()) {
            throw new IllegalArgumentException("La cardinalita' supera il numero di termini distinti");
        }
        List<String> selected = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int position = count == 1 ? 0 : (int) Math.round((double) i * (terms.size() - 1) / (count - 1));
            selected.add(terms.get(position));
        }
        return List.copyOf(selected);
    }

    private static ExactResult bruteForce(IndexReader reader, Analyzer analyzer,
            List<String> queryTerms) throws Exception {
        Set<String> query = new LinkedHashSet<>(queryTerms);
        PriorityQueue<Hit> topK = new PriorityQueue<>(TOP_K, WORST_FIRST);
        int relevantCount = 0;
        int candidatesExamined = 0;
        var storedFields = reader.storedFields();
        for (int docId = 0; docId < reader.maxDoc(); docId++) {
            Document document = storedFields.document(docId);
            Set<String> values = new HashSet<>();
            for (String raw : document.getValues("contenuto")) {
                if (raw != null && !raw.isBlank()) {
                    values.add(normalize(analyzer, raw));
                }
            }
            int overlap = 0;
            for (String term : query) {
                if (values.contains(term)) {
                    overlap++;
                }
            }
            if (overlap == 0) {
                continue;
            }
            candidatesExamined++;
            relevantCount++;
            offerTopK(topK, new Hit(docId, overlap));
        }
        return new ExactResult(sorted(topK), relevantCount, candidatesExamined);
    }

    /** Baseline inverted index: accumulates one score per distinct query-term posting. */
    private static SearchOutput invertedSimple(IndexReader reader, List<String> queryTerms) throws Exception {
        Set<String> uniqueTerms = new LinkedHashSet<>(queryTerms);
        int[] scores = new int[reader.maxDoc()];
        for (LeafReaderContext leaf : reader.leaves()) {
            Terms terms = leaf.reader().terms("contenuto");
            if (terms == null) {
                continue;
            }
            Bits liveDocs = leaf.reader().getLiveDocs();
            TermsEnum iterator = terms.iterator();
            for (String term : uniqueTerms) {
                if (!iterator.seekExact(new BytesRef(term))) {
                    continue;
                }
                PostingsEnum postings = iterator.postings(null, PostingsEnum.NONE);
                for (int doc = postings.nextDoc(); doc != PostingsEnum.NO_MORE_DOCS; doc = postings.nextDoc()) {
                    if (liveDocs == null || liveDocs.get(doc)) {
                        scores[leaf.docBase + doc]++;
                    }
                }
            }
        }
        PriorityQueue<Hit> topK = new PriorityQueue<>(TOP_K, WORST_FIRST);
        int candidatesExamined = 0;
        for (int docId = 0; docId < scores.length; docId++) {
            if (scores[docId] == 0) {
                continue;
            }
            candidatesExamined++;
            offerTopK(topK, new Hit(docId, scores[docId]));
        }
        return new SearchOutput(sorted(topK), candidatesExamined);
    }

    private static void assertSameTopK(List<Hit> expected, List<Hit> actual,
            String algorithm, QueryCase query) {
        if (!expected.equals(actual)) {
            throw new AssertionError(algorithm + " differisce da Brute Force per query |Q|="
                    + query.terms().size() + " sorgente docId=" + query.sourceDocId()
                    + ": atteso=" + expected + ", ottenuto=" + actual);
        }
    }

    private static void offerTopK(PriorityQueue<Hit> topK, Hit candidate) {
        if (topK.size() < TOP_K) {
            topK.add(candidate);
        } else if (BEST_FIRST.compare(candidate, topK.peek()) < 0) {
            topK.remove();
            topK.add(candidate);
        }
    }

    private static List<Hit> sorted(PriorityQueue<Hit> topK) {
        List<Hit> results = new ArrayList<>(topK);
        results.sort(BEST_FIRST);
        return results;
    }

    private static String normalize(Analyzer analyzer, String value) {
        return analyzer.normalize("contenuto", value).utf8ToString();
    }

    private static Map<String, String> normalizeQuery(Analyzer analyzer, Collection<String> values) {
        Map<String, String> normalized = new LinkedHashMap<>();
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                String key = normalize(analyzer, value);
                if (!key.isBlank()) {
                    normalized.putIfAbsent(key, value);
                }
            }
        }
        return normalized;
    }

    private static long countTables(Path source, Path temp) throws Exception {
        Files.createDirectories(temp);
        try (Connection connection = DriverManager.getConnection("jdbc:duckdb:");
                Statement statement = connection.createStatement()) {
            statement.execute("SET temp_directory = '" + sqlPath(temp) + "'");
            try (ResultSet rs = statement.executeQuery(
                    "SELECT COUNT(*) FROM read_parquet('" + sqlPath(source) + "')")) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static void createSample(Path source, Path destination, int size, int seed,
            Path temp, long sourceCount) throws Exception {
        Files.createDirectories(temp);
        long estimate = Math.max(1L, (long) Math.ceil((double) size / sourceCount * 2_000_000.0));
        int cutoff = (int) Math.min(1_000_000L, estimate);
        for (int attempt = 0; attempt < 8; attempt++) {
            Files.deleteIfExists(destination);
            try (Connection connection = DriverManager.getConnection("jdbc:duckdb:");
                    Statement statement = connection.createStatement()) {
                statement.execute("SET threads = 1");
                statement.execute("SET temp_directory = '" + sqlPath(temp) + "'");
                String predicate = "hash(concat(CAST(_id.\"$oid\" AS VARCHAR), '-', " + seed
                        + ")) % 1000000 < " + cutoff;
                statement.execute("COPY (SELECT * FROM read_parquet('" + sqlPath(source) + "') WHERE "
                        + predicate + " LIMIT " + size + ") TO '" + sqlPath(destination)
                        + "' (FORMAT PARQUET)");
                try (ResultSet rs = statement.executeQuery(
                        "SELECT COUNT(*) FROM read_parquet('" + sqlPath(destination) + "')")) {
                    rs.next();
                    if (rs.getLong(1) == size) {
                        return;
                    }
                }
            }
            cutoff = Math.min(1_000_000, Math.max(cutoff + 1, cutoff * 2));
        }
        throw new IllegalStateException("Impossibile creare un campione di " + size + " tabelle da " + source);
    }

    private static Connection openDataset(Path parquet, Path temp) throws Exception {
        Files.createDirectories(temp);
        Connection connection = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET temp_directory = '" + sqlPath(temp) + "'");
            statement.execute("CREATE VIEW dataset AS SELECT * FROM read_parquet('" + sqlPath(parquet) + "')");
            return connection;
        } catch (Exception e) {
            connection.close();
            throw e;
        }
    }

    private static Analyzer newIndexAnalyzer() throws IOException {
        return CustomAnalyzer.builder().withTokenizer("keyword").addTokenFilter("lowercase").build();
    }

    private static <T> T quiet(Callable<T> action) throws Exception {
        PrintStream original = System.out;
        try (PrintStream sink = new PrintStream(OutputStream.nullOutputStream())) {
            System.setOut(sink);
            return action.call();
        } finally {
            System.setOut(original);
        }
    }

    private static Path locateParquet() {
        return List.of(Path.of("tables.parquet"), Path.of("homework5", "tables.parquet")).stream()
                .map(Path::toAbsolutePath).filter(Files::isRegularFile).findFirst()
                .orElseThrow(() -> new IllegalStateException("tables.parquet non trovato"));
    }

    private static long directorySize(Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).mapToLong(path -> {
                try {
                    return Files.size(path);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }).sum();
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private static long usedHeapBytes() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static double elapsedMillis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000.0;
    }

    private static String sqlPath(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/').replace("'", "''");
    }

    private static String format(long count) {
        return String.format(Locale.ROOT, "%,d", count);
    }

    private static void deleteQuietly(Path root) {
        try {
            if (root == null || !Files.exists(root)) {
                return;
            }
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        } catch (IOException e) {
            System.err.println("Pulizia temporanei fallita (" + root + "): " + e.getMessage());
        }
    }

    private record ColumnKey(String tableId, int column) {}

    private record Hit(int docId, int overlap) {}

    private record QueryCase(int sourceDocId, List<String> terms, Map<String, String> keys) {}

    private record ExactResult(List<Hit> topK, int relevantCount, int candidatesExamined) {}

    private record SearchOutput(List<Hit> topK, int candidatesExamined) {}

    private static final class Measurements {
        private final List<Long> elapsedNanos = new ArrayList<>();
        private double precision;
        private double recall;
        private double ndcg;
        private double reciprocalRank;
        private int exactTopK;
        private long candidates;

        void observe(List<Hit> hits, int relevantCount, int candidateCount,
                long elapsed, boolean exact) {
            elapsedNanos.add(elapsed);
            candidates += candidateCount;
            int relevantRetrieved = Math.toIntExact(hits.stream().limit(TOP_K).count());
            precision += (double) relevantRetrieved / TOP_K;
            recall += relevantCount == 0 ? 0.0 : (double) relevantRetrieved / relevantCount;
            ndcg += ndcg(relevantRetrieved, relevantCount);
            for (int rank = 0; rank < hits.size(); rank++) {
                if (hits.get(rank).overlap() > 0) {
                    reciprocalRank += 1.0 / (rank + 1);
                    break;
                }
            }
            if (exact) {
                exactTopK++;
            }
        }

        void print(int sampleSize, String algorithm, int cardinality) {
            double queries = Math.max(1, elapsedNanos.size());
            List<Long> sortedTimes = elapsedNanos.stream().sorted().toList();
            double average = elapsedNanos.stream().mapToLong(Long::longValue).average().orElse(0) / 1_000_000.0;
            double median = medianMillis(sortedTimes);
            int p95Index = Math.max(0, (int) Math.ceil(sortedTimes.size() * 0.95) - 1);
            double p95 = sortedTimes.isEmpty() ? 0 : sortedTimes.get(p95Index) / 1_000_000.0;
            System.out.printf(Locale.ROOT,
                    "%-8s | %-5d | %-15s | %.4f | %.4f | %.4f | %.4f | %d/%d"
                            + "        | %13.1f | %8.3f | %10.3f | %7.3f%n",
                    format(sampleSize), cardinality, algorithm, precision / queries, recall / queries, ndcg / queries,
                    reciprocalRank / queries, exactTopK, elapsedNanos.size(), (double) candidates / queries,
                    average, median, p95);
        }

        private static double medianMillis(List<Long> sortedNanos) {
            if (sortedNanos.isEmpty()) {
                return 0;
            }
            int middle = sortedNanos.size() / 2;
            if (sortedNanos.size() % 2 == 1) {
                return sortedNanos.get(middle) / 1_000_000.0;
            }
            return (sortedNanos.get(middle - 1) / 2.0 + sortedNanos.get(middle) / 2.0)
                    / 1_000_000.0;
        }
    }

    private static double ndcg(int retrievedRelevant, int relevantCount) {
        double dcg = 0;
        for (int rank = 0; rank < Math.min(TOP_K, retrievedRelevant); rank++) {
            dcg += 1.0 / (Math.log(rank + 2) / Math.log(2));
        }
        double ideal = 0;
        for (int rank = 0; rank < Math.min(TOP_K, relevantCount); rank++) {
            ideal += 1.0 / (Math.log(rank + 2) / Math.log(2));
        }
        return ideal == 0 ? 0 : dcg / ideal;
    }
}
