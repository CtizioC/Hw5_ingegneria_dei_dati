package hw5.homework5;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Scanner;

import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

public class App 
{
	/* Nome della directory in cui cercare il file .json. */
	private static final String DIRECTORY_JSON = "./dataset_prova.json";
	private static final String directory_indici = "./directoryIndici";

	public static void main(String[] args) throws Exception {
		Indexer indexer=new Indexer(directory_indici);
		indexer.index(DIRECTORY_JSON);

		QueryInterrogator interrogator=new QueryInterrogator(directory_indici);

		Scanner scanner = new Scanner(System.in);

		System.out.print("Fai la tua query (inserisci una colonna, nella forma: \"cella1\", \"cella2\", ... ): ");		//uso i doppi apici perchè sicuramente sono escapati visto che il contenuto delle celle viene da un json
		System.out.print("(scrivi \"0\" per uscire)	: ");
		String input;
		while(true) {
			input= scanner.nextLine().trim(); // Legge la riga e rimuove spazi iniziali/finali

			if (input.isEmpty()) {
				System.out.println("La stringa è vuota.");
				scanner.close();
				return;
			}

			if(input.equals("0")) {
				System.out.println("Chiudo");
				scanner.close();
				return;
			}

			interrogator.interrogate(input);
			
		}
	}
}