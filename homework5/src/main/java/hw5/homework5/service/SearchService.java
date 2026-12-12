package hw5.homework5.service;

import java.util.List;

import org.springframework.stereotype.Service;

import hw5.homework5.search_engine.Articolo;
import hw5.homework5.search_engine.QueryInterrogator;

@Service
public class SearchService {

	private final QueryInterrogator interrogator;

	public SearchService(QueryInterrogator interrogator) throws Exception {
		this.interrogator = interrogator;
		// this.indexer = new Indexer("demo/indexes");
		// indexer.indexNDJSON("demo/itwikinews_namespace_0_0.ndjson");
	}

	/*
	 * public Articolo findById(String id) throws Exception {
	 * return indexer.findById("demo/itwikinews_namespace_0_0.ndjson" + id);
	 * }
	 */

	public List<Articolo> search(String query/* , String field */) throws Exception {
		/*
		 * if (!List.of("nome", "contenuto", "abstract").contains(field)) {
		 * throw new IllegalArgumentException("Campo di ricerca non valido");
		 * }
		 */
		return interrogator.interrogate(query);
	}

}
