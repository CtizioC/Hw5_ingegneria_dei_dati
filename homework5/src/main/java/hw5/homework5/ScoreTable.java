
package hw5.homework5;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ScoreTable {

    private String idTable;
    private String tableName;

    private Map<String, Float> scorePerColumn;
    private List<ColumnInfo> columns;

    private List<String> headers;
    private List<List<String>> matchingRows;

    public ScoreTable(String idTable) {
        this.idTable = idTable;
        this.tableName = "";
        this.scorePerColumn = new HashMap<>();
        this.columns = new ArrayList<>();
        this.headers = new ArrayList<>();
        this.matchingRows = new ArrayList<>();
    }

    // -----------------------------
    // Informazioni generali tabella
    // -----------------------------

    public String getIdTable() {
        return idTable;
    }

    public void setIdTable(String idTable) {
        this.idTable = idTable;
    }

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
    }

    // -----------------------------
    // Punteggi delle colonne
    // -----------------------------

    public Map<String, Float> getScorePerColumn() {
        return scorePerColumn;
    }

    public void setScorePerColumn(Map<String, Float> scorePerColumn) {
        this.scorePerColumn = scorePerColumn == null
                ? new HashMap<>()
                : new HashMap<>(scorePerColumn);
    }

    // -----------------------------
    // Informazioni sulle colonne
    // -----------------------------

    public List<ColumnInfo> getColumns() {
        return columns;
    }

    public void setColumns(List<ColumnInfo> columns) {
        this.columns = columns == null
                ? new ArrayList<>()
                : new ArrayList<>(columns);
    }

    public void addColumn(int index, float score, List<String> values) {

        ColumnInfo column = new ColumnInfo(
                index,
                score,
                values
        );

        columns.add(column);
        scorePerColumn.put(String.valueOf(index), score);
    }

    // -----------------------------
    // Intestazioni e righe corrispondenti
    // -----------------------------

    public List<String> getHeaders() {
        return headers;
    }

    public void setHeaders(List<String> headers) {
        this.headers = headers == null
                ? new ArrayList<>()
                : new ArrayList<>(headers);
    }

    public List<List<String>> getMatchingRows() {
        return matchingRows;
    }

    public void setMatchingRows(List<List<String>> matchingRows) {
        this.matchingRows = matchingRows == null
                ? new ArrayList<>()
                : new ArrayList<>(matchingRows);
    }

    // -----------------------------
    // Unione dei risultati
    // -----------------------------

    public void merge(ScoreTable other) {

        if (other == null) {
            return;
        }

        if (this.tableName == null || this.tableName.isBlank()) {
            this.tableName = other.tableName;
        }

        for (Map.Entry<String, Float> entry :
                other.scorePerColumn.entrySet()) {

            scorePerColumn.merge(
                    entry.getKey(),
                    entry.getValue(),
                    Float::sum
            );
        }

        for (ColumnInfo column : other.columns) {

            ColumnInfo copy = new ColumnInfo(
                    column.getIndex(),
                    column.getScore(),
                    column.getValues()
            );

            copy.setName(column.getName());

            columns.add(copy);
        }

        if (this.headers.isEmpty() && !other.headers.isEmpty()) {
            this.headers = new ArrayList<>(other.headers);
        }

        if (this.matchingRows.isEmpty() && !other.matchingRows.isEmpty()) {
            this.matchingRows = new ArrayList<>(other.matchingRows);
        }
    }

    // -----------------------------
    // Classe interna ColumnInfo
    // -----------------------------

    public static class ColumnInfo {

        private final int index;
        private final float score;
        private final List<String> values;
        private String name;

        public ColumnInfo(int index, float score, List<String> values) {
            this.index = index;
            this.score = score;
            this.values = values == null
                    ? new ArrayList<>()
                    : new ArrayList<>(values);
            this.name = "";
        }

        public int getIndex() {
            return index;
        }

        public float getScore() {
            return score;
        }

        public List<String> getValues() {
            return Collections.unmodifiableList(values);
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }
}
