package hw5.homework5;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.stream.Stream;

/**
 * Classe di utilità per l'accesso ai file Parquet tramite DuckDB,
 * il campionamento uniforme del dataset e il caricamento delle colonne in memoria.
 */
public final class ParquetSampleLoader {

    /** Percorso relativo del file Parquet contenente il dataset completo grezzo. */
    public static final String FULL_DATASET_PATH = "tables.parquet";

    /** Percorso relativo del file Parquet contenente il dataset filtrato e tokenizzato. */
    public static final String FILTERED_DATASET_PATH = "tables_preprocessed.parquet";

    /** Costruttore privato per impedire l'istanziazione della classe di utilità. */
    private ParquetSampleLoader() {
    }

    /**
     * Pool di interning manuale delle stringhe per ridurre l'occupazione di heap
     * condividendo istanze identiche di ID tabella e valori testuali ripetuti.
     */
    public static final class StringPool extends HashMap<String, String> {
        private static final long serialVersionUID = 1L;

        /**
         * Restituisce l'istanza canonica della stringa se già presente nel pool,
         * altrimenti la inserisce e la restituisce.
         *
         * @param s stringa da deduplicare in memoria
         * @return riferimento unico alla stringa nel pool
         */
        public String deduplicate(String s) {
            String existing = get(s);
            if (existing != null) {
                return existing;
            }
            put(s, s);
            return s;
        }
    }

    /**
     * Rappresenta una colonna estratta da una tabella prima della tokenizzazione Lucene.
     */
    public static final class RawColumnData {
        /** Identificativo sequenziale interno assegnato al documento colonna. */
        public final int docId;
        /** Identificativo univoco della tabella di appartenenza. */
        public final String tableId;
        /** Indice numerico (0-based) della colonna all'interno della tabella. */
        public final int column;
        /** Lista dei valori testuali distinti presenti nelle celle non-header della colonna. */
        public final List<String> distinctRawValues;

        /**
         * Costruisce un descrittore di colonna grezza.
         *
         * @param docId             ID sequenziale del documento
         * @param tableId           ID della tabella sorgente
         * @param column            indice della colonna nella tabella
         * @param distinctRawValues lista dei valori testuali distinti della colonna
         */
        public RawColumnData(int docId, String tableId, int column, List<String> distinctRawValues) {
            this.docId = docId;
            this.tableId = tableId;
            this.column = column;
            this.distinctRawValues = distinctRawValues;
        }
    }

    /**
     * Coppia allineata di colonne caricate dallo stesso sottocampione di tabelle:
     * versione completa grezza e versione preprocessata.
     */
    public static final class SamplePair {
        /** Colonne estratte dal dataset completo. */
        public final List<RawColumnData> fullColumns;
        /** Colonne estratte dal dataset filtrato. */
        public final List<RawColumnData> filtColumns;

        /**
         * Costruisce una coppia di campioni allineati.
         *
         * @param fullColumns lista delle colonne del dataset completo
         * @param filtColumns lista delle colonne del dataset preprocessato
         */
        public SamplePair(List<RawColumnData> fullColumns, List<RawColumnData> filtColumns) {
            this.fullColumns = fullColumns;
            this.filtColumns = filtColumns;
        }
    }

    /**
     * Chiave composita (tableId, column) che identifica univocamente una colonna nel corpus.
     */
    private static final class ColumnKey {
        final String tableId;
        final int column;

        /**
         * @param tableId identificativo della tabella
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

    /** Alias tipizzato per un insieme ordinato di stringhe senza duplicati. */
    private static final class StringSet extends LinkedHashSet<String> {
        private static final long serialVersionUID = 1L;
    }

    /** Alias tipizzato per la mappa che raggruppa i valori distinti per chiave colonna. */
    private static final class ColumnValueMap extends LinkedHashMap<ColumnKey, StringSet> {
        private static final long serialVersionUID = 1L;
    }

