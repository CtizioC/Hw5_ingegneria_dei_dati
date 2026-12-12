package hw5.homework5;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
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
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.BytesRef;

import hw5.homework5.ParquetSampleLoader.RawColumnData;
import hw5.homework5.ParquetSampleLoader.StringPool;
import hw5.homework5.QueryInterrogator.JoinableColumn;

/**
 * Classe di supporto per la valutazione Information Retrieval (IR):
 * gestisce gli Analyzer Lucene, il calcolo della ground truth insiemistica esatta,
 * le metriche di ranking (P@k, R@k, MAP@k, MRR, ContMAE) e l'esportazione in CSV.
 */
public final class IrEvaluationSupport {

    /** Costruttore privato per impedire l'istanziazione della classe di supporto. */
    private IrEvaluationSupport() {
    }

    /**
     * Associa un nome leggibile a un'istanza di {@link Analyzer} Lucene.
     */
    public static final class AnalyzerConfig {
        /** Etichetta descrittiva dell'analyzer (es. {@code "StandardAnalyzer"}). */
        public final String name;
        /** Istanza Lucene dell'analyzer da utilizzare in indicizzazione e query. */
        public final Analyzer analyzer;

        /**
         * @param name     nome identificativo della configurazione
         * @param analyzer istanza dell'analyzer Lucene
         */
        public AnalyzerConfig(String name, Analyzer analyzer) {
            this.name = name;
            this.analyzer = analyzer;
        }
    }

    /** Mappa ordinata dei termini distinti di una query pronta per {@link QueryInterrogator#searchJoinable}. */
    public static final class QueryTerms extends LinkedHashMap<String, String> {
        private static final long serialVersionUID = 1L;
    }

    /**
     * Rappresenta una colonna dopo l'applicazione dell'Analyzer Lucene,
     * contenente l'insieme esatto dei token indicizzabili.
     */
    public static final class AnalyzedColumnData {
        /** Identificativo sequenziale del documento colonna. */
        public final int docId;
        /** Identificativo della tabella sorgente. */
        public final String tableId;
        /** Indice della colonna nella tabella. */
        public final int column;
        /** Insieme dei token distinti prodotti dall'Analyzer per questa colonna. */
        public final Set<String> analyzedTokens;

        /**
         * @param docId          ID sequenziale del documento
         * @param tableId        ID della tabella
         * @param column         indice della colonna
         * @param analyzedTokens insieme dei token distinti della colonna
         */
        public AnalyzedColumnData(int docId, String tableId, int column, Set<String> analyzedTokens) {
            this.docId = docId;
            this.tableId = tableId;
            this.column = column;
            this.analyzedTokens = analyzedTokens;
        }
    }

    /**
     * Query sintetica generata campionando valori da una colonna sorgente del dataset.
     */
    public static final class RawQuerySample {
        /** ID della tabella da cui è stata generata la query (usato per escludere il self-match). */
        public final String sourceTableId;
        /** Indice della colonna sorgente da cui è stata generata la query. */
        public final int sourceColumn;
        /** Lista dei valori grezzi campionati (incluso un valore di rumore). */
        public final List<String> sampledRawValues;

        /**
         * @param sourceTableId    ID della tabella sorgente
         * @param sourceColumn     indice della colonna sorgente
         * @param sampledRawValues valori testuali campionati per la query
         */
        public RawQuerySample(String sourceTableId, int sourceColumn, List<String> sampledRawValues) {
            this.sourceTableId = sourceTableId;
            this.sourceColumn = sourceColumn;
            this.sampledRawValues = sampledRawValues;
        }
    }

    /**
     * Singolo risultato ideale nella ground truth esatta calcolata in memoria.
     */
    public static final class GroundTruthEntry {
        /** ID sequenziale del documento colonna. */
        public final int docId;
        /** ID della tabella candidata. */
        public final String tableId;
        /** Indice della colonna candidata. */
        public final int column;
        /** Cardinalità esatta dell'intersezione {@code |Q ∩ C|}. */
        public final int overlap;
        /** Rapporto di containment esatto {@code |Q ∩ C| / |Q|}. */
        public final double containment;

