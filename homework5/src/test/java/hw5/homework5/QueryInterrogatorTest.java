package hw5.homework5;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.custom.CustomAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.FSDirectory;

import hw5.homework5.search_engine.QueryInterrogator;
import hw5.homework5.search_engine.QueryInterrogator.JoinableColumn;
import junit.framework.TestCase;

public class QueryInterrogatorTest extends TestCase {

    private Path indexPath;
    private QueryInterrogator interrogator;

    public QueryInterrogatorTest(String testName) {
        super(testName);
    }

    @Override
    protected void setUp() throws Exception {
        indexPath = Files.createTempDirectory("query-interrogator-test");
        try (Analyzer analyzer = newAnalyzer();
                FSDirectory directory = FSDirectory.open(indexPath);
                IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
            addDocument(writer, "table-alpha-beta", "alpha beta");
            addDocument(writer, "table-alpha-gamma", "alpha gamma");
            addDocument(writer, "table-new-york", "New York");
            addDocument(writer, "table-cast-list", "Marlon Brando, Al Pacino, Robert De Niro");
            addDocument(writer, "table-brando", "Marlon Brando");
            addDocument(writer, "table-logic", "War and Peace");
            writer.commit();
        }
        interrogator = new QueryInterrogator(indexPath.toString());
    }

    public void testBooleanSearchHonorsAndOrAndNot() throws Exception {
        assertEquals(Set.of("table-alpha-beta"), tableIds("alpha AND beta"));
        assertEquals(Set.of("table-alpha-beta", "table-alpha-gamma"), tableIds("alpha OR beta"));
        assertEquals(Set.of("table-alpha-gamma"), tableIds("alpha AND NOT beta"));
        assertEquals(Set.of("table-new-york"), tableIds("\"New York\", \"Paris\""));
        assertEquals(Set.of("table-cast-list"),
            tableIds("\"Marlon Brando\" AND \"Al Pacino\""));
        assertEquals(Set.of("table-brando"),
            tableIds("\"Marlon Brando\" AND NOT \"Al Pacino\""));
        assertEquals(Set.of("table-cast-list"),
            tableIds("\"Marlon Brando\" and \"Al Pacino\""));
        assertEquals(Set.of("table-cast-list", "table-brando"),
            tableIds("\"Marlon Brando\" or \"Al Pacino\""));
        assertEquals(Set.of("table-brando"),
            tableIds("\"Marlon Brando\" and not \"Al Pacino\""));
        assertEquals(Set.of("table-logic"), tableIds("\"War and Peace\""));
        assertEquals(Set.of("table-cast-list"),
            tableIds("\"Marlon Brando\" \"Al Pacino\""));
        assertEquals(Set.of("table-cast-list", "table-brando"),
            tableIds("\"Marlon Brando\", \"Al Pacino\""));
    }

    public void testJoinSearchMatchesMultiwordValueAndExcludesNegatedValue() throws Exception {
        List<String> parsed = interrogator.parseQueryValues("\"New York\" AND NOT \"Paris\"");
        Map<String, String> queryKeys = interrogator.normalizza(parsed);

        List<JoinableColumn> candidates = interrogator.searchJoinable(queryKeys, 5);

        assertEquals(1, candidates.size());
        assertEquals("table-new-york", candidates.get(0).tableId());
    }

    public void testJoinSearchDoesNotMatchPhraseInsideLongerCell() throws Exception {
        Map<String, String> queryKeys = Map.of("marlon brando", "Marlon Brando");

        List<JoinableColumn> candidates = interrogator.searchJoinable(queryKeys, 5);

        assertEquals(1, candidates.size());
        assertEquals("table-brando", candidates.get(0).tableId());
    }

    public void testJoinExportKeysMatchNormalizedIndexedValues() {
        Map<String, String> keys = Map.of(
                "+ New York ", "New York",
                "-Paris", "Paris",
                "  Rome  ", "Rome");

        assertEquals(Map.of("new york", "New York", "rome", "Rome"),
                JoinTableBuilder.normalizzaChiaviJoin(keys));
    }

    @Override
    protected void tearDown() throws Exception {
        if (interrogator != null) {
            interrogator.close();
        }
        if (indexPath != null) {
            try (Stream<Path> paths = Files.walk(indexPath)) {
                List<Path> reversePaths = new ArrayList<>(paths.toList());
                reversePaths.sort((left, right) -> right.compareTo(left));
                for (Path path : reversePaths) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private Set<String> tableIds(String query) throws Exception {
        return interrogator.interrogate(query).get(query).stream()
                .map(ScoreTable::getIdTable)
                .collect(java.util.stream.Collectors.toCollection(HashSet::new));
    }

    private static Analyzer newAnalyzer() throws Exception {
        return CustomAnalyzer.builder()
                .withTokenizer("letter")
                .addTokenFilter("lowercase")
                .build();
    }

    private static void addDocument(IndexWriter writer, String id, String content) throws IOException {
        Document document = new Document();
        document.add(new StringField("id", id, Field.Store.YES));
        document.add(new StoredField("colonna", 0));
        document.add(new TextField("contenuto", content, Field.Store.YES));
        document.add(new StringField("contenuto_exact", content.trim().toLowerCase(java.util.Locale.ROOT),
            Field.Store.NO));
        writer.addDocument(document);
    }
}