package hw5.homework5.search_engine;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.custom.CustomAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexableField;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.Terms;
import org.apache.lucene.queryparser.classic.ParseException;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.ConstantScoreQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

import hw5.homework5.ScoreTable;

public class QueryInterrogator {

    private IndexReader reader;
    private IndexSearcher searcher;
    private Analyzer analyzer;
    private Directory directory;

    public QueryInterrogator(String directoryIndici) throws ParseException, IOException {
        /*
         * - Fa una ricerca sugli indici della directory che è passata al costruttore
         * come stringa
         */
        this.directory = FSDirectory.open(Paths.get(directoryIndici));
        this.analyzer = CustomAnalyzer.builder()
                .withTokenizer("letter")
                .addTokenFilter("lowercase")
                .build();

        this.reader = DirectoryReader.open(this.directory);
        System.out.println("Leggo indice da: " + Paths.get(directoryIndici).toAbsolutePath()
                + " | numDocs=" + reader.numDocs());
        this.searcher = new IndexSearcher(reader);
    }

    public static String csvEscape(String value) {
        if (value == null) {
            return "\"\"";
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    // Stampa i risultati della ricerca sulla riga di comando
    public Map<String, List<ScoreTable>> interrogate(String queryTestuale) throws Exception {
        /*
         * - Chiedo all'analyzer di tokenizzare la stringa di input dell'utente, poi
         * ogni token viene aggiunto alla query
         */
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        List<String> parsed = parseQueryValues(queryTestuale);

        if (!parsed.isEmpty()) {
            Map<String, String> normalized = normalizza(parsed);
            for (Map.Entry<String, String> entry : normalized.entrySet()) {
                String key = entry.getKey();
                Query valueQuery = buildTextQuery(entry.getValue());
                if (key.startsWith("-")) {
                    builder.add(valueQuery, BooleanClause.Occur.MUST_NOT);
                } else if (key.startsWith("+")) {
                    builder.add(valueQuery, BooleanClause.Occur.MUST);
                } else {
                    builder.add(valueQuery, BooleanClause.Occur.SHOULD);
                }
            }
        } else {
            buildPlainTextQuery(queryTestuale, builder);
        }

        Query query = builder.build();
        TopDocs hits = searcher.search(query, 10);
        StoredFields storedFields = searcher.storedFields();
        System.out.println();
        System.out.println(query + "\nNumero di documenti trovati: " + hits.totalHits.value());
        Map<String, List<ScoreTable>> risultati = new LinkedHashMap<>();
        risultati.put(queryTestuale, new ArrayList<>());
        for (ScoreDoc scoreDoc : hits.scoreDocs) {
            risultati.get(queryTestuale).add(getScore(storedFields, scoreDoc));
        }
        /*
         * Document doc = storedFields.document(scoreDoc.doc);
         * 
         * System.out.println("-------------------------");
         * System.out.println("Colonna: ");
         * for (String s : doc.getValues("contenuto")) {
         * System.out.println(s);
         * }
         * System.out.println("Appartenente alla tabella: " + doc.get("id"));
         * System.out.println("Punteggio: " + scoreDoc.score);
         * }
         */
        return risultati;
    }

    // Calcola il punteggio di una colonna rispetto alla query, stampando le
    // informazioni della colonna e il punteggio
    public ScoreTable getScore(StoredFields storedFields, ScoreDoc scoreDoc) throws IOException {
        Document doc = storedFields.document(scoreDoc.doc);

        // ID effettivo della tabella DBpedia
        String tableId = doc.get("id");

        // Nome della tabella già memorizzato da indexParquet()
        String tableName = doc.get("nomeTabella");

        if (tableName == null || tableName.isBlank()) {
            tableName = "Nome non disponibile";
        }

        String columnName = doc.get("nomeColonna");

        // TODO Non necessario
        int columnIndex = -1;
        IndexableField field = doc.getField("colonna");
        if (field != null)
            columnIndex = field.numericValue().intValue();

        // Valori della colonna
        List<String> values = Arrays.asList(
                doc.getValues("contenuto"));

        // Crea ScoreTable
        ScoreTable scoreTable = new ScoreTable(tableId);

        scoreTable.setTableName(tableName);

        scoreTable.addColumn(
                columnIndex,
                scoreDoc.score,
                values);

        // Assegna il nome della colonna
        if (!scoreTable.getColumns().isEmpty()) {

            if (columnName == null
                    || columnName.isBlank()
                    || columnName.equalsIgnoreCase("column.name")) {

                columnName = "Colonna " + columnIndex;
            }

            scoreTable.getColumns()
                    .get(0)
                    .setName(columnName);
        }

        // Debug
        System.out.println("ID tabella: " + tableId);
        System.out.println("Nome tabella: " + tableName);
        System.out.println("Nome colonna: " + columnName);

        return scoreTable;
    }

    // Rende la query dell'utente compatibile con Lucene, aggiungendo il prefisso
    // del campo e gestendo le virgolette.
    public String modificaStringa(String line) {

        if (line == null || line.trim().isEmpty()) {
            throw new IllegalArgumentException("Query vuota.");
        }

        String[] parts = line.trim().split("\\s+", 2);

        if (parts.length < 2) {
            throw new IllegalArgumentException("Query non valida.");
        }

        String keyword = parts[0].toLowerCase();
        String testo = parts[1].trim();
        String luceneQuery;

        if (testo.isEmpty()) {
            throw new IllegalArgumentException("Query senza termini.");
        }

        if (keyword.equals("contenuto") || keyword.equals("nome") || keyword.equals("abstract")) {
            if (testo.length() > 1 && testo.startsWith("\"") && testo.endsWith("\"")) {
                // contenuto "frase" -> phrase query
                luceneQuery = keyword + testo;
            } else {
                // contenuto t1 t2 -> query per termini
                luceneQuery = perTermini(keyword, testo);
            }
        } else {
            throw new IllegalArgumentException("Query non valida: usa 'nome' o 'contenuto'.");
        }

        return luceneQuery;
    }

    private Query buildTextQuery(String value) throws IOException {
        List<String> terms = new ArrayList<>();
        try (TokenStream ts = analyzer.tokenStream("contenuto", value)) {
            CharTermAttribute termAtt = ts.addAttribute(CharTermAttribute.class);
            ts.reset();
            while (ts.incrementToken()) {
                terms.add(termAtt.toString());
            }
            ts.end();
        }
        if (terms.isEmpty()) {
            return new MatchAllDocsQuery();
        }
        if (terms.size() == 1) {
            return new TermQuery(new Term("contenuto", terms.get(0)));
        }

        PhraseQuery.Builder phrase = new PhraseQuery.Builder();
        for (int i = 0; i < terms.size(); i++) {
            phrase.add(new Term("contenuto", terms.get(i)), i);
        }
        return phrase.build();
    }

    private void buildPlainTextQuery(String text, BooleanQuery.Builder builder) throws IOException {
        String[] tokens = text == null ? new String[0]
                : text.toLowerCase(Locale.ROOT).replace(",", " ").trim().split("\\s+");
        if (tokens.length == 0)
            return;

        boolean nextMust = false;
        boolean nextNot = false;
        for (String token : tokens) {
            if (token.isBlank())
                continue;
            String upper = token.toUpperCase(Locale.ROOT);
            if (upper.equals("AND")) {
                nextMust = true;
                nextNot = false;
            } else if (upper.equals("OR")) {
                nextMust = false;
                nextNot = false;
            } else if (upper.equals("NOT")) {
                nextNot = true;
                nextMust = false;
            } else {
                Query query = buildTextQuery(token);
                BooleanClause.Occur occur = nextNot
                        ? BooleanClause.Occur.MUST_NOT
                        : (nextMust ? BooleanClause.Occur.MUST : BooleanClause.Occur.SHOULD);
                builder.add(query, occur);
                nextMust = false;
                nextNot = false;
            }
        }
    }

    // Trasforma "t1 t2" in "campo:t1 campo:t2" (termini opzionali)
    private static String perTermini(String campo, String testo) {

        StringBuilder sb = new StringBuilder();
        for (String t : testo.split("\\s+")) {
            sb.append(campo).append(":").append(QueryParser.escape(t)).append(" ");
        }

        return sb.toString().trim();
    }

    public void close() {
        IOException closeError = null;
        try {
            if (reader != null) {
                reader.close();
            }
        } catch (IOException e) {
            closeError = e;
        } finally {
            reader = null;
        }
        try {
            if (directory != null)
                directory.close();
        } catch (IOException e) {
            if (closeError == null)
                closeError = e;
            else
                closeError.addSuppressed(e);
        } finally {
            directory = null;
        }
        if (analyzer != null)
            analyzer.close();
        analyzer = null;
        if (closeError != null)
            throw new IllegalStateException("Errore durante la chiusura dell'indice Lucene", closeError);
    }

    /* Getter e Setter */

    public IndexReader getReader() {
        return reader;
    }

    public void setReader(IndexReader reader) {
        this.reader = reader;
    }

    public IndexSearcher getSearcher() {
        return searcher;
    }

    public void setSearcher(IndexSearcher searcher) {
        this.searcher = searcher;
    }

    public record JoinableColumn(String tableId, int column, int overlap, double containment) {
    }

    private static final Pattern CELLA = Pattern.compile(
            "(?:(\\+|-|\\bAND\\s+NOT\\b|\\bAND\\b|\\bOR\\b|\\bNOT\\b)\\s*)?\"((?:[^\"\\\\]|\\\\.)*)\"",
            Pattern.CASE_INSENSITIVE);

    /*
     * Estrae i valori tra virgolette e gli eventuali operatori booleani (+, -, AND,
     * OR, NOT) dalla riga digitata dall'utente.
     */
    public List<String> parseQueryValues(String input) {
        List<String> values = new ArrayList<>();
        Matcher m = CELLA.matcher(input);
        boolean lastHadExplicitOp = false;
        int previousEnd = -1;

        while (m.find()) {
            String op = m.group(1);
            String val = m.group(2);
            if (op == null) {
                boolean separatedByWhitespace = previousEnd >= 0
                        && input.substring(previousEnd, m.start()).trim().isEmpty();
                if (separatedByWhitespace && !values.isEmpty()) {
                    int lastIdx = values.size() - 1;
                    values.set(lastIdx, "+" + values.get(lastIdx).replaceFirst("^[-+]", ""));
                    values.add("+" + val);
                } else {
                    values.add(val);
                }
                lastHadExplicitOp = false;
            } else {
                String upperOp = op.trim().toUpperCase(Locale.ROOT);
                if (upperOp.equals("-") || upperOp.endsWith("NOT")) {
                    values.add("-" + val);
                } else if (upperOp.equals("+") || upperOp.equals("AND")) {
                    if (upperOp.equals("AND") && !values.isEmpty() && !lastHadExplicitOp) {
                        int lastIdx = values.size() - 1;
                        values.set(lastIdx, "+" + values.get(lastIdx));
                    }
                    values.add("+" + val);
                } else {
                    values.add(val);
                }
                lastHadExplicitOp = true;
            }
            previousEnd = m.end();
        }
        return values;
    }

    /*
     * chiave normalizzata (come nell'indice) -> valore originale; deduplica e
     * scarta i vuoti.
     */
    public Map<String, String> normalizza(List<String> values) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String v : values) {
            if (v == null || v.isBlank())
                continue;
            String prefix = "";
            String raw = v;
            if (v.startsWith("+") || v.startsWith("-")) {
                prefix = v.substring(0, 1);
                raw = v.substring(1);
            }
            if (raw.isBlank())
                continue;

            String plainLower = normalizzaTesto(raw);
            if (plainLower.isEmpty())
                continue;
            String originale = raw.trim().replaceAll("\\s+", " ");
            if ("-".equals(prefix)) {
                m.remove(plainLower);
                m.remove("+" + plainLower);
            } else if (m.containsKey("-" + plainLower)) {
                continue;
            } else if ("+".equals(prefix)) {
                m.remove(plainLower);
            }
            m.putIfAbsent(prefix + plainLower, originale);
        }
        return m;
    }

