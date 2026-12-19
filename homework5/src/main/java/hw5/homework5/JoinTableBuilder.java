
package hw5.homework5;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import hw5.homework5.search_engine.QueryInterrogator;
import hw5.homework5.search_engine.QueryInterrogator.JoinableColumn;

public class JoinTableBuilder {

    private static final int BATCH_SIZE = 1000;

    private static class RawTable {
        Map<Integer, Integer> rigaHeader = new HashMap<>();
        Map<Integer, String> headers = new TreeMap<>();
        TreeMap<Integer, Map<Integer, String>> rows = new TreeMap<>();
        Set<Integer> colonne = new TreeSet<>();
    }

    private final Connection connection;

    public JoinTableBuilder(Connection connection) {
        this.connection = connection;
    }

    // ============================================================
    // EXPORT SINGOLO
    // ============================================================

    public List<Path> export(
            List<JoinableColumn> candidati,
            Map<String, String> queryKeys,
            Path outDir
    ) throws SQLException, IOException {

        Files.createDirectories(outDir);

        if (candidati.isEmpty()) return new ArrayList<>();

        Set<String> ids = new HashSet<>();

        for (JoinableColumn c : candidati) {
            ids.add(c.tableId());
        }

        Map<String, RawTable> tabelle = caricaTabelle(ids);

        List<Path> files = new ArrayList<>();

        for (JoinableColumn c : candidati) {
            RawTable t = tabelle.get(c.tableId());

            if (t != null) {
                files.add(scriviJoin(c, t, queryKeys, outDir));
            }
        }

        return files;
    }

    // ============================================================
    // CARICAMENTO TABELLE
    // ============================================================

    private Map<String, RawTable> caricaTabelle(Set<String> ids)
            throws SQLException {

        Map<String, RawTable> out = new HashMap<>();

        if (ids.isEmpty()) return out;

        String placeholders = String.join(
                ",",
                Collections.nCopies(ids.size(), "?")
        );

        String sql = """
            SELECT t._id."$oid" AS idTabella,
                   c.cleanedText AS testo,
                   c.isHeader AS isHeader,
                   c.Coordinates."row" AS riga,
                   c.Coordinates."column" AS colonna
            FROM dataset AS t, UNNEST(t.cells) AS u(c)
            WHERE t._id."$oid" IN (%s)
            """.formatted(placeholders);

        try (PreparedStatement ps = connection.prepareStatement(sql)) {

            int i = 1;

            for (String id : ids) {
                ps.setString(i++, id);
            }

            try (ResultSet rs = ps.executeQuery()) {

                while (rs.next()) {

                    String idTabella = rs.getString("idTabella");

                    RawTable t = out.computeIfAbsent(
                            idTabella,
                            k -> new RawTable()
                    );

                    String testo = rs.getString("testo");

                    if (testo == null) testo = "";

                    int riga = rs.getInt("riga");
                    int col = rs.getInt("colonna");

                    t.colonne.add(col);

                    if (rs.getBoolean("isHeader")) {

                        Integer rPrec = t.rigaHeader.get(col);

                        if (rPrec == null || riga < rPrec) {
                            t.headers.put(col, testo);
                            t.rigaHeader.put(col, riga);
                        }

                    } else {

                        t.rows.computeIfAbsent(
                                riga,
                                k -> new TreeMap<>()
                        ).put(col, testo);

                    }
                }
            }
        }

        return out;
    }

    // ============================================================
    // SCRITTURA JOIN SINGOLA
    // ============================================================

    private Path scriviJoin(
            JoinableColumn c,
            RawTable t,
            Map<String, String> queryKeys,
            Path outDir
    ) throws IOException {

        Path file = outDir.resolve(
                "join_" + c.tableId() + "_col" + c.column() + ".csv"
        );

        try (BufferedWriter w = Files.newBufferedWriter(
                file,
                StandardCharsets.UTF_8
        )) {

            List<String> head = new ArrayList<>();

            head.add("query_value");

            for (int col : t.colonne) {

                String h = t.headers.get(col);

                if (h == null || h.isBlank()) {
                    h = "col_" + col;
                }

                head.add(
                        col == c.column()
                                ? h + " (join)"
                                : h
                );
            }

            scriviRiga(w, head);

            for (Map<Integer, String> riga : t.rows.values()) {

                String chiave = riga.get(c.column());

                if (chiave == null) continue;

                String originale = queryKeys.get(
                        QueryInterrogator.normalizzaTesto(chiave)
                );

                if (originale == null) continue;

                List<String> out = new ArrayList<>(
                        t.colonne.size() + 1
                );

                out.add(originale);

                for (int col : t.colonne) {
                    out.add(riga.getOrDefault(col, ""));
                }

                scriviRiga(w, out);
            }
        }

        return file;
    }