        /**
         * @param docId       ID sequenziale del documento
         * @param tableId     ID della tabella
         * @param column      indice della colonna
         * @param overlap     numero di token condivisi con la query
         * @param containment frazione di token della query coperti dalla colonna
         */
        public GroundTruthEntry(int docId, String tableId, int column, int overlap, double containment) {
            this.docId = docId;
            this.tableId = tableId;
            this.column = column;
            this.overlap = overlap;
            this.containment = containment;
        }
    }

    /** Chiave composita (tableId, column) per il lookup rapido nella ground truth. */
    private static final class ColumnKey {
        final String tableId;
        final int column;

        /**
         * @param tableId ID della tabella
         * @param column  indice della colonna
         */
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

    /** Alias tipizzato per un insieme ordinato di stringhe. */
    private static final class StringSet extends LinkedHashSet<String> {
        private static final long serialVersionUID = 1L;
    }

    /** Alias tipizzato per la mappa di lookup rapido {@code ColumnKey -> GroundTruthEntry}. */
    private static final class ColumnGtMap extends HashMap<ColumnKey, GroundTruthEntry> {
        private static final long serialVersionUID = 1L;
    }

    /**
     * Accumulatore delle metriche IR e temporali per una singola esecuzione (singolo seed).
     */
    public static final class SeedRunMetrics {
        /** Numero totale di query valutate nel run. */
        public int queryCount = 0;
        /** Somma cumulativa di Precision@k sulle query. */
        public double sumPrecisionAtK = 0.0;
        /** Somma cumulativa di Recall@k sulle query. */
        public double sumRecallAtK = 0.0;
        /** Somma cumulativa di Average Precision@k sulle query. */
        public double sumMapAtK = 0.0;
        /** Somma cumulativa del Reciprocal Rank sulle query. */
        public double sumMrr = 0.0;
        /** Somma cumulativa dell'errore medio assoluto sul containment. */
        public double sumContainmentMae = 0.0;
        /** Numero totale di documenti restituiti nei top-k su tutte le query. */
        public int totalReturnedDocs = 0;
        /** Numero di documenti restituiti il cui overlap coincide esattamente con la ground truth. */
        public int exactLuceneScoreMatches = 0;
        /** Tempo totale speso nelle ricerche Lucene in nanosecondi. */
        public long totalLatencyNanos = 0L;
        /** Numero di misurazioni di latenza registrate. */
        public int latencySamples = 0;

        /** Tempo di costruzione dell'indice Lucene in millisecondi. */
        public double buildTimeMs = 0.0;
        /** Numero di termini distinti presenti nel vocabolario dell'indice Lucene. */
        public int vocabTerms = 0;
        /** Dimensione su disco dell'indice Lucene in kilobyte. */
        public long indexSizeKb = 0L;

        /**
         * Registra il tempo di esecuzione di una singola ricerca Lucene.
         *
         * @param latencyNanos durata della query in nanosecondi
         */
        public void addLatency(long latencyNanos) {
            totalLatencyNanos += latencyNanos;
            latencySamples++;
        }

