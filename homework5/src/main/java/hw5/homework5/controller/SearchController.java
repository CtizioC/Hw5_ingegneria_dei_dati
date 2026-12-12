package hw5.homework5.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import hw5.homework5.service.SearchService;

// Il Controller riceve la richiesta HTTP, ed in base a questa interagisce con
// il Service e decide che risposta dare al server. Ogni entità ha un
// Controller, che offre tutte le operazioni che vengono esposte per quella
// determinata entità. Ogni metodo della classe risponde ad una richiesta HTTP
// come GET o POST, mappata con l'uso di annotazioni come @GetMapping
@Controller
public class SearchController {

	@Autowired
	private SearchService searchService;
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
			/* @RequestParam(value = "field", defaultValue = "contenuto") String field, */
			Model model) throws Exception {

		// Legge la riga e rimuove spazi iniziali/finali
		String input = query.trim();
		model.addAttribute("allNews", searchService.search(input));
		model.addAttribute("query", input);

		// model.addAttribute("field", field);
		return "results";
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
