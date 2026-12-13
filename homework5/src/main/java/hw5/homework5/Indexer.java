package hw5.homework5;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;

public class Indexer {

    private Path path; // path della directory degli indici
    private Directory directory; // directory del path di sopra
    private IndexWriter writer; // indexWriter per l'indice (si occupa di tutti i campi)
    private Analyzer analyzer; // analyzer per l'indice

    public Indexer(String directoryIndici, Analyzer analyzer) throws IOException {
        this.path = Paths.get(directoryIndici); // riceve il path dal main
        this.analyzer = analyzer;
        this.directory = FSDirectory.open(path); // apre la directory del path (quindi quella in cui finiranno gli
                                                 // indici)
        IndexWriterConfig config = new IndexWriterConfig(this.analyzer); // devo passargli l'analyzer che voglio usare
        // config.setCodec(new SimpleTextCodec()); //questa riga è per debug, per vedere
        // gli indici in formato leggibile

        // crea l'indice in modalite create anzichè append
        config.setOpenMode(IndexWriterConfig.OpenMode.CREATE);
        this.writer = new IndexWriter(directory, config); // Specifica che l'indice deve essere creato da zero. Se
                                                          // esiste già, il suo contenuto precedente viene sostituito.
    }

    public void index(String datasetDirectoryPath) throws Exception {

        ObjectMapper objectMapper = new ObjectMapper();

        // Legge un oggetto radice completo alla volta, anche se occupa più righe
        try (MappingIterator<JsonNode> oggetti = objectMapper.readerFor(JsonNode.class)
                .readValues(new File(datasetDirectoryPath))) {

            // Finché nel file c'è un altro oggetto radice
            while (oggetti.hasNextValue()) {
                JsonNode jsonNode = oggetti.nextValue();
                Map<Integer, List<String>> mappa = new HashMap<Integer, List<String>>();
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
                    if (cella.path("isHeader").asBoolean() == false) {

                        // faccio una mappa che come chiave ha l'intero indice di colonna e come valore
                        // la lista delle stringhe presenti nelle celle di quella colonna
                        // quindi ogni lista è una colonna (la voglio trattare come un documento lucene)
                        mappa.computeIfAbsent(coordinates_column, k -> new ArrayList<>()).add(cleaned_text);

                        // Stampa di controllo
                        System.out.println("Testo: " + cleaned_text
                                + " | riga: " + coordinates_row
                                + " | colonna: " + coordinates_column);
                    }
                }
                generaIndici(mappa, idTabella);
                System.out.println(mappa + "\n\n");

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

    /**
     * Indicizza la vista/tabella DuckDB 'dataset' indipendentemente dal fatto che
     * provenga dal dataset completo (schema con t.cells) o da quello preprocessato
     * (schema con t.columns).
     */
    public void indexParquet(Connection connection) throws Exception {
        String sql = buildUnifiedDatasetQuery(connection);

        try (Statement stmt = connection.createStatement();
                ResultSet rs = stmt.executeQuery(sql)) {

            String idCorrente = null;
            Map<Integer, List<String>> mappa = new HashMap<>();

            while (rs.next()) {
                String idTabella = rs.getString("idTabella");
                if (idTabella == null) {
                    continue;
                }

                if (idCorrente != null && !idCorrente.equals(idTabella)) {
                    generaIndici(mappa, idCorrente);
                    mappa.clear();
                }

                idCorrente = idTabella;
                int colonna = rs.getInt("colonna");
                String testo = rs.getString("testo");

                if (testo == null || testo.trim().isEmpty()) {
                    continue;
                }

                mappa.computeIfAbsent(colonna, k -> new ArrayList<>()).add(testo);
            }

            if (idCorrente != null) {
                generaIndici(mappa, idCorrente);
            }
        }

        writer.commit();
    }

    private String buildUnifiedDatasetQuery(Connection connection) throws SQLException {
        Map<String, String> colTypes = new HashMap<>();
        try (Statement stmt = connection.createStatement();
                ResultSet rs = stmt.executeQuery("DESCRIBE SELECT * FROM dataset")) {
            while (rs.next()) {
                colTypes.put(rs.getString("column_name"), rs.getString("column_type").toUpperCase());
            }
        }

        String idExpr;
        if (colTypes.containsKey("_id")) {
            if (colTypes.get("_id").startsWith("STRUCT")) {
                idExpr = "COALESCE(TRY_CAST(t._id.\"$oid\" AS VARCHAR), CAST(t._id AS VARCHAR))";
            } else {
                idExpr = "CAST(t._id AS VARCHAR)";
            }
        } else if (colTypes.containsKey("id")) {
            idExpr = "CAST(t.id AS VARCHAR)";
        } else {
            throw new IllegalStateException("Nessuna colonna '_id' o 'id' trovata nella vista 'dataset'");
        }

        if (colTypes.containsKey("columns")) {
            return String.format(
                    "SELECT %s AS idTabella, col.col_idx AS colonna, tok AS testo " +
                            "FROM dataset AS t, UNNEST(t.columns) AS u(col), UNNEST(col.tokens) AS v(tok) " +
                            "WHERE tok IS NOT NULL AND trim(tok) <> '' " +
                            "ORDER BY idTabella, colonna",
                    idExpr);
        }

        if (colTypes.containsKey("cells")) {
            return String.format(
                    "SELECT %s AS idTabella, CAST(c.Coordinates.\"column\" AS INTEGER) AS colonna, c.cleanedText AS testo "
                            +
                            "FROM dataset AS t, UNNEST(t.cells) AS u(c) " +
                            "WHERE COALESCE(c.isHeader, false) = false " +
                            "  AND c.cleanedText IS NOT NULL AND trim(c.cleanedText) <> '' " +
                            "ORDER BY idTabella, colonna",
                    idExpr);
        }

        throw new IllegalStateException("Schema non riconosciuto per 'dataset': attese colonne 'cells' o 'columns'");
    }

}
