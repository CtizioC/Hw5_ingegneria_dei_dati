package hw5.homework5.controller;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import hw5.homework5.ScoreTable;
import hw5.homework5.service.SearchService;

// Il Controller riceve la richiesta HTTP, ed in base a questa interagisce con
// il Service e decide che risposta dare al server. Ogni entità ha un
// Controller, che offre tutte le operazioni che vengono esposte per quella
// determinata entità. Ogni metodo della classe risponde ad una richiesta HTTP
// come GET o POST, mappata con l'uso di annotazioni come @GetMapping
@Controller
public class SearchController {

	private final SearchService searchService;
	private final Path joinOutputPath;

	public SearchController(SearchService searchService,
			@Value("${join.output.path:results_join/join-result.csv}") String joinOutputPath) {
		this.searchService = searchService;
		this.joinOutputPath = Path.of(joinOutputPath);
	}
	// @Autowired private SearchValidator searchValidator;

	@GetMapping("/")
	public String home(Model model) {
		return "index";
	}

	/*
	 * Se l'utente effettua una ricerca, gli viene mostrata una pagina con i 10
	 * risultati più pertinenti
	 */
	@GetMapping("/search")
	public String search(
			@RequestParam(value = "query", required = false, defaultValue = "") String query,
			Model model) {

		String input = query.trim();

		try {
			List<ScoreTable> results = searchService.search(input);

			// Carica intestazioni e righe delle tabelle
			results = searchService.loadDetails(results, input);

			model.addAttribute("joinableTables", results);

			System.out.println("Tabelle trovate: " + results.size());

			for (ScoreTable table : results) {
				System.out.println("Tabella: " + table.getIdTable());
				System.out.println("Header: " + table.getHeaders());
				System.out.println("Righe: " + table.getMatchingRows().size());
			}

		} catch (Exception e) {
			e.printStackTrace();
			model.addAttribute("joinableTables", List.of());
			model.addAttribute("error", "Errore durante la ricerca.");
		}

		model.addAttribute("query", input);

		return "results";
	}

	// TODO Il join può venire effettuato solo in seguito ad una ricerca, quindi ha
	// più senso il percorso "/search/join"
	@GetMapping("/search/join")
	public String join(
			@RequestParam("query") String query,
			@RequestParam(value = "maxCandidates", defaultValue = "5") int maxCandidates,
			@RequestParam(value = "leftJoin", defaultValue = "true") boolean leftJoin,
			Model model) {
		try {
			Path output = searchService.createJoin(query, maxCandidates, leftJoin, joinOutputPath);
			if (output != null && Files.exists(output)) {
				List<List<String>> csv = readCsv(output);
				if (!csv.isEmpty()) {
					model.addAttribute("headers", csv.get(0));
					model.addAttribute("rows", csv.subList(1, csv.size()));
				}
			}
			model.addAttribute("downloadUrl", "/join/download?query="
					+ java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8)
					+ "&maxCandidates=" + maxCandidates + "&leftJoin=" + leftJoin);
		} catch (IllegalArgumentException e) {
			model.addAttribute("error", e.getMessage());
		} catch (Exception e) {
			model.addAttribute("error", "Errore durante la creazione del join.");
		}
		model.addAttribute("query", query);
		return "join";
	}

	@GetMapping("/join/download")
	public ResponseEntity<?> downloadJoin(
			@RequestParam("query") String query,
			@RequestParam(value = "maxCandidates", defaultValue = "5") int maxCandidates,
			@RequestParam(value = "leftJoin", defaultValue = "true") boolean leftJoin) {
		try {
			Path output = searchService.createJoin(query, maxCandidates, leftJoin, joinOutputPath);
			if (output == null || !Files.exists(output)) {
				return ResponseEntity.noContent().build();
			}
			Resource resource = new InputStreamResource(Files.newInputStream(output));
			return ResponseEntity.ok()
					.header(HttpHeaders.CONTENT_DISPOSITION,
							"attachment; filename=\"" + output.getFileName() + "\"")
					.contentType(MediaType.parseMediaType("text/csv"))
					.body(resource);
		} catch (IllegalArgumentException e) {
			return ResponseEntity.badRequest().body(e.getMessage());
		} catch (Exception e) {
			return ResponseEntity.internalServerError().body("Errore durante la creazione del join.");
		}
	}

	// TODO C'è un motivo per cui questi metodi devono essere private oppure possono
	// venire passati al SearchService?
	private static List<List<String>> readCsv(Path file) throws IOException {
		List<List<String>> table = new ArrayList<>();
		for (String line : Files.readAllLines(file)) {
			table.add(parseCsvLine(line));
		}
		return table;
	}

	private static List<String> parseCsvLine(String line) {
		List<String> cells = new ArrayList<>();
		StringBuilder cell = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < line.length(); i++) {
			char current = line.charAt(i);
			if (current == '"') {
				if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
					cell.append('"');
					i++;
				} else {
					quoted = !quoted;
				}
			} else if (current == ',' && !quoted) {
				cells.add(cell.toString());
				cell.setLength(0);
			} else {
				cell.append(current);
			}
		}
		cells.add(cell.toString());
		return cells;
	}

	/*
	 * Se l'utente clicca su una notizia, viene mostrata la pagina di quella notizia
	 * 
	 * @GetMapping("/article")
	 * public String findById(@PathVariable @RequestParam(value = "id", required =
	 * false) String id,
	 * Model model) throws Exception {
	 * if (id == null || id.isBlank()) {
	 * System.out.println("ID non valido: " + id);
	 * return "redirect:/";
	 * }
	 * Articolo art = searchService.findById(id);
	 * 
	 * if (art == null) {
	 * System.out.println("Articolo non trovato con ID: " + id);
	 * return "redirect:/";
	 * }
	 * model.addAttribute("currArt", art);
	 * return "currArt";
	 * }
	 */

}
