package hw5.homework5;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.custom.CustomAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexableField;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;

import junit.framework.TestCase;

/**
 * Metriche di retrieval (Precision@k, Recall@k, nDCG@k, MAP, MRR) su campioni casuali del dataset.
 *
 * Ground truth (esaustivo, calcolato fuori da Lucene):
 *   - la query e' un sottoinsieme dei valori di una colonna sorgente S;
 *   - una colonna C != S e' rilevante se il containment |Q ∩ C| / |Q| e' >= 0.5 (grado 1)
 *     oppure >= 0.8 (grado 2).
 *
 * Si confrontano due sistemi:
 *   - searchJoinable (ranking per overlap esatto): con questo ground truth il ranking ideale coincide
 *     con il suo, quindi nDCG@k e recall normalizzata devono valere 1: e' un test di coerenza;
 *   - BM25 (baseline): qui le metriche sono informative, perche' BM25 non ordina per overlap.
 *
 * Per ogni dimensione di campione l'esperimento e' ripetuto con SEEDS campioni diversi:
 * la variabilita' tra campioni e' maggiore di quella tra query dello stesso campione.
 * Il campionamento e' deterministico (ORDER BY hash(...) LIMIT n), quindi riproducibile.
 *
 * Non misura la rilevanza semantica (omonimie, ecc.): per quella servono giudizi manuali.
 */
public class TestMetrics extends TestCase {

    private static final long RANDOM_SEED = 20261209L;
    private static final int SEEDS = 5;
    private static final int[] KS = {1, 5, 10};
    private static final int K_MAX = 10;
    private static final int TARGET_QUERIES = 100;
    private static final int MAX_ATTEMPTS = 1000;
    private static final int MAX_QUERY_VALUES = 50;
    private static final int MIN_COLUMN_VALUES = 10;
    private static final double THRESHOLD_RELEVANT = 0.5;
    private static final double THRESHOLD_HIGHLY_RELEVANT = 0.8;
    private static final int BOOTSTRAP_RESAMPLES = 2000;
    private static final double EPS = 1e-9;

    private final List<Integer> sampleSizes;

    /** Costruttore richiesto da JUnit 3. */
    public TestMetrics() {
        this("testRetrievalMetrics");
    }

    /** Costruttore richiesto dal runner JUnit 3. */
    public TestMetrics(String name) {
        super(name);
        this.sampleSizes = List.of(100, 1000, 5000);
    }

    public void testRetrievalMetrics() throws Exception {
        Path tempRoot = Files.createTempDirectory("hw5-retrieval-");
        Analyzer analyzer = newIndexAnalyzer();
        try {
            Path sourceParquet = locateParquet();
            Map<Integer, List<Double>> bm25NdcgPerSize = new LinkedHashMap<>();

            for (int seedIndex = 1; seedIndex <= SEEDS; seedIndex++) {
                Random random = new Random(RANDOM_SEED + seedIndex);
                for (int sampleSize : sampleSizes) {
                    System.out.printf(Locale.ROOT, "%n===== seed %d/%d =====", seedIndex, SEEDS);
                    double bm25Ndcg = evaluateSample(sourceParquet, sampleSize, random, tempRoot, analyzer);
                    bm25NdcgPerSize.computeIfAbsent(sampleSize, k -> new ArrayList<>()).add(bm25Ndcg);
                }
            }

            for (Map.Entry<Integer, List<Double>> entry : bm25NdcgPerSize.entrySet()) {
                List<Double> values = entry.getValue();
                double mean = values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
                double sd = Math.sqrt(values.stream().mapToDouble(v -> (v - mean) * (v - mean)).sum()
                        / Math.max(1, values.size() - 1));
                System.out.printf(Locale.ROOT,
                        "%nRIEPILOGO dimensione=%d: nDCG@%d di BM25 su %d campioni = %.3f (sd %.3f)"
                                + " -> divario medio dal ranking per overlap = %.3f%n",
                        entry.getKey(), K_MAX, values.size(), mean, sd, 1.0 - mean);
            }
        } finally {
            analyzer.close();
            deleteQuietly(tempRoot);
        }
    }

    // ------------------------------------------------------------------
    // Un campione: dataset -> indice -> query -> ground truth -> metriche
    // ------------------------------------------------------------------

