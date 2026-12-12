package hw5.homework5;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.custom.CustomAnalyzer;
import org.apache.lucene.analysis.standard.StandardAnalyzer;

import junit.framework.Test;
import junit.framework.TestSuite;
import junit.textui.TestRunner;

public class MergeListAnalyzerComparisonTest extends AbstractMergeListEvaluationTest {

    // Dimensioni rappresentative su cui confrontare le 4 strategie di tokenizzazione
    private static final int[] ANALYZER_SAMPLE_SIZES = {1000, 5000};

    public MergeListAnalyzerComparisonTest(String testName) {
        super(testName);
    }

    public static Test suite() {
        return new TestSuite(MergeListAnalyzerComparisonTest.class);
    }

    public static void main(String[] args) {
        TestRunner.run(suite());
    }

    public void testCompareLuceneAnalyzers() throws Exception {
        List<AnalyzerConfig> analyzers = buildAllAnalyzers();
        runEvaluationBenchmark(
                ANALYZER_SAMPLE_SIZES,
                analyzers,
                "CONFRONTO TRA ANALYZER LUCENE");
    }

    private List<AnalyzerConfig> buildAllAnalyzers() throws IOException {
        List<AnalyzerConfig> list = new ArrayList<>();

        Analyzer defaultKeywordLower = CustomAnalyzer.builder()
                .withTokenizer("keyword")
                .addTokenFilter("lowercase")
                .build();
        list.add(new AnalyzerConfig("Default(Keyword)", defaultKeywordLower));

        Analyzer whitespaceLower = CustomAnalyzer.builder()
                .withTokenizer("whitespace")
                .addTokenFilter("lowercase")
                .build();
        list.add(new AnalyzerConfig("Whitespace+Lower", whitespaceLower));

        Analyzer simpleLetterLower = CustomAnalyzer.builder()
                .withTokenizer("letter")
                .addTokenFilter("lowercase")
                .build();
        list.add(new AnalyzerConfig("Simple(Letter)", simpleLetterLower));

        list.add(new AnalyzerConfig("StandardAnalyzer", new StandardAnalyzer()));

        return list;
    }
}