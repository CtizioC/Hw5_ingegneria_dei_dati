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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import hw5.homework5.QueryInterrogator.JoinableColumn;

public class JoinTableBuilder {

    private static class RawTable {
        Map<Integer, Integer> rigaHeader = new HashMap<>();
        Map<Integer, String> headers = new TreeMap<>();            // colonna -> intestazione
        TreeMap<Integer, Map<Integer, String>> rows = new TreeMap<>(); // riga -> (colonna -> testo)
        Set<Integer> colonne = new TreeSet<>();
    }

    private final Connection connection;

    public JoinTableBuilder(Connection connection) {
        this.connection = connection;
    }

    /** Crea un CSV per ogni colonna joinabile. Restituisce i file scritti. */
    public List<Path> export(List<JoinableColumn> candidati,
                             Map<String, String> queryKeys,
                             Path outDir) throws SQLException, IOException {
        Files.createDirectories(outDir);

        Set<String> ids = new HashSet<>();
        for (JoinableColumn c : candidati) ids.add(c.tableId());
        Map<String, RawTable> tabelle = caricaTabelle(ids);

        List<Path> files = new ArrayList<>();
        for (JoinableColumn c : candidati) {
            RawTable t = tabelle.get(c.tableId());
            if (t != null) files.add(scriviJoin(c, t, queryKeys, outDir));
        }
        return files;
    }

    private Map<String, RawTable> caricaTabelle(Set<String> ids) throws SQLException {
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        String sql = """
            SELECT t._id."$oid" AS idTabella,
                   c.cleanedText AS testo,
                   c.isHeader AS isHeader,
                   c.Coordinates."row" AS riga,
                   c.Coordinates."column" AS colonna
            FROM dataset AS t, UNNEST(t.cells) AS u(c)
            WHERE t._id."$oid" IN (%s)
            """.formatted(placeholders);

        Map<String, RawTable> out = new HashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            int i = 1;
            for (String id : ids) ps.setString(i++, id);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    RawTable t = out.computeIfAbsent(rs.getString("idTabella"), k -> new RawTable());
                    String testo = rs.getString("testo");
                    if (testo == null) testo = "";
                    int riga = rs.getInt("riga");
                    int col = rs.getInt("colonna");
                    t.colonne.add(col);

t.colonne.add(col);

if (rs.getBoolean("isHeader")) {
    Integer rPrec = t.rigaHeader.get(col);
    if (rPrec == null || riga < rPrec) {
        t.headers.put(col, testo);
        t.rigaHeader.put(col, riga);
    }
} else {
    t.rows.computeIfAbsent(riga, k -> new TreeMap<>()).put(col, testo);
}
                }
            }
        }
        return out;
    }

    private Path scriviJoin(JoinableColumn c, RawTable t,
                            Map<String, String> queryKeys, Path outDir) throws IOException {
        Path file = outDir.resolve("join_" + c.tableId() + "_col" + c.column() + ".csv");

        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            // intestazione: valore della query + tutte le colonne della tabella candidata
            List<String> head = new ArrayList<>();
            head.add("query_value");
            for (int col : t.colonne) {
                String h = t.headers.get(col);
                if (h == null || h.isBlank()) h = "col_" + col;
                head.add(col == c.column() ? h + " (join)" : h);
            }
            scriviRiga(w, head);

            // una riga di output per ogni riga della candidata la cui cella di join sta in Q
            for (Map<Integer, String> riga : t.rows.values()) {
                String chiave = riga.get(c.column());
                if (chiave == null) continue;
                String originale = queryKeys.get(chiave.toLowerCase(Locale.ROOT));
                if (originale == null) continue;

                List<String> out = new ArrayList<>();
                out.add(originale);
                for (int col : t.colonne) out.add(riga.getOrDefault(col, ""));
                scriviRiga(w, out);
            }
        }
        return file;
    }

    private static void scriviRiga(BufferedWriter w, List<String> celle) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < celle.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(QueryInterrogator.csvEscape(celle.get(i)));
        }
        w.write(sb.toString());
        w.newLine();
    }

    public enum Corrispondenze { PRIMA, TUTTE }