    /** Valuta un campione e restituisce l'nDCG@K_MAX medio di BM25. */
    private double evaluateSample(Path sourceParquet, int sampleSize, Random random, Path tempRoot,
            Analyzer analyzer) throws Exception {
        int sampleSeed = random.nextInt(1_000_000);
        String tag = sampleSize + "-" + sampleSeed;
        Path sampleParquet = tempRoot.resolve("sample-" + tag + ".parquet");
        Path indexPath = tempRoot.resolve("index-" + tag);
        createSampleDataset(sourceParquet, sampleParquet, sampleSize, sampleSeed);

        double bm25Ndcg = Double.NaN;
        try (Connection connection = openDataset(sampleParquet, tempRoot.resolve("duckdb-temp-" + tag))) {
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

            QueryInterrogator interrogator = quiet(() -> new QueryInterrogator(indexPath.toString()));
            try {
                List<ColumnData> columns = readIndexedColumns(interrogator, analyzer);
                assertFalse("Nessuna colonna indicizzata nel campione " + sampleSize, columns.isEmpty());
                Map<String, List<Integer>> postings = buildPostings(columns);

                List<ColumnData> eligible = columns.stream()
                        .filter(c -> c.usableValues().size() >= MIN_COLUMN_VALUES
                                && c.terms().size() >= MIN_COLUMN_VALUES)
                        .toList();
                assertFalse("Nessuna colonna con almeno " + MIN_COLUMN_VALUES + " valori nel campione "
                        + sampleSize, eligible.isEmpty());

                Aggregate joinable = new Aggregate("searchJoinable (overlap)");
                Aggregate bm25 = new Aggregate("BM25 (baseline)");
                List<String> failures = new ArrayList<>();
                int skipped = 0;
                int attempts = 0;

                // si pesca finche' non ci sono TARGET_QUERIES query con almeno una colonna rilevante
                while (joinable.queries < TARGET_QUERIES && attempts < MAX_ATTEMPTS) {
                    attempts++;
                    ColumnData source = eligible.get(random.nextInt(eligible.size()));

                    // query = una parte dei valori della colonna sorgente
                    List<String> values = new ArrayList<>(source.usableValues());
                    Collections.shuffle(values, random);
                    int n = Math.min(MAX_QUERY_VALUES, Math.max(5, values.size() / 2));
                    List<String> rawValues = new ArrayList<>(values.subList(0, n));
                    Set<String> terms = rawValues.stream().map(v -> normalize(analyzer, v))
                            .collect(Collectors.toCollection(LinkedHashSet::new));

                    // ground truth esaustivo (la colonna sorgente e' esclusa)
                    Map<ColumnKey, Integer> relevance = groundTruth(columns, postings, source, terms);
                    if (relevance.isEmpty()) {
                        skipped++;
                        continue;
                    }

                    List<ColumnKey> rankedJoinable = interrogator
                            .searchJoinable(interrogator.normalizza(rawValues), K_MAX + 1).stream()
                            .map(c -> new ColumnKey(c.tableId(), c.column()))
                            .filter(key -> !key.equals(source.key()))
                            .limit(K_MAX).toList();
                    List<ColumnKey> rankedBm25 = rankBm25(interrogator, terms, K_MAX + 1).stream()
                            .filter(key -> !key.equals(source.key()))
                            .limit(K_MAX).toList();

                    joinable.add(rankedJoinable, relevance);
                    bm25.add(rankedBm25, relevance);

                    // con questo ground truth il ranking per overlap e' ideale
                    double ndcg = ndcgAtK(rankedJoinable, relevance, K_MAX);
                    double recallNorm = recallNormAtK(rankedJoinable, relevance, K_MAX);
                    if (ndcg < 1.0 - EPS || recallNorm < 1.0 - EPS) {
                        failures.add("tentativo " + attempts + " (sorgente " + source.key() + ", |Q|="
                                + terms.size() + ", |R|=" + relevance.size() + "): nDCG@" + K_MAX + "="
                                + ndcg + ", recall normalizzata@" + K_MAX + "=" + recallNorm);
                    }
                }

                report(sampleSize, columns.size(), skipped, joinable, bm25);
                reportDifference(joinable, bm25);

                assertTrue("Nessuna query valutata nel campione " + sampleSize, joinable.queries > 0);
                assertTrue("searchJoinable non e' ideale rispetto al ground truth nel campione " + sampleSize
                        + " (" + failures.size() + " query): "
                        + failures.stream().limit(5).collect(Collectors.joining(" || ")),
                        failures.isEmpty());
                assertTrue("BM25 supera il ranking ideale: ground truth o metriche sbagliate",
                        bm25.ndcgAt(K_MAX) <= joinable.ndcgAt(K_MAX) + EPS);

                bm25Ndcg = bm25.ndcgAt(K_MAX);
            } finally {
                interrogator.close();
            }
        }
        deleteQuietly(indexPath);
        deleteQuietly(sampleParquet);
        return bm25Ndcg;
    }

