package hw5.homework5;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Score associati alle colonne di una tabella per una query.
 * La chiave della mappa è l'indice della colonna, serializzato come stringa.
 */
public class ScoreTable {
    private String idTable;
    private Map<String, Float> scorePerColumn;

    public ScoreTable(String idTable) {
        this.idTable = idTable;
        this.scorePerColumn = new LinkedHashMap<>();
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
}