    /**
     * Configurazione delle espressioni SQL per estrarre la chiave di join comune
     * tra il Parquet completo e quello preprocessato.
     */
    private static final class SharedKeyConfig {
        /** Espressione SQL per estrarre l'ID dal dataset completo. */
        final String fullExpr;
        /** Espressione SQL per estrarre l'ID dal dataset filtrato. */
        final String filtExpr;
        /** Nome leggibile della colonna scelta come chiave comune. */
        final String description;

        /**
         * @param fullExpr    espressione SQL sull'alias {@code t} per il dataset completo
         * @param filtExpr    espressione SQL sull'alias {@code t} per il dataset filtrato
         * @param description descrizione della chiave selezionata
         */
        SharedKeyConfig(String fullExpr, String filtExpr, String description) {
            this.fullExpr = fullExpr;
            this.filtExpr = filtExpr;
            this.description = description;
        }
    }

    /**
     * Verifica che entrambi i file Parquet (completo e preprocessato) esistano su disco.
     *
     * @return {@code true} se entrambi i file sono presenti, {@code false} altrimenti
     */
    public static boolean datasetsExist() {
        return Files.exists(Paths.get(FULL_DATASET_PATH))
                && Files.exists(Paths.get(FILTERED_DATASET_PATH));
    }

    /**
     * Apre una connessione DuckDB in-memory configurata con limite RAM di 6 GB,
     * 4 thread di esecuzione e disattivazione dell'ordinamento di inserimento.
     *
     * @return connessione JDBC attiva verso DuckDB
     * @throws SQLException in caso di errore nell'inizializzazione di DuckDB
     */
    public static Connection openDuckDbConnection() throws SQLException {
        Connection conn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("SET memory_limit = '6GB'");
            stmt.execute("SET threads = 4");
            stmt.execute("SET preserve_insertion_order = false");
        }
        return conn;
    }

    /**
     * Esegue una singola scansione del dataset completo per campionare in modo casuale
     * uniforme un pool globale di ID tabelle e materializza in tabelle temporanee DuckDB
     * le sole righe selezionate di entrambi i dataset.
     *
     * @param conn            connessione DuckDB attiva
     * @param totalPoolTarget numero totale di tabelle distinte da estrarre nel pool
     * @param shuffleSeed     seed deterministico usato per il reservoir sampling e lo shuffle
     * @return lista mescolata degli ID delle tabelle presenti nel pool
     * @throws SQLException se le query SQL su DuckDB falliscono o non ci sono ID in comune
     */
    public static List<String> initializeMasterPool(
            Connection conn, int totalPoolTarget, long shuffleSeed) throws SQLException {

        SharedKeyConfig sharedKey = resolveSharedKey(conn, FULL_DATASET_PATH, FILTERED_DATASET_PATH);
        System.out.println("[DuckDB] Chiave di join selezionata: " + sharedKey.description);
        System.out.println("[DuckDB] Campionamento uniforme di " + totalPoolTarget + " tabelle...");
        System.out.flush();

        long t0 = System.currentTimeMillis();
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(String.format(
                    "CREATE OR REPLACE TEMP TABLE master_pool_ids AS " +
                    "SELECT DISTINCT resolved_id FROM (" +
                    "  SELECT %s AS resolved_id FROM read_parquet('%s') t " +
                    "  WHERE %s IS NOT NULL " +
                    "  USING SAMPLE %d ROWS (reservoir, %d)" +
                    ") LIMIT %d",
                    sharedKey.fullExpr, escapeSql(FULL_DATASET_PATH),
                    sharedKey.fullExpr, totalPoolTarget + 5000, shuffleSeed, totalPoolTarget));

            stmt.execute(String.format(
                    "CREATE OR REPLACE TEMP TABLE master_full_tables AS " +
                    "SELECT %s AS id, t.cells FROM read_parquet('%s') t " +
                    "SEMI JOIN master_pool_ids s ON %s = s.resolved_id",
                    sharedKey.fullExpr, escapeSql(FULL_DATASET_PATH), sharedKey.fullExpr));

            stmt.execute(String.format(
                    "CREATE OR REPLACE TEMP TABLE master_filt_tables AS " +
                    "SELECT %s AS id, t.columns FROM read_parquet('%s') t " +
                    "SEMI JOIN master_pool_ids s ON %s = s.resolved_id",
                    sharedKey.filtExpr, escapeSql(FILTERED_DATASET_PATH), sharedKey.filtExpr));

            stmt.execute("CREATE OR REPLACE TEMP TABLE active_sample_ids (resolved_id VARCHAR)");
        }

