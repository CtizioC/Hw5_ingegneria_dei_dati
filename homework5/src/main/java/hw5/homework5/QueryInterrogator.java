package hw5.homework5;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.ArrayList;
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
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.Term;
import org.apache.lucene.queryparser.classic.ParseException;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.ConstantScoreQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

public class QueryInterrogator {

    private IndexReader reader;
    private IndexSearcher searcher;
    private Analyzer analyzer;
    private Directory directory;

    public QueryInterrogator(String directoryIndici) throws ParseException, IOException {
        /*
- Fa una ricerca sugli indici della directory che è passata al costruttore come
- stringa
         */
        this.directory = FSDirectory.open(Paths.get(directoryIndici));
        this.analyzer = // new KeywordAnalyzer();
                CustomAnalyzer.builder()
                        .withTokenizer("pattern",
                                "pattern", "\"((?:[^\"\\\\]|\\\\.)*)\"",
                                "group", "1")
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
- Chiedo all'analyzer di tokenizzare la stringa di input dell'utente, poi ogni
- token viene aggiunto alla query
         */
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        List<String> elementiColonna = new ArrayList<>();

        try (TokenStream ts = analyzer.tokenStream("contenuto", queryTestuale)) {
            CharTermAttribute termAtt = ts.addAttribute(CharTermAttribute.class);
            ts.reset(); // obbligatorio prima di incrementToken()
            while (ts.incrementToken()) {
                // elementiColonna.add(termAtt.toString());
                TermQuery q = new TermQuery(new Term("contenuto", termAtt.toString()));
                builder.add(new BooleanClause(q, BooleanClause.Occur.SHOULD));
            }
            ts.end(); // obbligatorio dopo l'ultimo token
        }

        Query query = builder.build();
        TopDocs hits = searcher.search(query, 10);
        StoredFields storedFields = searcher.storedFields();
        System.out.println(query + "\n\nNumero di documenti trovati: " + hits.totalHits.value());
        Map<String, List<ScoreTable>> risultati = new LinkedHashMap<>();
        risultati.put(queryTestuale, new ArrayList<>());
        for (ScoreDoc scoreDoc : hits.scoreDocs) {
            risultati.get(queryTestuale).add(getScore(storedFields, scoreDoc));
           // getScore(storedFields, scoreDoc);
           }
         /*    Document doc = storedFields.document(scoreDoc.doc);

            System.out.println("-------------------------");
            System.out.println("Colonna: ");
            for (String s : doc.getValues("contenuto")) {
                System.out.println(s);
            }
            System.out.println("Appartenente alla tabella: " + doc.get("id"));
            System.out.println("Punteggio: " + scoreDoc.score);
        }*/
        // return hits.totalHits.value();
        return risultati;
    }

    // Calcola il punteggio di una colonna rispetto alla query, stampando le informazioni della colonna e il punteggio
    public ScoreTable getScore(StoredFields storedFields, ScoreDoc scoreDoc) throws IOException {
            Document doc = storedFields.document(scoreDoc.doc);

            System.out.println("-------------------------");
            System.out.println("Colonna: ");
            for (String s : doc.getValues("contenuto")) {
                System.out.println(s);
            }
            System.out.println("Appartenente alla tabella: " + doc.get("id"));
            System.out.println("Punteggio: " + scoreDoc.score);
            ScoreTable scoreTable = new ScoreTable(doc.get("id"));
            int column = doc.getField("colonna").numericValue().intValue();
            scoreTable.getScorePerColumn().put(Integer.toString(column), scoreDoc.score);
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
            if (directory != null) directory.close();
        } catch (IOException e) {
            if (closeError == null) closeError = e;
            else closeError.addSuppressed(e);
        } finally {
            directory = null;
        }
        if (analyzer != null) analyzer.close();
        analyzer = null;
        if (closeError != null) throw new IllegalStateException("Errore durante la chiusura dell'indice Lucene", closeError);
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

    public record JoinableColumn(String tableId, int column, int overlap, double containment) {}

    private static final Pattern CELLA = Pattern.compile(
            "(?:(\\+|-|\\bAND\\s+NOT\\b|\\bAND\\b|\\bOR\\b|\\bNOT\\b)\\s*)?\"((?:[^\"\\\\]|\\\\.)*)\"",
            Pattern.CASE_INSENSITIVE);

    /** Estrae i valori tra virgolette e gli eventuali operatori booleani (+, -, AND, OR, NOT) dalla riga digitata dall'utente. */
    public List<String> parseQueryValues(String input) {
        List<String> values = new ArrayList<>();
        Matcher m = CELLA.matcher(input);
        boolean lastHadExplicitOp = false;

        while (m.find()) {
            String op = m.group(1);
            String val = m.group(2);
            if (op == null) {
                values.add(val);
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
        }
        return values;
    }

    /** chiave normalizzata (come nell'indice) -> valore originale; deduplica e scarta i vuoti. */
    public Map<String, String> normalizza(List<String> values) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String v : values) {
            if (v == null || v.isBlank()) continue;
            String prefix = "";
            String raw = v;
            if (v.startsWith("+") || v.startsWith("-")) {
                prefix = v.substring(0, 1);
                raw = v.substring(1);
            }
            if (raw.isBlank()) continue;

            String plainLower = raw.toLowerCase(Locale.ROOT);
            if ("-".equals(prefix)) {
                m.remove(plainLower);
                m.remove("+" + plainLower);
            } else if (m.containsKey("-" + plainLower)) {
                continue;
            } else if ("+".equals(prefix)) {
                m.remove(plainLower);
            }
            m.putIfAbsent(prefix + plainLower, raw);
        }
        return m;
    }

    /** Top-k colonne per overlap esatto con l'insieme di valori della query. */
    public List<JoinableColumn> searchJoinable(Map<String, String> queryKeys, int k) throws IOException {
        // Lucene limita le clausole (default 1024): alziamo il limite se la query è più grande
        IndexSearcher.setMaxClauseCount(Math.max(1024, queryKeys.size()));

        BooleanQuery.Builder b = new BooleanQuery.Builder();
        int positiveCount = 0;

        for (String key : queryKeys.keySet()) {
            if (key.startsWith("-")) {
                b.add(new TermQuery(new Term("contenuto", key.substring(1))),
                      BooleanClause.Occur.MUST_NOT);
            } else if (key.startsWith("+")) {
                b.add(new ConstantScoreQuery(new TermQuery(new Term("contenuto", key.substring(1)))),
                      BooleanClause.Occur.MUST);
                positiveCount++;
            } else {
                b.add(new ConstantScoreQuery(new TermQuery(new Term("contenuto", key))),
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
            int overlap = Math.round(sd.score);   // somma di 1.0 per ogni termine in comune
            res.add(new JoinableColumn(
                    d.get("id"),
                    d.getField("colonna").numericValue().intValue(),
                    overlap,
                    (double) overlap / denom));   // containment di Q in C
        }
        return res;
    }
}