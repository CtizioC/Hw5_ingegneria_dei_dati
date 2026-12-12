package hw5.homework5;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Score associati alle colonne di una tabella per una query.
 * La chiave della mappa è l'indice della colonna, serializzato come stringa.
 */
public class ScoreTable {
    private String idTable;
    private Map<String, Float> scorePerColumn;
    private List<ColumnInfo> columns;

    public static class ColumnInfo {
        private final int index;
        private final float score;
        private final List<String> values;

        public ColumnInfo(int index, float score, List<String> values) {
            this.index = index;
            this.score = score;
            this.values = values == null
                    ? List.of()
                    : Collections.unmodifiableList(new ArrayList<>(values));
        }

        public int getIndex() {
            return index;
        }

        public float getScore() {
            return score;
        }

        public List<String> getValues() {
            return values;
        }
    }

    public ScoreTable(String idTable) {
        this.idTable = idTable;
        this.scorePerColumn = new LinkedHashMap<>();
        this.columns = new ArrayList<>();
    }

    public String getIdTable() {
        return idTable;
    }

    public void setIdTable(String idTable) {
        this.idTable = idTable;
    }

    public Map<String, Float> getScorePerColumn() {
        return scorePerColumn;
    }

    public void setScorePerColumn(Map<String, Float> scorePerColumn) {
        this.scorePerColumn = scorePerColumn == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(scorePerColumn);
    }

    public List<ColumnInfo> getColumns() {
        return Collections.unmodifiableList(columns);
    }

    public void addColumn(int index, float score, List<String> values) {
        scorePerColumn.put(Integer.toString(index), score);
        columns.add(new ColumnInfo(index, score, values));
    }

    public void merge(ScoreTable other) {
        if (other == null) return;
        for (ColumnInfo column : other.getColumns()) {
            addColumn(column.getIndex(), column.getScore(), column.getValues());
        }
    }
}