    // ============================================================
    // SCRITTURA CSV
    // ============================================================

    private static void scriviRiga(
            BufferedWriter w,
            List<String> celle
    ) throws IOException {

        StringBuilder sb = new StringBuilder();

        for (int i = 0; i < celle.size(); i++) {

            if (i > 0) sb.append(',');

            sb.append(
                    QueryInterrogator.csvEscape(celle.get(i))
            );
        }

        w.write(sb.toString());
        w.newLine();
    }

    // ============================================================
    // EXPORT UNICA
    // ============================================================

    public enum Corrispondenze {
        PRIMA,
        TUTTE
    }

    private record Parte(
            String etichetta,
            RawTable t,
            List<Integer> cols,
            Map<String, List<Map<Integer, String>>> indice
    ) {}

    /** Normalizza le chiavi di join senza alterarne il prefisso booleano. */
    public static Map<String, String> normalizzaChiaviJoin(Map<String, String> keys) {
        Map<String, String> normalized = new LinkedHashMap<>();
        if (keys == null) return normalized;

        Set<String> excluded = new HashSet<>();
        for (Map.Entry<String, String> entry : keys.entrySet()) {
            String rawKey = entry.getKey() == null ? "" : entry.getKey().trim();
            if (rawKey.startsWith("-")) {
                String normalizedKey =
                        QueryInterrogator.normalizzaTesto(rawKey.substring(1));
                if (!normalizedKey.isEmpty()) excluded.add(normalizedKey);
            }
        }

        for (Map.Entry<String, String> entry : keys.entrySet()) {
            String key = entry.getKey();
            if (key == null) continue;

            String rawKey = key.trim();
            if (rawKey.startsWith("+") || rawKey.startsWith("-")) {
                rawKey = rawKey.substring(1);
            }

            String normalizedKey = QueryInterrogator.normalizzaTesto(rawKey);
            if (normalizedKey.isEmpty()) continue;
            if (excluded.contains(normalizedKey)) continue;

            String value = entry.getValue();
            if (value == null || value.isBlank()) continue;
            normalized.put(normalizedKey,
                    value.trim().replaceAll("\\s+", " "));
        }
        return normalized;
    }

    public Path exportUnica(
            List<JoinableColumn> candidati,
            Map<String, String> queryKeys,
            Path file,
            double minContainment,
            Corrispondenze policy,
            boolean scartaSenzaMatch
    ) throws SQLException, IOException {

        List<JoinableColumn> scelti = candidati.stream()
                .filter(c -> c.containment() >= minContainment)
                .toList();

        if (scelti.isEmpty()) return null;

        Set<String> ids = new HashSet<>();

        for (JoinableColumn c : scelti) {
            ids.add(c.tableId());
        }

        Map<String, RawTable> tabelle = caricaTabelle(ids);

        // 1. Costruzione degli indici

        List<Parte> parti = new ArrayList<>();

        int n = 1;

        for (JoinableColumn c : scelti) {

            RawTable t = tabelle.get(c.tableId());

            if (t == null) continue;

            Map<String, List<Map<Integer, String>>> indice =
                    new HashMap<>();

            for (Map<Integer, String> riga : t.rows.values()) {

                String v = riga.get(c.column());

                if (v == null) continue;

                indice.computeIfAbsent(
                        QueryInterrogator.normalizzaTesto(v),
                        k -> new ArrayList<>()
                ).add(riga);
            }

            List<Integer> cols = t.colonne.stream()
                    .filter(x -> x != c.column())
                    .toList();

            String et = "T" + n++;

            System.out.printf(
                    "%s = tabella %s, colonna di join %d (overlap %d)%n",
                    et,
                    c.tableId(),
                    c.column(),
                    c.overlap()
            );

            parti.add(new Parte(et, t, cols, indice));
        }

        Path parent = file.toAbsolutePath().getParent();

        if (parent != null) {
            Files.createDirectories(parent);
        }

        try (BufferedWriter w = Files.newBufferedWriter(
                file,
                StandardCharsets.UTF_8
        )) {

            // 2. Intestazione

            List<String> head = new ArrayList<>();

            head.add("chiave");

            for (Parte p : parti) {

                for (int col : p.cols()) {

                    String h = p.t().headers.get(col);

                    if (h == null || h.isBlank()) {
                        h = "col_" + col;
                    }

                    head.add(p.etichetta() + "." + h);
                }
            }

            scriviRiga(w, head);

            // 3. Generazione progressiva delle righe

            for (Map.Entry<String, String> e : queryKeys.entrySet()) {

                List<List<Map<Integer, String>>> matches =
                        new ArrayList<>(parti.size());

                boolean trovato = false;

                for (Parte p : parti) {

                    List<Map<Integer, String>> match =
                            p.indice().getOrDefault(
                                    e.getKey(),
                                    Collections.emptyList()
                            );

                    if (policy == Corrispondenze.PRIMA
                            && match.size() > 1) {

                        match = match.subList(0, 1);
                    }

                    if (!match.isEmpty()) {
                        trovato = true;
                    }

                    matches.add(match);
                }

                if (!trovato && scartaSenzaMatch) {
                    continue;
                }

                List<String> riga = new ArrayList<>();

                riga.add(e.getValue());

                scriviCombinazioni(
                        w,
                        parti,
                        matches,
                        0,
                        riga
                );
            }
        }

        return file;
    }