    /** termine -> posizioni (nella lista delle colonne) delle colonne che lo contengono. */
    private static Map<String, List<Integer>> buildPostings(List<ColumnData> columns) {
        Map<String, List<Integer>> postings = new HashMap<>();
        for (int i = 0; i < columns.size(); i++) {
            for (String term : columns.get(i).terms()) {
                postings.computeIfAbsent(term, k -> new ArrayList<>()).add(i);
            }
        }
        return postings;
    }

    /** Colonne rilevanti (grado 1 o 2) per un insieme di termini, con la sorgente esclusa. */
    private static Map<ColumnKey, Integer> groundTruth(List<ColumnData> columns,
            Map<String, List<Integer>> postings, ColumnData source, Set<String> terms) {
        Map<Integer, Integer> overlaps = new HashMap<>();
        for (String term : terms) {
            List<Integer> positions = postings.get(term);
            if (positions == null) continue;
            for (int position : positions) overlaps.merge(position, 1, Integer::sum);
        }
        Map<ColumnKey, Integer> relevance = new HashMap<>();
        for (Map.Entry<Integer, Integer> entry : overlaps.entrySet()) {
            ColumnKey key = columns.get(entry.getKey()).key();
            if (key.equals(source.key())) continue;
            double containment = (double) entry.getValue() / terms.size();
            if (containment >= THRESHOLD_HIGHLY_RELEVANT) relevance.put(key, 2);
            else if (containment >= THRESHOLD_RELEVANT) relevance.put(key, 1);
        }
        return relevance;
    }

    /**
     * Baseline BM25: stessa query di interrogate, ma con k scelto da noi
     * (interrogate restituisce sempre 10 risultati, e uno potrebbe essere la sorgente).
     */
    private static List<ColumnKey> rankBm25(QueryInterrogator interrogator, Set<String> terms, int k)
            throws IOException {
        IndexSearcher.setMaxClauseCount(Math.max(1024, terms.size()));
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (String term : terms) {
            builder.add(new TermQuery(new Term("contenuto", term)), BooleanClause.Occur.SHOULD);
        }
        TopDocs hits = interrogator.getSearcher().search(builder.build(), k);
        StoredFields storedFields = interrogator.getSearcher().storedFields();
        List<ColumnKey> ranked = new ArrayList<>();
        for (ScoreDoc scoreDoc : hits.scoreDocs) {
            Document document = storedFields.document(scoreDoc.doc);
            ranked.add(new ColumnKey(document.get("id"), document.getField("colonna").numericValue().intValue()));
        }
        return ranked;
    }

    // ------------------------------------------------------------------
    // Metriche
    // ------------------------------------------------------------------

    private static int hitsAtK(List<ColumnKey> ranked, Map<ColumnKey, Integer> relevance, int k) {
        int hits = 0;
        for (int i = 0; i < Math.min(k, ranked.size()); i++) {
            if (relevance.getOrDefault(ranked.get(i), 0) > 0) hits++;
        }
        return hits;
    }

    /** Recall rispetto al massimo ottenibile: hits / min(k, |rilevanti|). Vale 1 per un ranking ideale. */
    private static double recallNormAtK(List<ColumnKey> ranked, Map<ColumnKey, Integer> relevance, int k) {
        return (double) hitsAtK(ranked, relevance, k) / Math.min(k, relevance.size());
    }

    private static double averagePrecisionAtK(List<ColumnKey> ranked, Map<ColumnKey, Integer> relevance, int k) {
        double sum = 0;
        int hits = 0;
        for (int i = 0; i < Math.min(k, ranked.size()); i++) {
            if (relevance.getOrDefault(ranked.get(i), 0) > 0) {
                hits++;
                sum += (double) hits / (i + 1);
            }
        }
        return sum / Math.min(k, relevance.size());
    }

    private static double reciprocalRank(List<ColumnKey> ranked, Map<ColumnKey, Integer> relevance) {
        for (int i = 0; i < ranked.size(); i++) {
            if (relevance.getOrDefault(ranked.get(i), 0) > 0) return 1.0 / (i + 1);
        }
        return 0;
    }

