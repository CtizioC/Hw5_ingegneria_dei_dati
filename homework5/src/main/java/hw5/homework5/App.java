package hw5.homework5;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Scanner;

import org.apache.lucene.analysis.custom.CustomAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.store.FSDirectory;

public class App {
	
	// Nome della directory in cui cercare il file .json
	private static final String DIRECTORY_JSON ="homework5/tables.parquet";
	private static final String directory_indici = "homework5/directoryIndici";

	public static void main(String[] args) throws Exception {

	//	Indexer indexer = new Indexer(directory_indici,  CustomAnalyzer.builder() .withTokenizer("keyword")        .addTokenFilter("lowercase")    .build());
		DatabaseManager dataset = new DatabaseManager("homework5//tables.parquet");
	//if (!java.nio.file.Files.exists(java.nio.file.Paths.get(directory_indici))) {
    Indexer indexer = new Indexer(directory_indici,  CustomAnalyzer.builder()
                .withTokenizer("keyword")
                .addTokenFilter("lowercase")
                .build());
    indexer.indexParquet(dataset.getConnection());
    indexer.close();
	//}

		QueryInterrogator interrogator = new QueryInterrogator(directory_indici);
		Scanner scanner = new Scanner(System.in);

		String input;
		while (true) {

			// Uso i doppi apici perchè sicuramente sono escapati visto che il contenuto
			// delle celle viene da un file .json
			System.out.print("\n==================================================\n\n");
			System.out.print("Per eseguire la tua query,\n");
			System.out.print("inserisci una colonna nella forma: \"cella1\", \"cella2\", ...\n");
			System.out.print("(scrivi \"0\" per uscire): ");

			input = scanner.nextLine().trim(); // Legge la riga e rimuove spazi iniziali/finali
			if (input.equals("0")) {
				scanner.close();
				return;
			}
			 try (IndexReader r = DirectoryReader.open(FSDirectory.open(Paths.get("homework5/directoryIndici")))) {
            System.out.println("numDocs=" + r.numDocs());
            for (int i = 0; i < 3; i++) {
                Document d = r.storedFields().document(i);
                System.out.println("--- doc " + i);
                d.getFields().forEach(f -> System.out.println(f.name() + " -> " + f.stringValue()));
            }
			if (!input.isEmpty() && input.startsWith("\"")) {
    interrogator.interrogate(input);   // opzionale: il vecchio risultato BM25

    List<String> valori = interrogator.parseQueryValues(input);
    Map<String, String> chiavi = interrogator.normalizza(valori);
    List<QueryInterrogator.JoinableColumn> cand = interrogator.searchJoinable(chiavi, 5);

    for (var c : cand) {
        System.out.printf("tabella %s, colonna %d, overlap %d (containment %.2f)%n",
                c.tableId(), c.column(), c.overlap(), c.containment());
    }
   Path out = new JoinTableBuilder(dataset.getConnection()).exportJoinCompleto(
        cand, chiavi,
        1,        // quante candidate migliori unire
        false,    // false = INNER JOIN, true = LEFT JOIN
        Paths.get("risultati_join/join_completo.csv"));
System.out.println(out == null ? "Nessuna candidata" : "Scritto: " + out.toAbsolutePath());
}
		}
	}

	}}