    // ============================================================
    // GENERAZIONE RICORSIVA DELLE COMBINAZIONI
    // ============================================================

    private void scriviCombinazioni(
            BufferedWriter w,
            List<Parte> parti,
            List<List<Map<Integer, String>>> matches,
            int indice,
            List<String> riga
    ) throws IOException {

        // Tutte le candidate sono state elaborate

        if (indice == parti.size()) {
            scriviRiga(w, riga);
            return;
        }

        Parte p = parti.get(indice);

        List<Map<Integer, String>> match = matches.get(indice);

        int dimensione = riga.size();

        // Nessuna corrispondenza: left join

        if (match.isEmpty()) {

            for (int i = 0; i < p.cols().size(); i++) {
                riga.add("");
            }

            scriviCombinazioni(
                    w,
                    parti,
                    matches,
                    indice + 1,
                    riga
            );

            riga.subList(
                    dimensione,
                    riga.size()
            ).clear();

            return;
        }

        // Una o più corrispondenze

        for (Map<Integer, String> m : match) {

            for (int col : p.cols()) {
                riga.add(m.getOrDefault(col, ""));
            }

            scriviCombinazioni(
                    w,
                    parti,
                    matches,
                    indice + 1,
                    riga
            );

            // Ripristina la riga senza creare copie

            riga.subList(
                    dimensione,
                    riga.size()
            ).clear();
        }
    }

    // ============================================================
    // GESTIONE VALORI NULL
    // ============================================================

    private static void setNullable(
            PreparedStatement ps,
            int idx,
            String v
    ) throws SQLException {

        if (v == null) {
            ps.setNull(idx, Types.VARCHAR);
        } else {
            ps.setString(idx, v);
        }
    }