    /* Normalizzazione condivisa per valori indicizzati e chiavi di join. */
    public static String normalizzaTesto(String value) {
        if (value == null)
            return "";
        return value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /* Top-k colonne per overlap esatto con l'insieme di valori della query. */
    public List<JoinableColumn> searchJoinable(Map<String, String> queryKeys, int k) throws IOException {
        Terms exactTerms = MultiTerms.getTerms(reader, "contenuto_exact");
        if (exactTerms == null) {
            return searchJoinableLegacy(queryKeys, k);
        }

        // Lucene limita le clausole (default 1024) quindi alziamo il limite
        IndexSearcher.setMaxClauseCount(Math.max(1024, queryKeys.size()));

        BooleanQuery.Builder b = new BooleanQuery.Builder();
        int positiveCount = 0;

        for (String key : queryKeys.keySet()) {
            if (key.startsWith("-")) {
                b.add(new TermQuery(new Term("contenuto_exact", key.substring(1))),
                        BooleanClause.Occur.MUST_NOT);
            } else if (key.startsWith("+")) {
                b.add(new ConstantScoreQuery(new TermQuery(new Term("contenuto_exact", key.substring(1)))),
                        BooleanClause.Occur.MUST);
                positiveCount++;
            } else {
                b.add(new ConstantScoreQuery(new TermQuery(new Term("contenuto_exact", key))),
                        BooleanClause.Occur.SHOULD);
                positiveCount++;
            }
        }

        if (positiveCount == 0 && !queryKeys.isEmpty()) {
            b.add(new MatchAllDocsQuery(), BooleanClause.Occur.FILTER);
        }

        TopDocs hits = searcher.search(b.build(), k);
        StoredFields sf = searcher.storedFields();
        int denom = Math.max(1, positiveCount);

        List<JoinableColumn> res = new ArrayList<>();
        for (ScoreDoc sd : hits.scoreDocs) {
            Document d = sf.document(sd.doc);
            int overlap = Math.round(sd.score); // somma di 1.0 per ogni termine in comune
            res.add(new JoinableColumn(
                    d.get("id"),
                    d.getField("colonna").numericValue().intValue(),
                    overlap,
                    (double) overlap / denom)); // containment di Q in C
        }
        return res;
    }

    /** Compatibilita con indici creati prima del campo contenuto_exact. */
    private List<JoinableColumn> searchJoinableLegacy(Map<String, String> queryKeys, int k) throws IOException {
        BooleanQuery.Builder b = new BooleanQuery.Builder();
        int positiveCount = 0;

        for (Map.Entry<String, String> entry : queryKeys.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key.startsWith("-"))
                continue;
            b.add(buildTextQuery(value), BooleanClause.Occur.SHOULD);
            positiveCount++;
        }

        if (positiveCount == 0) {
            b.add(new MatchAllDocsQuery(), BooleanClause.Occur.FILTER);
        }

        TopDocs hits = searcher.search(b.build(), Math.max(k, 10000));
        StoredFields sf = searcher.storedFields();
        List<String> positive = new ArrayList<>();
        List<String> negative = new ArrayList<>();
        for (Map.Entry<String, String> entry : queryKeys.entrySet()) {
            String key = entry.getKey();
            String normalized = normalizzaTesto(entry.getValue());
            if (key.startsWith("-"))
                negative.add(normalized);
            else
                positive.add(normalized);
        }

        List<JoinableColumn> res = new ArrayList<>();
        for (ScoreDoc sd : hits.scoreDocs) {
            Document d = sf.document(sd.doc);
            List<String> values = java.util.Arrays.stream(d.getValues("contenuto"))
                    .map(QueryInterrogator::normalizzaTesto)
                    .toList();
            if (values.stream().anyMatch(negative::contains))
                continue;

            int overlap = 0;
            for (String value : positive) {
                if (values.contains(value))
                    overlap++;
            }
            if (overlap == 0)
                continue;

            res.add(new JoinableColumn(
                    d.get("id"),
                    d.getField("colonna").numericValue().intValue(),
                    overlap,
                    (double) overlap / Math.max(1, positiveCount)));
        }

        res.sort((left, right) -> {
            int overlap = Integer.compare(right.overlap(), left.overlap());
            return overlap != 0 ? overlap : Double.compare(right.containment(), left.containment());
        });
        if (res.size() > k)
            return new ArrayList<>(res.subList(0, k));
        return res;
    }
}