    private static double ndcgAtK(List<ColumnKey> ranked, Map<ColumnKey, Integer> relevance, int k) {
        double dcg = 0;
        for (int i = 0; i < Math.min(k, ranked.size()); i++) {
            dcg += gain(relevance.getOrDefault(ranked.get(i), 0)) / log2(i + 2);
        }
        List<Integer> ideal = relevance.values().stream().sorted(Comparator.reverseOrder()).toList();
        double idcg = 0;
        for (int i = 0; i < Math.min(k, ideal.size()); i++) {
            idcg += gain(ideal.get(i)) / log2(i + 2);
        }
        return idcg == 0 ? 0 : dcg / idcg;
    }

    private static double gain(int relevance) {
        return Math.pow(2, relevance) - 1;
    }

    private static double log2(double x) {
        return Math.log(x) / Math.log(2);
    }

    /** Somme delle metriche su tutte le query valutate di un sistema. */
    private static final class Aggregate {
        final String name;
        int queries;
        final double[] precision = new double[KS.length];
        final double[] recall = new double[KS.length];
        final double[] recallNorm = new double[KS.length];
        final double[] ndcg = new double[KS.length];
        double averagePrecision;
        double reciprocalRank;
        /** nDCG@K_MAX di ogni query, nello stesso ordine per tutti i sistemi (serve al confronto appaiato). */
        final List<Double> ndcgPerQuery = new ArrayList<>();

        Aggregate(String name) {
            this.name = name;
        }

        void add(List<ColumnKey> ranked, Map<ColumnKey, Integer> relevance) {
            queries++;
            for (int j = 0; j < KS.length; j++) {
                int k = KS[j];
                int hits = hitsAtK(ranked, relevance, k);
                precision[j] += (double) hits / k;
                recall[j] += (double) hits / relevance.size();
                recallNorm[j] += (double) hits / Math.min(k, relevance.size());
                ndcg[j] += ndcgAtK(ranked, relevance, k);
            }
            averagePrecision += averagePrecisionAtK(ranked, relevance, K_MAX);
            reciprocalRank += TestMetrics.reciprocalRank(ranked, relevance);
            ndcgPerQuery.add(ndcgAtK(ranked, relevance, K_MAX));
        }

        double ndcgAt(int k) {
            for (int j = 0; j < KS.length; j++) {
                if (KS[j] == k) return queries == 0 ? 0 : ndcg[j] / queries;
            }
            throw new IllegalArgumentException("k non supportato: " + k);
        }
    }

    private static void report(int sampleSize, int columns, int skipped, Aggregate joinable, Aggregate bm25) {
        System.out.printf(Locale.ROOT,
                "%nCampione=%d tabelle | colonne=%d | query valutate=%d | scartate (nessuna colonna rilevante)=%d%n",
                sampleSize, columns, joinable.queries, skipped);
        for (Aggregate aggregate : List.of(joinable, bm25)) {
            System.out.println("  " + aggregate.name);
            double q = Math.max(1, aggregate.queries);
            for (int j = 0; j < KS.length; j++) {
                System.out.printf(Locale.ROOT,
                        "    k=%-2d  P=%.3f  R=%.3f  R normalizzata=%.3f  nDCG=%.3f%n",
                        KS[j], aggregate.precision[j] / q, aggregate.recall[j] / q,
                        aggregate.recallNorm[j] / q, aggregate.ndcg[j] / q);
            }
            System.out.printf(Locale.ROOT, "    MAP@%d=%.3f  MRR=%.3f%n",
                    K_MAX, aggregate.averagePrecision / q, aggregate.reciprocalRank / q);
        }
    }

    /** Differenza appaiata di nDCG@K_MAX per query, con intervallo di confidenza bootstrap al 95%. */
    private static void reportDifference(Aggregate joinable, Aggregate bm25) {
        int n = joinable.ndcgPerQuery.size();
        if (n == 0 || n != bm25.ndcgPerQuery.size()) return;

        double[] difference = new double[n];
        for (int i = 0; i < n; i++) {
            difference[i] = joinable.ndcgPerQuery.get(i) - bm25.ndcgPerQuery.get(i);
        }

        Random bootstrap = new Random(RANDOM_SEED);
        double[] means = new double[BOOTSTRAP_RESAMPLES];
        for (int b = 0; b < BOOTSTRAP_RESAMPLES; b++) {
            double sum = 0;
            for (int i = 0; i < n; i++) sum += difference[bootstrap.nextInt(n)];
            means[b] = sum / n;
        }
        Arrays.sort(means);
        int low = (int) Math.floor(0.025 * BOOTSTRAP_RESAMPLES);
        int high = (int) Math.ceil(0.975 * BOOTSTRAP_RESAMPLES) - 1;
        System.out.printf(Locale.ROOT,
                "  Differenza nDCG@%d (overlap - BM25): media=%.3f, IC 95%% bootstrap [%.3f, %.3f]%n",
                K_MAX, Arrays.stream(difference).average().orElse(0), means[low], means[high]);
    }

