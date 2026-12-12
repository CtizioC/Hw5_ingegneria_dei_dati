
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
                        chiave.toLowerCase(Locale.ROOT)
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
                        v.toLowerCase(Locale.ROOT),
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

        List<String> temporanee = new ArrayList<>();

        try (Statement st = connection.createStatement()) {

            // 1. Tabella dei valori della query

            st.execute(
                    "CREATE OR REPLACE TEMP TABLE q " +
                    "(chiave VARCHAR, query_value VARCHAR)"
            );

            temporanee.add("q");

            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO q VALUES (?, ?)"
            )) {

                int count = 0;

                for (Map.Entry<String, String> e : queryKeys.entrySet()) {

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

            StringBuilder select = new StringBuilder(
                    "SELECT q.query_value AS \"query_value\""
            );

            StringBuilder from = new StringBuilder(" FROM q");

            // 2. Tabelle temporanee delle candidate

            int n = 1;

            for (JoinableColumn c : scelti) {

                RawTable t = tabelle.get(c.tableId());

                if (t == null) continue;

                String nome = "t" + n;

                List<Integer> cols = new ArrayList<>(t.colonne);

                // Creazione tabella temporanea

                StringBuilder ddl = new StringBuilder(
                        "CREATE OR REPLACE TEMP TABLE "
                                + nome + " ("
                );

                for (int col : cols) {
                    ddl.append("c").append(col).append(" VARCHAR, ");
                }

                ddl.append("k VARCHAR)");

                st.execute(ddl.toString());

                temporanee.add(nome);

                // Inserimento a batch limitato

                String ins = "INSERT INTO " + nome
                        + " VALUES ("
                        + "?, ".repeat(cols.size())
                        + "?)";

                try (PreparedStatement ps =
                             connection.prepareStatement(ins)) {

                    int count = 0;

                    for (Map<Integer, String> riga : t.rows.values()) {

                        int k = 1;

                        for (int col : cols) {
                            setNullable(ps, k++, riga.get(col));
                        }

                        String j = riga.get(c.column());

                        setNullable(
                                ps,
                                k,
                                j == null
                                        ? null
                                        : j.toLowerCase(Locale.ROOT)
                        );

                        ps.addBatch();

                        if (++count % BATCH_SIZE == 0) {
                            ps.executeBatch();
                        }
                    }

                    if (count % BATCH_SIZE != 0) {
                        ps.executeBatch();
                    }
                }

                // Colonne in uscita

                for (int col : cols) {

                    String h = t.headers.get(col);

                    if (h == null || h.isBlank()) {
                        h = "col_" + col;
                    }

                    if (col == c.column()) {
                        h += " (join)";
                    }

                    String alias = ("T" + n + "." + h)
                            .replace("\"", "\"\"");

                    select.append(", ")
                            .append(nome)
                            .append(".c")
                            .append(col)
                            .append(" AS \"")
                            .append(alias)
                            .append("\"");
                }

                from.append(
                        leftJoin ? " LEFT JOIN " : " JOIN "
                )
                .append(nome)
                .append(" ON ")
                .append(nome)
                .append(".k = q.chiave");

                System.out.printf(
                        "T%d = tabella %s, colonna di join %d (overlap %d)%n",
                        n,
                        c.tableId(),
                        c.column(),
                        c.overlap()
                );

                n++;
            }

            // 3. Export CSV direttamente da DuckDB

            Path parent = file.toAbsolutePath().getParent();

            if (parent != null) {
                Files.createDirectories(parent);
            }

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

            // Eliminazione delle tabelle temporanee

            try (Statement st = connection.createStatement()) {

                for (String nome : temporanee) {
                    st.execute("DROP TABLE IF EXISTS " + nome);
                }
            }
        }
    }
}
