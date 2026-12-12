package hw5.homework5;

import java.io.IOException;

import org.apache.lucene.queryparser.classic.ParseException;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.annotation.Value;

import hw5.homework5.search_engine.QueryInterrogator;

@SpringBootApplication
public class WebApplication {

	// Nome della directory in cui cercare il file .json
	private static final String DIRECTORY_INDICI = "homework5/directoryIndici";

	@Bean
	public QueryInterrogator queryInterrogator()
			throws IOException, ParseException {
		return new QueryInterrogator(DIRECTORY_INDICI);
	}

	@Bean(destroyMethod = "close")
	public DatabaseManager databaseManager(
			@Value("${dataset.parquet.path:homework5/tables.parquet}") String parquetPath)
			throws java.sql.SQLException {
		return new DatabaseManager(parquetPath);
	}

	public static void main(String[] args) throws Exception {
		/*
		 * Indexer indexer = new Indexer(DIRECTORY_INDICI);
		 * indexer.index(DATASET_JSON);
		 * 
		 * QueryInterrogator interrogator = new QueryInterrogator(DIRECTORY_INDICI);
		 * Scanner scanner = new Scanner(System.in);
		 * 
		 * String input;
		 * while (true) {
		 * // Uso i doppi apici perchè sicuramente sono escapati visto che il contenuto
		 * // delle celle viene da un file .json
		 * System.out.print("\n==================================================\n\n");
		 * System.out.print("Per eseguire la tua query,\n");
		 * System.out.
		 * print("inserisci una colonna nella forma: \"cella1\", \"cella2\", ...\n");
		 * System.out.print("(scrivi \"0\" per uscire): ");
		 * 
		 * input = scanner.nextLine().trim(); // Legge la riga e rimuove spazi
		 * iniziali/finali
		 * if (input.equals("0")) {
		 * scanner.close();
		 * return;
		 * }
		 * if (!input.isEmpty() && input.startsWith("\"")) {
		 * interrogator.interrogate(input);
		 * }
		 * }
		 */
		SpringApplication.run(WebApplication.class, args);
	}

}