    // ------------------------------------------------------------------
    // Lettura dell'indice e utilita'
    // ------------------------------------------------------------------

    private static List<ColumnData> readIndexedColumns(QueryInterrogator interrogator, Analyzer analyzer)
            throws IOException {
        IndexReader reader = interrogator.getReader();
        StoredFields storedFields = reader.storedFields();
        List<ColumnData> columns = new ArrayList<>();
        for (int docId = 0; docId < reader.maxDoc(); docId++) {
            Document document = storedFields.document(docId);
            String tableId = document.get("id");
            IndexableField columnField = document.getField("colonna");
            if (tableId == null || columnField == null || columnField.numericValue() == null) {
                fail("Il documento " + docId + " non ha i campi 'id' e 'colonna': "
                        + "indice obsoleto, va cancellato e ricostruito");
            }
            Set<String> terms = new HashSet<>();
            // TreeSet: l'ordine delle celle in una colonna non e' stabile tra due indicizzazioni,
            // quindi si ordina per rendere deterministico lo shuffle delle query
            TreeSet<String> usableValues = new TreeSet<>();
            for (String raw : document.getValues("contenuto")) {
                if (raw == null || raw.isBlank()) continue;
                terms.add(normalize(analyzer, raw));
                usableValues.add(raw);
            }
            columns.add(new ColumnData(new ColumnKey(tableId, columnField.numericValue().intValue()),
                    terms, new ArrayList<>(usableValues)));
        }
        return columns;
    }

    private static Connection openDataset(Path parquetPath, Path duckDbTemp) throws Exception {
        Files.createDirectories(duckDbTemp);
        Connection connection = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET temp_directory = '" + sqlPath(duckDbTemp) + "'");
            statement.execute("CREATE VIEW dataset AS SELECT * FROM read_parquet('" + sqlPath(parquetPath) + "')");
        } catch (Exception e) {
            connection.close();
            throw e;
        }
        return connection;
    }

    /**
     * Campione deterministico: le sampleSize tabelle con l'hash piu' basso (hash dell'id + seed).
     * Non dipende dall'ordine di lettura del file ne' dal numero di thread.
     */
    private static void createSampleDataset(Path source, Path destination, int sampleSize, int seed)
            throws Exception {
        Path duckDbTemp = destination.getParent().resolve("duckdb-sampling-temp");
        Files.createDirectories(duckDbTemp);
        try (Connection connection = DriverManager.getConnection("jdbc:duckdb:");
                Statement statement = connection.createStatement()) {
            statement.execute("SET temp_directory = '" + sqlPath(duckDbTemp) + "'");
            statement.execute("COPY (SELECT * FROM read_parquet('" + sqlPath(source)
                    + "') ORDER BY hash(_id.\"$oid\" || '" + seed + "') LIMIT " + sampleSize
                    + ") TO '" + sqlPath(destination) + "' (FORMAT PARQUET)");
        }
        if (!Files.isRegularFile(destination)) {
            throw new IOException("DuckDB non ha creato il dataset campione: " + destination);
        }
    }

    /** Stesso analyzer dell'Indexer. */
    private static Analyzer newIndexAnalyzer() throws IOException {
        return CustomAnalyzer.builder()
                .withTokenizer("keyword")
                .addTokenFilter("lowercase")
                .build();
    }

    private static String normalize(Analyzer analyzer, String value) {
        return analyzer.normalize("contenuto", value).utf8ToString();
    }

    /** Esegue l'azione senza il rumore delle System.out stampate dall'applicazione. */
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
        List<Path> paths = List.of(Path.of("tables.parquet"), Path.of("homework5", "tables.parquet"));
        return paths.stream().map(Path::toAbsolutePath).filter(Files::isRegularFile).findFirst()
                .orElseThrow(() -> new IllegalStateException("tables.parquet non trovato"));
    }

    private static String sqlPath(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/').replace("'", "''");
    }

    private static void deleteQuietly(Path root) {
        try {
            if (root == null || !Files.exists(root)) return;
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            // su Windows un file dell'indice puo' essere ancora mappato: non deve nascondere l'esito del test
            System.err.println("Impossibile eliminare " + root + ": " + e.getMessage());
        }
    }

    private record ColumnKey(String tableId, int column) {}

    private record ColumnData(ColumnKey key, Set<String> terms, List<String> usableValues) {}
}