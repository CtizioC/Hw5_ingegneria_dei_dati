package hw5.homework5;

import java.io.IOException;
import java.util.List;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.custom.CustomAnalyzer;

import junit.framework.Test;
import junit.framework.TestSuite;
import junit.textui.TestRunner;

public class MergeListDatasetFilteringEvaluationTest extends AbstractMergeListEvaluationTest {

    // Tutte le scale del dataset campionato (da 100 a 10.000 tabelle per seed)
    private static final int[] SCALING_SAMPLE_SIZES = {100, 500, 1000, 5000, 10000};

    public MergeListDatasetFilteringEvaluationTest(String testName) {
        super(testName);
    }

    public static Test suite() {
        return new TestSuite(MergeListDatasetFilteringEvaluationTest.class);
    }

    public static void main(String[] args) {
        TestRunner.run(suite());
    }

    public void testEvaluateSampledDatasetFilteringImpact() throws Exception {
        Analyzer simpleLetterLower = CustomAnalyzer.builder()
                .withTokenizer("letter")
                .addTokenFilter("lowercase")
                .build();

        List<AnalyzerConfig> selectedAnalyzer = List.of(
                new AnalyzerConfig("Simple(Letter)", simpleLetterLower));

        runEvaluationBenchmark(
                SCALING_SAMPLE_SIZES,
                selectedAnalyzer,
                "SCALABILITA E IMPATTO PREPROCESSING SUL DATASET CAMPIONATO");
    }
}