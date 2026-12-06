package hw5.homework5;


import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.core.KeywordAnalyzer;
import org.apache.lucene.analysis.custom.CustomAnalyzer;
import org.apache.lucene.analysis.it.ItalianAnalyzer;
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

import java.io.IOException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;


public class QueryInterrogator {

    private IndexReader reader;
    private IndexSearcher searcher;
    private Analyzer analyzer;

    
    public QueryInterrogator(String directoryIndici) throws ParseException, IOException {
      
        Directory directory = FSDirectory.open(Paths.get(directoryIndici));		//fa una ricerca sugli indici della directory che è passata al costruttore come stringa
        this.analyzer = //new KeywordAnalyzer();
        		 CustomAnalyzer.builder()
        	    .withTokenizer("pattern", 
                        "pattern", "\"((?:[^\"\\\\]|\\\\.)*)\"", 
                        "group", "1")
        	    .addTokenFilter("lowercase")
        	    .build();
        		
        this.reader = DirectoryReader.open(directory);
        this.searcher = new IndexSearcher(reader);
    }

    // Stampa i risultati della ricerca
    public void interrogate(String queryTestuale) throws Exception {

    	/*//String queryModificata = modificaStringa(queryTestuale);
    	QueryParser queryParser=new QueryParser("contenuto", this.analyzer);
        Query query;
        try {
            query = queryParser.parse(queryTestuale);
        } catch (ParseException | RuntimeException e) {
            reader.close();
            throw e;
        }*/
    	
    	BooleanQuery.Builder builder = new BooleanQuery.Builder();
    	
    	List<String> elementiColonna = new ArrayList<>();		//chiedo all'analyzer di tokenizzare la stringa di input dell'utente, poi ogni token viene aggiunto alla query
        try (TokenStream ts = analyzer.tokenStream("contenuto", queryTestuale)) {
            CharTermAttribute termAtt = ts.addAttribute(CharTermAttribute.class);
            ts.reset();                       // obbligatorio prima di incrementToken()
            while (ts.incrementToken()) {
                //elementiColonna.add(termAtt.toString());
            	TermQuery q = new TermQuery(new Term("contenuto", termAtt.toString()));
            	builder.add(new BooleanClause(q,  BooleanClause.Occur.SHOULD));
            }
            ts.end();                         // obbligatorio dopo l'ultimo token
        }
    	
        Query query = builder.build();
    	
        
        TopDocs hits = searcher.search(query, 5);
        StoredFields storedFields = searcher.storedFields();
        System.out.println("Query: "+query+"\n\n"
        		+ "Numero di documenti trovati: " + hits.totalHits.value());
        for (ScoreDoc scoreDoc : hits.scoreDocs) {

            Document doc = storedFields.document(scoreDoc.doc);

            System.out.println("-------------------------");
            System.out.println("Colonna: ");
            for(String s: doc.getValues("contenuto")) {
            	System.out.println(s);
            }
            System.out.println("Appartenente alla tabella: " + doc.get("id"));
            System.out.println("Punteggio: " + scoreDoc.score);
        }
    }

    
    
    
    
    
    
    
    // Rende la query dell'utente compatibile con Lucene, aggiungendo il prefisso del campo e gestendo le virgolette.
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

        if (keyword.equals("contenuto")||keyword.equals("nome")||keyword.equals("abstract")) {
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

    // Recupera il nome del file dal documento Lucene
    private String nomeFile(Document doc) {

        /*if (campo.equals("nome")) {
            return doc.get("nome");
        }

        String id = doc.get("id");
        return Paths.get(id).getFileName().toString();*/
    	return doc.get("nome");			//a prescindere da cosa hai chiesto ti restituisce il nome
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

    /*public List<String> cerca(int k) throws IOException {
        List<String> risultati = new ArrayList<>();

        if (k <= 0) {
            return risultati;
        }

        TopDocs hits = searcher.search(query, k);
        StoredFields storedFields = searcher.storedFields();

        for (ScoreDoc scoreDoc : hits.scoreDocs) {
            Document doc = storedFields.document(scoreDoc.doc);
            risultati.add(nomeFile(doc));
        }
        return risultati;
    }
*/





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

    /*public QueryParser getQueryParser() {
        return queryParser;
    }

    public void setQueryParser(QueryParser queryParser) {
        this.queryParser = queryParser;
    }*/

}
