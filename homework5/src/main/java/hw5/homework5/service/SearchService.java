package hw5.homework5.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import hw5.homework5.DatabaseManager;
import hw5.homework5.JoinTableBuilder;
import hw5.homework5.ScoreTable;
import hw5.homework5.search_engine.QueryInterrogator;
import hw5.homework5.search_engine.QueryInterrogator.JoinableColumn;

@Service
public class SearchService {

	private final QueryInterrogator interrogator;
	private final DatabaseManager databaseManager;

	public SearchService(QueryInterrogator interrogator, DatabaseManager databaseManager) throws Exception {
		this.interrogator = interrogator;
		this.databaseManager = databaseManager;
		// this.indexer = new Indexer("demo/indexes");
		// indexer.indexNDJSON("demo/itwikinews_namespace_0_0.ndjson");
	}

	/*
	 * public Articolo findById(String id) throws Exception {
	 * return indexer.findById("demo/itwikinews_namespace_0_0.ndjson" + id);
	 * }
	 */
/* 
	public List<ScoreTable> search(String query) throws Exception {
		
		if (query == null || query.isBlank()) {
			return List.of();
		}

		Map<String, List<ScoreTable>> groupedResults = interrogator.interrogate(query.trim());
		Map<String, ScoreTable> byTable = new LinkedHashMap<>();
		for (List<ScoreTable> tables : groupedResults.values()) {
			if (tables != null) {
				for (ScoreTable table : tables) {
					byTable.computeIfAbsent(table.getIdTable(), ScoreTable::new).merge(table);
				}
			}
		}
		return new ArrayList<>(byTable.values());
	}
*/
public List<ScoreTable> loadDetails(
        List<ScoreTable> results,
        String query
) throws Exception {

    List<String> values = interrogator.parseQueryValues(query);

    Map<String, String> normalized = interrogator.normalizza(values);

    List<String> queryValues = normalized.entrySet()
            .stream()
            .filter(e -> !e.getKey().startsWith("-"))
            .map(Map.Entry::getValue)
            .toList();


    return results;
}

public List<ScoreTable> search(String query) throws Exception {

    if (query == null || query.isBlank()) {
        return List.of();
    }

    Map<String, List<ScoreTable>> groupedResults =
            interrogator.interrogate(query.trim());

    Map<String, ScoreTable> byTable = new LinkedHashMap<>();

    for (List<ScoreTable> tables : groupedResults.values()) {
        if (tables == null) continue;

        for (ScoreTable table : tables) {
            byTable.computeIfAbsent(
                    table.getIdTable(),
                    ScoreTable::new
            ).merge(table);
        }
    }

    return new ArrayList<>(byTable.values());
}




	public Path createJoin(String query, int maxCandidates, boolean leftJoin, Path outputFile)
			throws Exception {
		if (query == null || query.isBlank()) {
			throw new IllegalArgumentException("La query del join non può essere vuota.");
		}
		if (maxCandidates < 1) {
			throw new IllegalArgumentException("Il numero di tabelle candidate deve essere positivo.");
		}

		Map<String, String> queryKeys = interrogator.normalizza(
				interrogator.parseQueryValues(query.trim()));
		if (queryKeys.isEmpty()) {
			throw new IllegalArgumentException("Inserire valori tra virgolette, ad esempio: \"Roma\", \"Milano\".");
		}

		List<JoinableColumn> candidates = interrogator.searchJoinable(queryKeys, maxCandidates);
		if (candidates.isEmpty()) {
			throw new IllegalArgumentException("Nessuna colonna joinabile trovata.");
		}

		JoinTableBuilder builder = new JoinTableBuilder(databaseManager.getConnection());
		return builder.exportJoinCompleto(candidates, queryKeys, maxCandidates, leftJoin, outputFile);
	}

}