    // ============================================================
    // EXPORT JOIN COMPLETO
    // ============================================================

    
public Path exportJoinCompleto(
        List<JoinableColumn> candidati,
        Map<String, String> queryKeys,
        int nCandidati,
        boolean leftJoin,
        Path file
) throws SQLException, IOException {

    List<JoinableColumn> scelti = candidati.stream()
            .limit(nCandidati)
            .toList();

    if (scelti.isEmpty()) return null;

    Set<String> ids = new HashSet<>();

    for (JoinableColumn c : scelti) {
        ids.add(c.tableId());
    }

    Map<String, RawTable> tabelle = caricaTabelle(ids);

    // ============================================================
    // 1. Raggruppamento dei candidati per tableId
    // ============================================================

    Map<String, String> nomiTemporanei = new HashMap<>();

    Map<String, Set<Integer>> colonneJoin = new HashMap<>();

    List<JoinableColumn> validi = new ArrayList<>();

    int numeroTabelle = 0;

    for (JoinableColumn c : scelti) {

        if (!tabelle.containsKey(c.tableId())) {
            continue;
        }

        validi.add(c);

        colonneJoin.computeIfAbsent(
                c.tableId(),
                k -> new TreeSet<>()
        ).add(c.column());

        if (!nomiTemporanei.containsKey(c.tableId())) {

            numeroTabelle++;

            nomiTemporanei.put(
                    c.tableId(),
                    "data_" + numeroTabelle
            );
        }
    }

    if (validi.isEmpty()) return null;

    List<String> temporanee = new ArrayList<>();

    Path parent = file.toAbsolutePath().getParent();

    if (parent != null) {
        Files.createDirectories(parent);
    }

    try (Statement st = connection.createStatement()) {

        // ========================================================
        // 2. Creazione e caricamento di UNA tabella per tableId
        // ========================================================

        for (Map.Entry<String, String> entry :
                nomiTemporanei.entrySet()) {

            String tableId = entry.getKey();
            String nome = entry.getValue();

            RawTable t = tabelle.get(tableId);

            List<Integer> cols = new ArrayList<>(t.colonne);

            List<Integer> joinCols = new ArrayList<>(
                    colonneJoin.get(tableId)
            );

            // Creazione struttura tabella

            StringBuilder ddl = new StringBuilder(
                    "CREATE OR REPLACE TEMP TABLE "
                            + nome + " ("
            );

            boolean first = true;

            for (int col : cols) {

                if (!first) ddl.append(", ");

                ddl.append("c").append(col).append(" VARCHAR");

                first = false;
            }

            // Colonne normalizzate per il join

            for (int col : joinCols) {

                ddl.append(", k")
                        .append(col)
                        .append(" VARCHAR");
            }

            ddl.append(")");

            st.execute(ddl.toString());

            temporanee.add(nome);

            // Preparazione inserimento

            int parametri = cols.size() + joinCols.size();

            String ins = "INSERT INTO " + nome
                    + " VALUES ("
                    + String.join(
                            ", ",
                            Collections.nCopies(parametri, "?")
                    )
                    + ")";

            try (PreparedStatement ps =
                         connection.prepareStatement(ins)) {

                int count = 0;

                for (Map<Integer, String> riga :
                        t.rows.values()) {

                    int k = 1;

                    // Inserimento colonne originali

                    for (int col : cols) {

                        setNullable(
                                ps,
                                k++,
                                riga.get(col)
                        );
                    }

                    // Inserimento chiavi normalizzate

                    for (int col : joinCols) {

                        String valore = riga.get(col);

                        setNullable(
                                ps,
                                k++,
                                valore == null
                                        ? null
                                        : QueryInterrogator.normalizzaTesto(valore)
                        );
                    }

                    ps.addBatch();

                    if (++count % BATCH_SIZE == 0) {
                        ps.executeBatch();
                    }
                }

                if (count % BATCH_SIZE != 0) {
                    ps.executeBatch();
                }
            }

            System.out.printf(
                    "Tabella %s caricata una sola volta: %s "
                            + "(%d colonne, %d colonne join)%n",
                    nome,
                    tableId,
                    cols.size(),
                    joinCols.size()
            );
        }

        // ========================================================
        // 3. Costruzione SELECT e JOIN con alias
        // ========================================================

        StringBuilder select = new StringBuilder(
                "SELECT q.query_value AS \"query_value\""
        );

        StringBuilder from = new StringBuilder(" FROM q");

        // Creazione tabella query

        st.execute(
                "CREATE OR REPLACE TEMP TABLE q "
                        + "(chiave VARCHAR, query_value VARCHAR)"
        );

        temporanee.add("q");

        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO q VALUES (?, ?)"
        )) {

            int count = 0;

            for (Map.Entry<String, String> e :
                    queryKeys.entrySet()) {

                ps.setString(1, e.getKey());
                ps.setString(2, e.getValue());

                ps.addBatch();

                if (++count % BATCH_SIZE == 0) {
                    ps.executeBatch();
                }
            }

            if (count % BATCH_SIZE != 0) {
                ps.executeBatch();
            }
        }

        // Un alias distinto per ogni candidato

        int n = 1;

        for (JoinableColumn c : validi) {

            RawTable t = tabelle.get(c.tableId());

            String tabella = nomiTemporanei.get(c.tableId());

            String alias = "j" + n;

            List<Integer> cols = new ArrayList<>(t.colonne);

            // Colonne in output

            for (int col : cols) {

                String h = t.headers.get(col);

                if (h == null || h.isBlank()) {
                    h = "col_" + col;
                }

                if (col == c.column()) {
                    h += " (join)";
                }

                String aliasColonna = ("T" + n + "." + h)
                        .replace("\"", "\"\"");

                select.append(", ")
                        .append(alias)
                        .append(".c")
                        .append(col)
                        .append(" AS \"")
                        .append(aliasColonna)
                        .append("\"");
            }

            // Join sulla colonna normalizzata

            from.append(
                    leftJoin ? " LEFT JOIN " : " JOIN "
            )
            .append(tabella)
            .append(" AS ")
            .append(alias)
            .append(" ON ")
            .append(alias)
            .append(".k")
            .append(c.column())
            .append(" = q.chiave");

            System.out.printf(
                    "T%d = tabella %s, colonna join %d "
                            + "(overlap %d, alias %s)%n",
                    n,
                    c.tableId(),
                    c.column(),
                    c.overlap(),
                    alias
            );

            n++;
        }

        // ========================================================
        // 4. Esportazione CSV
        // ========================================================

        String sql = select + "" + from
                + " ORDER BY q.query_value";

        String out = file.toAbsolutePath()
                .toString()
                .replace("\\", "/")
                .replace("'", "''");

        st.execute(
                "COPY (" + sql + ") TO '" + out
                        + "' (HEADER, DELIMITER ',')"
        );

        return file;

    } finally {

        // ========================================================
        // 5. Eliminazione tabelle temporanee
        // ========================================================

        try (Statement st = connection.createStatement()) {

            for (String nome : temporanee) {
                st.execute("DROP TABLE IF EXISTS " + nome);
            }
        }
    }
}

}
