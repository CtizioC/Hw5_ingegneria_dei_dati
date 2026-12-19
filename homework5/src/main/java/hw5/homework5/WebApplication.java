package hw5.homework5;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.custom.CustomAnalyzer;
import org.apache.lucene.queryparser.classic.ParseException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import hw5.homework5.search_engine.QueryInterrogator;

@SpringBootApplication
public class WebApplication {

	@Bean
	public QueryInterrogator queryInterrogator(
			@Value("${lucene.index.path:directoryIndici}") String indexPath)
			throws IOException, ParseException {
		return new QueryInterrogator(resolveIndexPath(indexPath).toString());
	}

	private static Path resolveIndexPath(String configuredPath) {
		Path configured = Paths.get(configuredPath);
		if (configured.isAbsolute() && Files.isDirectory(configured)) {
			return configured;
		}

		Path cwd = Paths.get("").toAbsolutePath();
		Path[] candidates = {
				cwd.resolve(configured),
				cwd.resolve("homework5").resolve(configured),
				cwd.getParent() == null ? configured : cwd.getParent().resolve(configured),
				cwd.getParent() == null ? configured : cwd.getParent().resolve("homework5").resolve(configured)
		};
		for (Path candidate : candidates) {
			Path normalized = candidate.toAbsolutePath().normalize();
			if (Files.isDirectory(normalized) && hasLuceneSegments(normalized)) {
				return normalized;
			}
		}
		return candidates[0].toAbsolutePath().normalize();
	}

	private static boolean hasLuceneSegments(Path directory) {
		try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory, "segments_*")) {
			return entries.iterator().hasNext();
		} catch (IOException e) {
			return false;
		}
	}

	@Bean(destroyMethod = "close")
	public DatabaseManager databaseManager(
			@Value("${dataset.parquet.path:homework5/no_duplicates.parquet}") String parquetPath)
			throws java.sql.SQLException {
		return new DatabaseManager(parquetPath);
	}

	public static void main(String[] args) throws Exception {
		if (hasArgument(args, "--reindex")) {
			rebuildIndex(args);
			return;
		}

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
		 * } }
		 */
		SpringApplication.run(WebApplication.class, args);
	}

	private static void rebuildIndex(String[] args) throws Exception {
		String configuredIndexPath = configuredValue(args, "lucene.index.path", "directoryIndici");
		String datasetPath = configuredValue(args, "dataset.parquet.path", "homework5/no_duplicates.parquet");
		Path indexPath = resolveIndexPath(configuredIndexPath);
		System.out.println("Rigenero l'indice in " + indexPath + " usando " + datasetPath);

		try (Analyzer analyzer = CustomAnalyzer.builder()
				.withTokenizer("letter")
				.addTokenFilter("lowercase")
				.build()) {
			DatabaseManager databaseManager = new DatabaseManager(datasetPath);
			try {
				Indexer indexer = new Indexer(indexPath.toString(), analyzer);
				try {
					indexer.indexParquet(databaseManager.getConnection());
				} finally {
					indexer.close();
				}
			} finally {
				databaseManager.close();
			}
		}
		System.out.println("Indice rigenerato correttamente.");
	}

	private static String configuredValue(String[] args, String key, String defaultValue) throws IOException {
		String optionPrefix = "--" + key + "=";
		for (String argument : args) {
			if (argument.startsWith(optionPrefix)) {
				return argument.substring(optionPrefix.length());
			}
		}

		String systemProperty = System.getProperty(key);
		if (systemProperty != null && !systemProperty.isBlank()) {
			return systemProperty;
		}

		Properties properties = new Properties();
		try (InputStream input = WebApplication.class.getClassLoader()
				.getResourceAsStream("application.properties")) {
			if (input != null) {
				properties.load(input);
			}
		}
		return properties.getProperty(key, defaultValue);
	}

	private static boolean hasArgument(String[] args, String expected) {
		for (String argument : args) {
			if (expected.equals(argument)) return true;
		}
		return false;
	}

}
