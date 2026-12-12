package hw5.homework5.search_engine;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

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
import org.apache.lucene.search.IndexSearcher;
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

    public QueryInterrogator(String directoryIndici) throws ParseException, IOException {
        /*
         * Fa una ricerca sugli indici della directory che è passata al costruttore come
         * stringa
         */
        Directory directory = FSDirectory.open(Paths.get(directoryIndici));
        this.analyzer = // new KeywordAnalyzer();
                CustomAnalyzer.builder()
                        .withTokenizer("pattern",
                                "pattern", "\"((?:[^\"\\\\]|\\\\.)*)\"",
                                "group", "1")
                        .addTokenFilter("lowercase")
                        .build();

        this.reader = DirectoryReader.open(directory);
        this.searcher = new IndexSearcher(reader);
    }

    // Stampa i risultati della ricerca sulla riga di comando
    public List<Articolo> interrogate(String queryTestuale) throws Exception {
        /*
         * Chiedo all'analyzer di tokenizzare la stringa di input dell'utente, poi ogni
         * token viene aggiunto alla query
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
        System.out.println();
        System.out.println(query + "\nNumero di documenti trovati: " + hits.totalHits.value());
        List<Articolo> risultati = new ArrayList<>();

        for (ScoreDoc scoreDoc : hits.scoreDocs) {
            Document doc = storedFields.document(scoreDoc.doc);
            String id = doc.get("id");
            StringBuilder contenuto = new StringBuilder();

            for (String s : doc.getValues("contenuto")) {
                if (contenuto.length() > 0) {
                    contenuto.append(" ");
                }
                contenuto.append(s);
            }
            // System.out.println("String id = " + id + " | Titolo = " + doc.get("titolo") +
            // " | Contenuto = " + contenuto.toString() + " | Abstract = " +
            // doc.get("abstract"));
            Articolo colonna = new Articolo(
                    id,
                    doc.get("titolo"),
                    contenuto.toString(),
                    doc.get("abstract"));
            risultati.add(colonna);
        }
        return risultati;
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
        try {
            if (reader != null) {
                reader.close();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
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

    /*
     * public QueryParser getQueryParser() {
     * return queryParser;
     * }
     * 
     * public void setQueryParser(QueryParser queryParser) {
     * this.queryParser = queryParser;
     * }
     */

}