        List<String> allPoolIds = new ArrayList<>(totalPoolTarget);
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT DISTINCT id FROM master_full_tables")) {
            while (rs.next()) {
                String id = rs.getString(1);
                if (id != null) {
                    allPoolIds.add(id);
                }
            }
        }
        Collections.shuffle(allPoolIds, new Random(shuffleSeed));

        long filtCount = querySingleLong(conn, "SELECT count(*) FROM master_filt_tables");
        System.out.println(String.format(Locale.US,
                "[DuckDB] Pool pronto in %.1fs: %d tabelle Full, %d tabelle Filt in comune.",
                (System.currentTimeMillis() - t0) / 1000.0, allPoolIds.size(), filtCount));
        System.out.flush();

        if (filtCount == 0) {
            throw new IllegalStateException("Nessun ID in comune tra full e preprocessed nel pool estratto.");
        }
        return allPoolIds;
    }

    /**
     * Filtra dal pool globale le tabelle corrispondenti a uno specifico sottoinsieme di ID,
     * crea le tabelle temporanee {@code sampled_full_tables} e {@code sampled_filt_tables}
     * e carica in memoria le relative colonne.
     *
     * @param conn     connessione DuckDB attiva
     * @param sliceIds lista degli ID tabelle appartenenti al sottocampione corrente
     * @return oggetto {@link SamplePair} contenente le colonne complete e preprocessate
     * @throws SQLException in caso di errore durante il filtraggio o la lettura
     */
    public static SamplePair loadSampleSlice(Connection conn, List<String> sliceIds) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("DELETE FROM active_sample_ids");
        }
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO active_sample_ids VALUES (?)")) {
            for (String id : sliceIds) {
                ps.setString(1, id);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(
                    "CREATE OR REPLACE TEMP TABLE sampled_full_tables AS " +
                    "SELECT t.id, t.cells FROM master_full_tables t " +
                    "SEMI JOIN active_sample_ids s ON t.id = s.resolved_id");
            stmt.execute(
                    "CREATE OR REPLACE TEMP TABLE sampled_filt_tables AS " +
                    "SELECT t.id, t.columns FROM master_filt_tables t " +
                    "SEMI JOIN active_sample_ids s ON t.id = s.resolved_id");
        }

        StringPool rawPool = new StringPool();
        List<RawColumnData> fullCols = loadFullColumnsFromTable(conn, "sampled_full_tables", rawPool);
        List<RawColumnData> filtCols = loadPreprocessedColumnsFromTable(conn, "sampled_filt_tables", rawPool);
        rawPool.clear();

        return new SamplePair(fullCols, filtCols);
    }

    /**
     * Crea o sostituisce la vista temporanea {@code dataset} attesa da {@link Indexer#indexParquet(Connection)},
     * puntandola al campione filtrato oppure a quello completo.
     *
     * @param conn     connessione DuckDB attiva
     * @param filtered {@code true} per puntare a {@code sampled_filt_tables},
     *                 {@code false} per puntare a {@code sampled_full_tables}
     * @throws SQLException in caso di errore nella creazione della vista
     */
    public static void prepareIndexerView(Connection conn, boolean filtered) throws SQLException {
        String sourceTable = filtered ? "sampled_filt_tables" : "sampled_full_tables";
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE OR REPLACE TEMP VIEW dataset AS SELECT * FROM " + sourceTable);
        }
    }

    /**
     * Elimina la vista {@code dataset} e le tabelle temporanee del sottocampione corrente
     * per liberare memoria in DuckDB tra un'iterazione e l'altra.
     *
     * @param conn connessione DuckDB attiva
     * @throws SQLException in caso di errore durante il drop
     */
    public static void dropSampleTables(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("DROP VIEW IF EXISTS dataset");
            stmt.execute("DROP TABLE IF EXISTS sampled_full_tables");
            stmt.execute("DROP TABLE IF EXISTS sampled_filt_tables");
        }
    }

    /**
     * Estrae le colonne dal formato completo grezzo ({@code cells}), escludendo le celle
     * di intestazione ({@code isHeader = true}) e i valori vuoti.
     *
     * @param conn      connessione DuckDB attiva
     * @param tableName nome della tabella o vista sorgente
     * @param pool      pool di interning delle stringhe per ridurre l'uso di RAM
     * @return lista di {@link RawColumnData} ordinate per inserimento
     * @throws SQLException in caso di errore nella query di unnest
     */
    public static List<RawColumnData> loadFullColumnsFromTable(
            Connection conn, String tableName, StringPool pool) throws SQLException {
        ColumnValueMap grouped = new ColumnValueMap();
        String sql =
                "SELECT t.id AS table_id, " +
                "CAST(c.Coordinates.\"column\" AS INTEGER) AS col_idx, " +
                "c.cleanedText AS val " +
                "FROM " + tableName + " t, UNNEST(t.cells) AS u(c) " +
                "WHERE COALESCE(c.isHeader, false) = false";

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                String tableId = rs.getString("table_id");
                int colIdx = rs.getInt("col_idx");
                String val = rs.getString("val");
                if (tableId == null || val == null || val.trim().isEmpty()) {
                    continue;
                }
                String internedId = pool.deduplicate(tableId);
                String internedVal = pool.deduplicate(val);
                grouped.computeIfAbsent(new ColumnKey(internedId, colIdx), k -> new StringSet())
                       .add(internedVal);
            }
        }

        List<RawColumnData> result = new ArrayList<>(grouped.size());
        int docId = 0;
        for (ColumnKey key : grouped.keySet()) {
            result.add(new RawColumnData(docId++, key.tableId, key.column, new ArrayList<>(grouped.get(key))));
        }
        return result;
    }

    /**
     * Estrae le colonne dal formato preprocessato ({@code columns -> tokens}),
     * ricostruendo l'insieme dei token distinti per ciascuna colonna.
     *
     * @param conn      connessione DuckDB attiva
     * @param tableName nome della tabella o vista sorgente
     * @param pool      pool di interning delle stringhe per ridurre l'uso di RAM
     * @return lista di {@link RawColumnData} estratte dal dataset filtrato
     * @throws SQLException in caso di errore nella query di unnest
     */
    public static List<RawColumnData> loadPreprocessedColumnsFromTable(
            Connection conn, String tableName, StringPool pool) throws SQLException {
        ColumnValueMap grouped = new ColumnValueMap();
        String sql =
                "SELECT t.id AS table_id, " +
                "col.col_idx AS col_idx, " +
                "tok AS val " +
                "FROM " + tableName + " t, UNNEST(t.columns) AS u(col), UNNEST(col.tokens) AS v(tok)";

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                String tableId = rs.getString("table_id");
                int colIdx = rs.getInt("col_idx");
                String val = rs.getString("val");
                if (tableId == null || val == null || val.trim().isEmpty()) {
                    continue;
                }
                String internedId = pool.deduplicate(tableId);
                String internedVal = pool.deduplicate(val);
                grouped.computeIfAbsent(new ColumnKey(internedId, colIdx), k -> new StringSet())
                       .add(internedVal);
            }
        }

        List<RawColumnData> result = new ArrayList<>(grouped.size());
        int docId = 0;
        for (ColumnKey key : grouped.keySet()) {
            result.add(new RawColumnData(docId++, key.tableId, key.column, new ArrayList<>(grouped.get(key))));
        }
        return result;
    }

    /**
     * Ispeziona gli schemi dei due file Parquet e seleziona una colonna ID
     * presente in entrambi ({@code _id} se disponibile su entrambi, altrimenti {@code id}).
     *
     * @param conn     connessione DuckDB attiva
     * @param fullPath percorso del Parquet completo
     * @param filtPath percorso del Parquet filtrato
     * @return configurazione SQL della chiave condivisa
     * @throws SQLException se nessuna colonna identificativa è presente in entrambi i file
     */
    private static SharedKeyConfig resolveSharedKey(
            Connection conn, String fullPath, String filtPath) throws SQLException {
        Map<String, String> fullCols = describeParquet(conn, fullPath);
        Map<String, String> filtCols = describeParquet(conn, filtPath);

        if (fullCols.containsKey("_id") && filtCols.containsKey("_id")) {
            return new SharedKeyConfig(
                    buildColumnExpr("t", "_id", fullCols.get("_id")),
                    buildColumnExpr("t", "_id", filtCols.get("_id")),
                    "_id");
        }
        if (fullCols.containsKey("id") && filtCols.containsKey("id")) {
            return new SharedKeyConfig(
                    buildColumnExpr("t", "id", fullCols.get("id")),
                    buildColumnExpr("t", "id", filtCols.get("id")),
                    "id");
        }
        throw new IllegalStateException(
                "Nessuna chiave comune tra i Parquet. Full=" + fullCols.keySet() + ", Filt=" + filtCols.keySet());
    }

    /**
     * Legge i metadati di schema (nome colonna e tipo SQL) di un file Parquet tramite {@code DESCRIBE}.
     *
     * @param conn        connessione DuckDB attiva
     * @param parquetPath percorso del file Parquet da ispezionare
     * @return mappa {@code nome_colonna -> TIPO_SQL}
     * @throws SQLException in caso di errore nella lettura dei metadati Parquet
     */
    private static Map<String, String> describeParquet(Connection conn, String parquetPath) throws SQLException {
        Map<String, String> cols = new HashMap<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "DESCRIBE SELECT * FROM read_parquet('" + escapeSql(parquetPath) + "')")) {
            while (rs.next()) {
                cols.put(rs.getString("column_name"), rs.getString("column_type").toUpperCase(Locale.ROOT));
            }
        }
        return cols;
    }

    /**
     * Costruisce l'espressione SQL di cast a {@code VARCHAR} per una colonna ID,
     * estraendo il campo {@code $oid} se la colonna è una struttura MongoDB ({@code STRUCT}).
     *
     * @param alias   alias della tabella nella query SQL (es. {@code "t"})
     * @param colName nome della colonna ID
     * @param colType tipo SQL rilevato da {@code DESCRIBE}
     * @return espressione SQL normalizzata come stringa
     */
    private static String buildColumnExpr(String alias, String colName, String colType) {
        String prefix = (alias == null || alias.isEmpty()) ? "" : alias + ".";
        if (colType != null && colType.startsWith("STRUCT")) {
            return "COALESCE(TRY_CAST(" + prefix + colName + ".\"$oid\" AS VARCHAR), CAST(" + prefix + colName + " AS VARCHAR))";
        }
        return "CAST(" + prefix + colName + " AS VARCHAR)";
    }

    /**
     * Esegue una query SQL scalare che restituisce un singolo valore intero {@code long}.
     *
     * @param conn connessione DuckDB attiva
     * @param sql  query SQL da eseguire
     * @return valore della prima colonna della prima riga, oppure {@code 0L} se vuota
     * @throws SQLException in caso di errore SQL
     */
    private static long querySingleLong(Connection conn, String sql) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    /**
     * Elimina ricorsivamente una directory e tutto il suo contenuto su disco.
     *
     * @param root percorso della directory radice da rimuovere
     */
    public static void deleteDirectoryRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder())
                .forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                    }
                });
        } catch (IOException ignored) {
        }
    }

    /**
     * Esegue l'escape degli apici singoli in una stringa destinata a un letterale SQL.
     *
     * @param value stringa grezza
     * @return stringa con apici singoli raddoppiati
     */
    private static String escapeSql(String value) {
        return value.replace("'", "''");
    }
}