private record Parte(String etichetta, RawTable t, List<Integer> cols,
                     Map<String, List<Map<Integer, String>>> indice) {}

/**
 * Tabella unica: una riga per valore della query + gli attributi delle candidate (left join).
 * minContainment: scarta le candidate che coprono troppo poco la query (es. 0.3).
 */
public Path exportUnica(List<JoinableColumn> candidati, Map<String, String> queryKeys,
                        Path file, double minContainment, Corrispondenze policy,
                        boolean scartaSenzaMatch) throws SQLException, IOException {

    List<JoinableColumn> scelti = candidati.stream()
            .filter(c -> c.containment() >= minContainment).toList();
    if (scelti.isEmpty()) return null;

    Set<String> ids = new HashSet<>();
    for (JoinableColumn c : scelti) ids.add(c.tableId());
    Map<String, RawTable> tabelle = caricaTabelle(ids);

    // 1) per ogni candidata: indice chiave -> righe, e colonne da aggiungere (join esclusa)
    List<Parte> parti = new ArrayList<>();
    int n = 1;
    for (JoinableColumn c : scelti) {
        RawTable t = tabelle.get(c.tableId());
        if (t == null) continue;

        Map<String, List<Map<Integer, String>>> indice = new HashMap<>();
        for (Map<Integer, String> riga : t.rows.values()) {
            String v = riga.get(c.column());
            if (v == null) continue;
            indice.computeIfAbsent(v.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(riga);
        }
        List<Integer> cols = t.colonne.stream().filter(x -> x != c.column()).toList();

        String et = "T" + n++;
        System.out.printf("%s = tabella %s, colonna di join %d (overlap %d)%n",
                et, c.tableId(), c.column(), c.overlap());
        parti.add(new Parte(et, t, cols, indice));
    }

    Files.createDirectories(file.toAbsolutePath().getParent());
    try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {

        // 2) intestazione: chiave + colonne di ogni candidata, prefissate da T1, T2, ...
        List<String> head = new ArrayList<>();
        head.add("chiave");
        for (Parte p : parti) {
            for (int col : p.cols()) {
                String h = p.t().headers.get(col);
                if (h == null || h.isBlank()) h = "col_" + col;
                head.add(p.etichetta() + "." + h);
            }
        }
        scriviRiga(w, head);

        // 3) una riga per ogni valore della query (prodotto tra i match delle candidate)
        for (Map.Entry<String, String> e : queryKeys.entrySet()) {
            List<List<String>> righe = new ArrayList<>();
            righe.add(new ArrayList<>(List.of(e.getValue())));
            boolean trovato = false;

            for (Parte p : parti) {
                List<Map<Integer, String>> match = p.indice().getOrDefault(e.getKey(), List.of());
                if (policy == Corrispondenze.PRIMA && match.size() > 1) {
                    match = match.subList(0, 1);
                }
                if (match.isEmpty()) {                       // left join: celle vuote
                    for (List<String> r : righe)
                        for (int i = 0; i < p.cols().size(); i++) r.add("");
                } else {
                    trovato = true;
                    List<List<String>> nuove = new ArrayList<>();
                    for (List<String> r : righe) {
                        for (Map<Integer, String> m : match) {
                            List<String> copia = new ArrayList<>(r);
                            for (int col : p.cols()) copia.add(m.getOrDefault(col, ""));
                            nuove.add(copia);
                        }
                    }
                    righe = nuove;
                }
            }
            if (!trovato && scartaSenzaMatch) continue;
            for (List<String> r : righe) scriviRiga(w, r);
        }
    }
    return file;
}


private static void setNullable(PreparedStatement ps, int idx, String v) throws SQLException {
    if (v == null) ps.setNull(idx, Types.VARCHAR);
    else ps.setString(idx, v);
}

/**
 * Join completo (tutte le colonne) tra i valori della query e le prime nCandidati tabelle migliori.
 * leftJoin=false -> INNER JOIN, true -> tutti i valori della query restano, con celle vuote se senza match.
 */
public Path exportJoinCompleto(List<JoinableColumn> candidati,
                               Map<String, String> queryKeys,
                               int nCandidati, boolean leftJoin,
                               Path file) throws SQLException, IOException {

    List<JoinableColumn> scelti = candidati.stream().limit(nCandidati).toList();
    if (scelti.isEmpty()) return null;

    Set<String> ids = new HashSet<>();
    for (JoinableColumn c : scelti) ids.add(c.tableId());
    Map<String, RawTable> tabelle = caricaTabelle(ids);

    List<String> temporanee = new ArrayList<>();
    Statement st = connection.createStatement();
    try {
        // 1) tabella dei valori della query
        st.execute("CREATE OR REPLACE TEMP TABLE q (chiave VARCHAR, query_value VARCHAR)");
        temporanee.add("q");
        try (PreparedStatement ps = connection.prepareStatement("INSERT INTO q VALUES (?, ?)")) {
            for (Map.Entry<String, String> e : queryKeys.entrySet()) {
                ps.setString(1, e.getKey());
                ps.setString(2, e.getValue());
                ps.addBatch();
            }
            ps.executeBatch();
        }

        StringBuilder select = new StringBuilder("SELECT q.query_value AS \"query_value\"");
        StringBuilder from = new StringBuilder(" FROM q");

        // 2) una tabella temporanea per candidata, con tutte le sue colonne + chiave normalizzata k
        int n = 1;
        for (JoinableColumn c : scelti) {
            RawTable t = tabelle.get(c.tableId());
            if (t == null) continue;

            String nome = "t" + n;
            List<Integer> cols = new ArrayList<>(t.colonne);

            StringBuilder ddl = new StringBuilder("CREATE OR REPLACE TEMP TABLE " + nome + " (");
            for (int col : cols) ddl.append("c").append(col).append(" VARCHAR, ");
            ddl.append("k VARCHAR)");
            st.execute(ddl.toString());
            temporanee.add(nome);

            String ins = "INSERT INTO " + nome + " VALUES (" + "?, ".repeat(cols.size()) + "?)";
            try (PreparedStatement ps = connection.prepareStatement(ins)) {
                for (Map<Integer, String> riga : t.rows.values()) {
                    int k = 1;
                    for (int col : cols) setNullable(ps, k++, riga.get(col));
                    String j = riga.get(c.column());
                    setNullable(ps, k, j == null ? null : j.toLowerCase(Locale.ROOT));
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            // colonne in uscita: tutte, con alias leggibile T<n>.<intestazione>
            for (int col : cols) {
                String h = t.headers.get(col);
                if (h == null || h.isBlank()) h = "col_" + col;
                if (col == c.column()) h += " (join)";
                String alias = ("T" + n + "." + h).replace("\"", "\"\"");
                select.append(", ").append(nome).append(".c").append(col)
                      .append(" AS \"").append(alias).append("\"");
            }
            from.append(leftJoin ? " LEFT JOIN " : " JOIN ")
                .append(nome).append(" ON ").append(nome).append(".k = q.chiave");

            System.out.printf("T%d = tabella %s, colonna di join %d (overlap %d)%n",
                    n, c.tableId(), c.column(), c.overlap());
            n++;
        }

        // 3) join e export CSV direttamente da DuckDB
        Files.createDirectories(file.toAbsolutePath().getParent());
        String sql = select + "" + from + " ORDER BY q.query_value";
        String out = file.toAbsolutePath().toString().replace("\\", "/").replace("'", "''");
        st.execute("COPY (" + sql + ") TO '" + out + "' (HEADER, DELIMITER ',')");
        return file;

    } finally {
        for (String nome : temporanee) st.execute("DROP TABLE IF EXISTS " + nome);
        st.close();
    }
}






}