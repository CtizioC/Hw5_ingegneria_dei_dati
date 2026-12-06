package hw5.homework5;

import java.util.Scanner;

public class App {
	// Nome della directory in cui cercare il file .json
	private static final String DIRECTORY_JSON = "homework5/dataset_prova.json";
	private static final String directory_indici = "homework5/directoryIndici";

	public static void main(String[] args) throws Exception {

		Indexer indexer = new Indexer(directory_indici);
		indexer.index(DIRECTORY_JSON);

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
			if (!input.isEmpty() && input.startsWith("\"")) {
				interrogator.interrogate(input);
			}
		}
	}

}