        /**
         * Accumula le metriche di qualità calcolate per una singola query.
         *
         * @param pAtK              Precision@k della query
         * @param rAtK              Recall@k della query
         * @param apAtK             Average Precision@k della query
         * @param rr                Reciprocal Rank del primo risultato rilevante
         * @param returnedDocs      numero di risultati valutati (fino a k)
         * @param exactScoreMatches numero di risultati con score overlap identico alla GT
         * @param containmentMae    errore medio assoluto sul containment per questa query
         */
        public void addQueryMetrics(double pAtK, double rAtK, double apAtK, double rr,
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

        /** @return Precision@k media su tutte le query del seed */
        public double avgPrecisionAtK() { return queryCount == 0 ? 1.0 : sumPrecisionAtK / queryCount; }
        /** @return Recall@k media su tutte le query del seed */
        public double avgRecallAtK() { return queryCount == 0 ? 1.0 : sumRecallAtK / queryCount; }
        /** @return Mean Average Precision@k (MAP@k) su tutte le query del seed */
        public double avgMapAtK() { return queryCount == 0 ? 1.0 : sumMapAtK / queryCount; }
        /** @return Mean Reciprocal Rank (MRR) su tutte le query del seed */
        public double avgMrr() { return queryCount == 0 ? 1.0 : sumMrr / queryCount; }
        /** @return frazione (0..1) di documenti restituiti con score overlap identico alla GT */
        public double exactScoreRate() { return totalReturnedDocs == 0 ? 1.0 : (double) exactLuceneScoreMatches / totalReturnedDocs; }
        /** @return errore medio assoluto (MAE) sul containment su tutte le query del seed */
        public double avgContainmentMae() { return queryCount == 0 ? 0.0 : sumContainmentMae / queryCount; }
        /** @return latenza media per query in millisecondi */
        public double avgLatencyMs() { return latencySamples == 0 ? 0.0 : (totalLatencyNanos / 1_000_000.0) / latencySamples; }
    }

    /**
     * Aggregatore multi-seed che calcola media e deviazione standard campionaria
     * delle metriche su più run indipendenti.
     */
    public static final class MultiSeedAggregator {
        public final List<Double> docFullList = new ArrayList<>();
        public final List<Double> docFiltList = new ArrayList<>();
        public final List<Double> pList = new ArrayList<>();
        public final List<Double> rList = new ArrayList<>();
        public final List<Double> mapList = new ArrayList<>();
        public final List<Double> mrrList = new ArrayList<>();
        public final List<Double> scoreMatchList = new ArrayList<>();
        public final List<Double> contMaeList = new ArrayList<>();
        public final List<Double> latFullList = new ArrayList<>();
        public final List<Double> latFiltList = new ArrayList<>();
        public final List<Double> buildFullMsList = new ArrayList<>();
        public final List<Double> buildFiltMsList = new ArrayList<>();
        public final List<Double> vocabFiltList = new ArrayList<>();
        public final List<Double> sizeFiltKbList = new ArrayList<>();

        /**
         * Registra i risultati medi di un singolo seed nell'aggregatore multi-seed.
         *
         * @param docFull      numero di colonne indicizzate nell'indice completo
         * @param docFilt      numero di colonne indicizzate nell'indice filtrato
         * @param fullRun      metriche raccolte sull'indice completo
         * @param filtVsFullGt metriche raccolte sull'indice filtrato confrontato con la GT completa
         */
        public void addSeedRun(int docFull, int docFilt, SeedRunMetrics fullRun, SeedRunMetrics filtVsFullGt) {
            docFullList.add((double) docFull);
            docFiltList.add((double) docFilt);
            pList.add(filtVsFullGt.avgPrecisionAtK());
            rList.add(filtVsFullGt.avgRecallAtK());
            mapList.add(filtVsFullGt.avgMapAtK());
            mrrList.add(filtVsFullGt.avgMrr());
            scoreMatchList.add(filtVsFullGt.exactScoreRate() * 100.0);
            contMaeList.add(filtVsFullGt.avgContainmentMae());
            latFullList.add(fullRun.avgLatencyMs());
            latFiltList.add(filtVsFullGt.avgLatencyMs());
            buildFullMsList.add(fullRun.buildTimeMs);
            buildFiltMsList.add(filtVsFullGt.buildTimeMs);
            vocabFiltList.add((double) filtVsFullGt.vocabTerms);
            sizeFiltKbList.add((double) filtVsFullGt.indexSizeKb);
        }

        /**
         * Calcola la media aritmetica di una lista di valori.
         *
         * @param values lista di valori numerici
         * @return media aritmetica, oppure {@code 0.0} se la lista è vuota
         */
        public static double mean(List<Double> values) {
            if (values.isEmpty()) return 0.0;
            double sum = 0.0;
            for (double v : values) sum += v;
            return sum / values.size();
        }

