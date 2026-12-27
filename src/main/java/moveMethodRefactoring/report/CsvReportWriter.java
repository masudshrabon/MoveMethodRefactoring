package moveMethodRefactoring.report;

import moveMethodRefactoring.model.Recommendation;
import moveMethodRefactoring.model.Recommendation.Candidate;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** Writes one CSV row per Move Method suggestion: the method and its recommended target class. */
public final class CsvReportWriter {

    private static final String HEADER =
            "Rank,Confidence,Source Class,Method,Recommended Class,"
            + "Current Similarity,Recommended Similarity,Similarity Gain,"
            + "Candidate Count,Shared Terms (Current),Shared Terms (Recommended),All Candidates";

    public void write(List<Recommendation> recommendations, Path output) throws IOException {
        Path parent = output.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(output, StandardCharsets.UTF_8))) {
            out.println(HEADER);
            int rank = 1;
            for (Recommendation r : recommendations) {
                Candidate best = r.getBest();
                double currentSim = r.getCurrentSimilarity();
                double bestSim = best.getSimilarity();
                double gain = r.getSimilarityGain();
                out.println(String.join(",",
                        String.valueOf(rank++),
                        confidence(currentSim, bestSim),
                        csv(r.getSourceClass().getQualifiedName()),
                        csv(r.getMethod().getSignature()),
                        csv(best.getClazz().getQualifiedName()),
                        number(currentSim),
                        number(bestSim),
                        number(gain),
                        String.valueOf(r.getCandidates().size()),
                        csv(r.getCurrentExplanation()),
                        csv(best.getExplanation()),
                        csv(allCandidates(r))));
            }
        }
    }

    /**
     * Confidence based on Cohen's q effect size for the difference between two
     * cosine/correlation values via Fisher's z-transformation:
     *   z(r) = atanh(r) = 0.5 * ln((1 + r) / (1 - r))
     *   q    = z(r_rec) - z(r_curr)
     *
     * Standard thresholds (Cohen, 1988):
     *   q >= 0.30 : medium-to-large effect (High)
     *   q >= 0.10 : small effect           (Medium)
     *   q <  0.10 : negligible effect      (Low)
     */
    private static String confidence(double currentSim, double recommendedSim) {
        double q = fisherZ(recommendedSim) - fisherZ(currentSim);
        if (q >= 0.30) return "High";
        if (q >= 0.10) return "Medium";
        return "Low";
    }

    private static double fisherZ(double r) {
        double clamped = Math.min(r, 0.999999);
        return 0.5 * Math.log((1.0 + clamped) / (1.0 - clamped));
    }

    private static String allCandidates(Recommendation r) {
        StringBuilder sb = new StringBuilder();
        for (Candidate c : r.getCandidates()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(c.getClazz().getQualifiedName())
              .append('=').append(number(c.getSimilarity()));
        }
        return sb.toString();
    }

    private static String number(double d) {
        return String.format(Locale.ROOT, "%.4f", d);
    }

    /** Quotes a value when needed (signatures contain commas). */
    static String csv(String value) {
        if (value.indexOf(',') < 0 && value.indexOf(';') < 0 && value.indexOf('"') < 0 && value.indexOf('\n') < 0) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }
}
