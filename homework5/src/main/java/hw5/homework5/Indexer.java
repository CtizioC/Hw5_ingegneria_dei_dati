package hw5.homework5;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.core.KeywordAnalyzer;
import org.apache.lucene.analysis.custom.CustomAnalyzer;
import org.apache.lucene.analysis.it.ItalianAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.jsoup.Jsoup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;




public class Indexer {

	private Path path;					//path della directory degli indici
	private Directory directory;		//directory del path di sopra
	private IndexWriter writer;			//indexWriter per l'indice (si occupa di tutti i campi)
	private Analyzer analyzer;			//analyzer per l'indice


	public Indexer(String directoryIndici, Analyzer analyzer) throws IOException {
		this.path = Paths.get(directoryIndici);						//riceve il path dal main
		this.analyzer=//new KeywordAnalyzer(); 		//crea un analyzer (Keyword perchè voglio che non ci sia tokenizzazione)
				 CustomAnalyzer.builder()
			    .withTokenizer("keyword")
			    .addTokenFilter("lowercase")
			    .build();
		this.directory = FSDirectory.open(path);	//apre la directory del path (quindi quella in cui finiranno gli indici)
		IndexWriterConfig config = new IndexWriterConfig(this.analyzer);	//devo passargli l'analyzer che voglio usare
		//config.setCodec(new SimpleTextCodec());		//questa riga è per debug, per vedere gli indici in formato leggibile

		//crea l'indice in modalite create anzichè append
		config.setOpenMode(IndexWriterConfig.OpenMode.CREATE);
		this.writer = new IndexWriter(directory, config); //Specifica che l'indice deve essere creato da zero. Se esiste già, il suo contenuto precedente viene sostituito.
	}


	public void index(String datasetDirectoryPath) throws Exception {

		ObjectMapper objectMapper = new ObjectMapper();

		// Legge un oggetto radice completo alla volta, anche se occupa più righe
		try (MappingIterator<JsonNode> oggetti = objectMapper.readerFor(JsonNode.class).readValues(new File(datasetDirectoryPath))) {

			// Finché nel file c'è un altro oggetto radice
			while (oggetti.hasNextValue()) {
				JsonNode jsonNode = oggetti.nextValue();
				Map<Integer,List<String>> mappa = new HashMap<Integer, List<String>>();
				String idTabella = jsonNode.path("_id").asText();

				// Scorriamo la lista di oggetti contenuti in "cells"
				for (JsonNode cella : jsonNode.path("cells")) {

					// Testo della cella (stringa vuota se il campo manca)
					String cleaned_text = cella.path("cleanedText").asText("");

					// "Coordinates" è un oggetto che contiene "row" e "column"
					JsonNode coordinates = cella.path("Coordinates");

					// -1 indica che la coordinata non è stata trovata
					int coordinates_row = coordinates.path("row").asInt(-1);
					int coordinates_column = coordinates.path("column").asInt(-1);
					if(cella.path("isHeader").asBoolean()==false) {

						//faccio una mappa che come chiave ha l'intero indice di colonna e come valore la lista delle stringhe presenti nelle celle di quella colonna
						//quindi ogni lista è una colonna (la voglio trattare come un documento lucene)
						mappa.computeIfAbsent(coordinates_column, k -> new ArrayList<>()).add(cleaned_text);

						// Stampa di controllo
						System.out.println("Testo: " + cleaned_text
								+ " | riga: " + coordinates_row
								+ " | colonna: " + coordinates_column);
					}
				}
				generaIndici(mappa,idTabella);
				System.out.println(mappa+"\n\n");

			}
		} catch (IOException e) {
			// File non trovato, errore di lettura o JSON non valido
			System.err.println("Errore durante la lettura del file: " + e.getMessage());
		}

	}


	private void generaIndici(Map<Integer, List<String>> mappa, String idTabella) throws IOException {
    for (Integer i : mappa.keySet()) {
        List<String> lista = mappa.get(i);
        Document d = new Document();
        d.add(new StringField("id", idTabella, Field.Store.YES));
        d.add(new StoredField("colonna", i));
        for (String s : lista) {
            d.add(new TextField("contenuto", s, Field.Store.YES));
        }
        writer.addDocument(d);
    }
}
public void close() throws IOException {
    writer.close();
    directory.close();
}



public void indexParquet(Connection connection) throws Exception {

    String sql = """
        SELECT
            t._id."$oid" AS idTabella,
            c.cleanedText,
            c.isHeader,
            c.Coordinates."column" AS colonna
        FROM dataset AS t,
        UNNEST(t.cells) AS u(c)
        ORDER BY idTabella, colonna
        """;

    try (Statement stmt = connection.createStatement();
	ResultSet rs = stmt.executeQuery(sql)) {

        String idCorrente = null;

        Map<Integer, List<String>> mappa = new HashMap<>();

        while (rs.next()) {

            String idTabella = rs.getString("idTabella");

            if (idCorrente != null &&
                !idCorrente.equals(idTabella)) {

                generaIndici(mappa, idCorrente);
                mappa.clear();
            }

            idCorrente = idTabella;

            boolean isHeader = rs.getBoolean("isHeader");

            if (isHeader) {
                continue;
            }

            int colonna = rs.getInt("colonna");

            String testo = rs.getString("cleanedText");

            if (testo == null) {
                testo = "";
            }

            mappa.computeIfAbsent(
                colonna,
                k -> new ArrayList<>()
            ).add(testo);
        }

        // Ultima tabella
        if (idCorrente != null) {
            generaIndici(mappa, idCorrente);
        }
    }

    writer.commit();
}







}