        /**
         * Calcola la deviazione standard campionaria (con denominatore {@code N - 1}).
         *
         * @param values lista di valori numerici
         * @return deviazione standard campionaria, oppure {@code 0.0} se ci sono meno di 2 elementi
         */
        public static double std(List<Double> values) {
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

    /**
     * Costruisce tutte e 4 le configurazioni di {@link Analyzer} confrontate nel progetto:
     * {@code Default(Keyword)}, {@code Whitespace+Lower}, {@code Simple(Letter)} e {@code StandardAnalyzer}.
     *
     * @return lista completa delle configurazioni analyzer
     * @throws IOException in caso di errore nella creazione dei {@link CustomAnalyzer}
     */
    public static List<AnalyzerConfig> buildAllAnalyzerConfigs() throws IOException {
        List<AnalyzerConfig> list = new ArrayList<>();

        list.add(new AnalyzerConfig("Default(Keyword)", CustomAnalyzer.builder()
                .withTokenizer("keyword")
                .addTokenFilter("lowercase")
                .build()));

        list.add(new AnalyzerConfig("Whitespace+Lower", CustomAnalyzer.builder()
                .withTokenizer("whitespace")
                .addTokenFilter("lowercase")
                .build()));

        list.addAll(buildTokenAnalyzerConfigs());
        return list;
    }

    /**
     * Costruisce i due analyzer tokenizzati ottimali ({@code Simple(Letter)} e {@code StandardAnalyzer})
     * usati per i benchmark di scalabilità.
     *
     * @return lista dei due analyzer tokenizzati
     * @throws IOException in caso di errore nella creazione di {@link CustomAnalyzer}
     */
    public static List<AnalyzerConfig> buildTokenAnalyzerConfigs() throws IOException {
        List<AnalyzerConfig> list = new ArrayList<>();

        list.add(new AnalyzerConfig("Simple(Letter)", CustomAnalyzer.builder()
                .withTokenizer("letter")
                .addTokenFilter("lowercase")
                .build()));

        list.add(new AnalyzerConfig("StandardAnalyzer", new StandardAnalyzer()));
        return list;
    }

    /**
     * Chiude tutte le istanze {@link Analyzer} aperte per liberare le relative risorse.
     *
     * @param configs lista delle configurazioni da chiudere
     */
    public static void closeAnalyzers(List<AnalyzerConfig> configs) {
        for (AnalyzerConfig cfg : configs) {
            cfg.analyzer.close();
        }
    }

    /**
     * Tokenizza in memoria tutte le colonne grezze utilizzando lo stesso {@link Analyzer}
     * impiegato da Lucene, producendo la rappresentazione esatta per la ground truth.
     *
     * @param rawColumns lista delle colonne grezze da analizzare
     * @param analyzer   analyzer Lucene da applicare ai valori delle celle
     * @param pool       pool di interning delle stringhe per ridurre l'uso di RAM
     * @return lista di {@link AnalyzedColumnData} con i token distinti per colonna
     * @throws IOException in caso di errore durante la tokenizzazione dello stream Lucene
     */
    public static List<AnalyzedColumnData> analyzeColumnsSinglePass(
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

    /**
     * Genera un insieme deterministico di query sintetiche campionando valori reali
     * da colonne con almeno 3 valori distinti e aggiungendo 1 valore di rumore da un'altra colonna.
     *
     * @param sourceColumns    colonne candidate da cui estrarre le query
     * @param numQueries       numero totale di query da generare
     * @param maxCellsPerQuery numero massimo di celle campionate dalla colonna sorgente
     * @param seed             seed del generatore casuale per la riproducibilità
     * @return lista di query sintetiche generate
     */
    public static List<RawQuerySample> generateRawQueries(
            List<RawColumnData> sourceColumns, int numQueries, int maxCellsPerQuery, long seed) {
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

    /**
     * Normalizza i valori grezzi delle query tramite {@link QueryInterrogator#normalizza(List)}
     * e li tokenizza con l'analyzer specificato per produrre la mappa dei termini di ricerca.
     *
     * @param rawQueries   lista delle query grezze campionate
     * @param interrogator istanza di {@link QueryInterrogator} usata per la normalizzazione
     * @param analyzer     analyzer Lucene allineato all'indice
     * @return lista di {@link QueryTerms} pronti per {@code searchJoinable}
     * @throws IOException in caso di errore durante l'analisi dei token
     */
    public static List<QueryTerms> buildNormalizedAnalyzedQueries(
            List<RawQuerySample> rawQueries, QueryInterrogator interrogator, Analyzer analyzer) throws IOException {
        List<QueryTerms> result = new ArrayList<>(rawQueries.size());
        for (RawQuerySample rq : rawQueries) {
            // Le query sintetiche rappresentano valori letterali del dataset, non
            // operatori booleani: '+' e '-' iniziali fanno parte del valore.
            java.util.Map<String, String> normalizedMap = new LinkedHashMap<>();
            for (String value : rq.sampledRawValues) {
                if (value != null && !value.isBlank()) {
                    normalizedMap.putIfAbsent(value.toLowerCase(java.util.Locale.ROOT), value);
                }
            }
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

    /**
     * Estrae i singoli token da una stringa di testo tramite un {@link TokenStream} Lucene
     * sul campo {@code "contenuto"}.
     *
     * @param analyzer  analyzer Lucene da utilizzare
     * @param text      testo di input da tokenizzare
     * @param outTokens insieme di destinazione in cui aggiungere i token estratti
     * @param pool      pool opzionale per l'interning delle stringhe (può essere {@code null})
     * @throws IOException in caso di errore di lettura dal {@link TokenStream}
     */
    private static void extractTokensSinglePass(
            Analyzer analyzer, String text, StringSet outTokens, StringPool pool) throws IOException {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        try (TokenStream ts = analyzer.tokenStream("contenuto", text)) {
            CharTermAttribute termAttr = ts.addAttribute(CharTermAttribute.class);
            ts.reset();
            while (ts.incrementToken()) {
                String tok = termAttr.toString();
                if (!tok.isEmpty()) {
                    outTokens.add(pool != null ? pool.deduplicate(tok) : tok);
                }
            }
            ts.end();
        }
    }

    /**
     * Calcola in memoria la ground truth esatta secondo la semantica MergeList:
     * conta l'intersezione insiemistica {@code |Q ∩ C|} tra la query e tutte le colonne,
     * escludendo la colonna sorgente e ordinando per {@code overlap} decrescente.
     *
     * @param allColumns     lista di tutte le colonne analizzate nel corpus
     * @param queryKeys      termini distinti della query
     * @param excludeTableId ID della tabella sorgente da escludere (o {@code null} per non escludere)
     * @param excludeColumn  indice della colonna sorgente da escludere
     * @return lista ordinata delle colonne joinable con {@code overlap > 0}
     */
    public static List<GroundTruthEntry> computeLuceneEquivalentGroundTruth(
            List<AnalyzedColumnData> allColumns,
            QueryTerms queryKeys,
            String excludeTableId,
            int excludeColumn) {

        Set<String> qSet = queryKeys.keySet();
        int qSize = qSet.size();
        List<GroundTruthEntry> matches = new ArrayList<>();

        for (AnalyzedColumnData col : allColumns) {
            if (excludeTableId != null && col.tableId.equals(excludeTableId) && col.column == excludeColumn) {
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

    /**
     * Filtra dai risultati restituiti da Lucene l'eventuale colonna sorgente (self-match)
     * e tronca la lista ai primi {@code k} risultati.
     *
     * @param candidates    lista dei candidati restituiti da {@code searchJoinable}
     * @param sourceTableId ID della tabella sorgente da escludere (o {@code null})
     * @param sourceColumn  indice della colonna sorgente da escludere
     * @param k             numero massimo di risultati da mantenere
     * @return lista filtrata di al più {@code k} colonne joinable
     */
    public static List<JoinableColumn> excludeSourceColumn(
            List<JoinableColumn> candidates, String sourceTableId, int sourceColumn, int k) {
        List<JoinableColumn> filtered = new ArrayList<>(k);
        for (JoinableColumn cand : candidates) {
            if (sourceTableId != null && cand.tableId().equals(sourceTableId) && cand.column() == sourceColumn) {
                continue;
            }
            filtered.add(cand);
            if (filtered.size() == k) {
                break;
            }
        }
        return filtered;
    }

    /**
     * Valuta una lista di risultati top-k rispetto alla ground truth calcolando
     * Precision@k, Recall@k, Average Precision@k, Reciprocal Rank, ScoreMatch e ContMAE,
     * tenendo conto di eventuali pareggi (tie) sulla soglia del k-esimo score.
     *
     * @param topDocsResults lista dei risultati restituiti da Lucene (già privi di self-match)
     * @param groundTruth    lista completa dei risultati ideali ordinati per overlap
     * @param k              soglia di taglio top-k
     * @param latencyNanos   tempo impiegato dalla query in nanosecondi
     * @param acc            accumulatore in cui sommare le metriche della query
     */
    public static void evaluateLuceneTopDocs(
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

    /**
     * Calcola l'occupazione totale su disco di una directory indice Lucene in kilobyte.
     *
     * @param dir percorso della directory dell'indice
     * @return dimensione complessiva in KB (minimo {@code 1L} se la directory esiste)
     */
    public static long computeDirectorySizeKb(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return 0L;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            long bytes = walk.filter(Files::isRegularFile)
                    .mapToLong(p -> {
                        try {
                            return Files.size(p);
                        } catch (IOException e) {
                            return 0L;
                        }
                    })
                    .sum();
            return Math.max(1L, bytes / 1024L);
        } catch (IOException e) {
            return 0L;
        }
    }

    /**
     * Conta il numero di termini distinti presenti nel dizionario invertito Lucene
     * per uno specifico campo indicizzato.
     *
     * @param indexDir  percorso della directory dell'indice Lucene
     * @param fieldName nome del campo Lucene da ispezionare (es. {@code "contenuto"})
     * @return numero totale di termini distinti attraverso tutti i segmenti dell'indice
     * @throws IOException in caso di errore nella lettura dei segmenti Lucene
     */
    public static int countDistinctIndexTerms(Path indexDir, String fieldName) throws IOException {
        Set<String> distinctTerms = new HashSet<>();
        try (Directory dir = FSDirectory.open(indexDir);
             DirectoryReader reader = DirectoryReader.open(dir)) {
            for (LeafReaderContext ctx : reader.leaves()) {
                Terms terms = ctx.reader().terms(fieldName);
                if (terms != null) {
                    TermsEnum te = terms.iterator();
                    BytesRef ref;
                    while ((ref = te.next()) != null) {
                        distinctTerms.add(ref.utf8ToString());
                    }
                }
            }
        }
        return distinctTerms.size();
    }

    /**
     * Scrive i risultati tabellari in un file CSV codificato in UTF-8,
     * creando automaticamente le directory intermedie se assenti.
     *
     * @param csvPath percorso del file CSV di destinazione
     * @param headers lista delle intestazioni di colonna
     * @param rows    lista delle righe di dati da serializzare
     * @throws IOException in caso di errore di scrittura su file
     */
    public static void writeCsv(Path csvPath, List<String> headers, List<List<String>> rows) throws IOException {
        if (csvPath.getParent() != null) {
            Files.createDirectories(csvPath.getParent());
        }
        try (BufferedWriter writer = Files.newBufferedWriter(csvPath, StandardCharsets.UTF_8)) {
            writer.write(formatCsvRow(headers));
            writer.newLine();
            for (List<String> row : rows) {
                writer.write(formatCsvRow(row));
                writer.newLine();
            }
        }
    }

    /**
     * Formatta una singola riga CSV gestendo l'escape di virgole, virgolette e ritorni a capo.
     *
     * @param values lista dei valori delle celle della riga
     * @return stringa formattata conforme allo standard RFC 4180
     */
    private static String formatCsvRow(List<String> values) {
        return values.stream()
                .map(val -> {
                    String safe = (val == null) ? "" : val;
                    if (safe.contains(",") || safe.contains("\"") || safe.contains("\n")) {
                        return "\"" + safe.replace("\"", "\"\"") + "\"";
                    }
                    return safe;
                })
                .collect(Collectors.joining(","));
    }
}
