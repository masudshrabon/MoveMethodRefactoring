# MoveMethodRefactoring

Suggests **Move Method refactorings** for Java projects using contextual
(semantic) similarity between a method and the classes of the system.

For each method *m* with current class *C*, every other class *Ci* whose
contextual similarity to *m* is higher than that of *C* becomes a candidate;
the candidate with the highest similarity is suggested as the target class.

```
if contextSim(m, Ci) > contextSim(m, C) then T <- T + Ci
C' <- bestClass(m, T)
```

`contextSim` is the cosine similarity of tf-idf vectors built from
developer-written identifiers (field and method names), split on
camelCase/PascalCase, with Java keywords and generic accessor words removed
and Porter stemming applied.

## How It Works (In Simple Terms)

1. **Read the Java project (`ProjectParser`):** Scans all `.java` files, skips trivial methods (like one-line getters/setters and `main`), and collects the meaningful words from each class's fields and methods as well as which classes each method actually interacts with.
2. **Score similarity (`Corpus`, `TfIdfVectorizer`, `ContextualSimilarity`):** Turns each method and class into a word-weight vector (TF-IDF) so rare domain words count more than common ones, then measures how similar a method's body is to each class using cosine similarity.
3. **Check structural dependency & recommend (`MoveMethodRecommender`):** For each method, checks if another non-interface class has both stronger structural coupling (more member accesses to that class than to its own class) and higher contextual similarity than its current class.
4. **Rank & export (`CsvReportWriter`):** Sorts the recommendations by similarity gain, assigns a confidence level (`High`, `Medium`, `Low`), and writes the results to a CSV file.

## Structure (`src/main/java/moveMethodRefactoring`)

| Package | Classes |
|---|---|
| (root) | `Main`, `MoveMethodSuggester`, `SuggesterOptions` |
| `model` | `ClassInfo`, `MethodInfo`, `Recommendation` |
| `parsing` | `ProjectParser`, `ProjectVocabulary`, `MethodBodyTermCollector` |
| `text` | `IdentifierTokenizer`, `PorterStemmer`, `TermBag` |
| `similarity` | `Corpus`, `TfIdfVectorizer`, `CosineSimilarity`, `ContextualSimilarity` |
| `recommendation` | `MoveMethodRecommender` |
| `report` | `CsvReportWriter` |

## Requirements

Java 8 or newer, Maven (dependency: JavaParser 3.25.4).

## Run

Using the runnable JAR:

```powershell
java -jar MoveMethodRefactoring.jar <projectRoot> [output.csv] [options]
```

For very large repositories (e.g., Hadoop), allocate extra heap memory with `-Xmx4g`:

```powershell
java -Xmx4g -jar MoveMethodRefactoring.jar "C:\path\to\repo" "output\suggestions.csv"
```

- `projectRoot`: folder containing the Java sources to analyse (default: `dataset/SampleShop`)
- `output.csv`: output CSV path; parent directories are created automatically (default: `move_method_suggestions.csv`)

Options:

| Option | Effect |
|---|---|
| `--margin=0.1` | a candidate must beat the current class by this margin |
| `--nested` | also analyse nested/inner classes |
| `--exclude-own-name` | leave the method's own name out of its current class's document |
| `--locals` | add parameter and local variable names to method documents |
| `--dependency` / `--no-dependency` | require stronger structural coupling to the target class than to the current class (on by default) |
| `--no-trivial-filter` | include trivial single-statement getters/setters and `main` |

## Output

One CSV row per suggested move, with:
- **`Rank`** (`1, 2, 3, ...`) and **`Confidence`** (`High`, `Medium`, `Low`) computed from **Cohen's $q$** via Fisher's $z$-transformation ($q = \mathrm{atanh}(r_{\text{rec}}) - \mathrm{atanh}(r_{\text{curr}})$: `High` $\ge 0.30$, `Medium` $\ge 0.10$, `Low` $< 0.10$)
- Fully-qualified `Source Class` and `Recommended Class` names
- `Current Similarity`, `Recommended Similarity`, `Similarity Gain`, and `Candidate Count`
- `Shared Terms (Current)` and `Shared Terms (Recommended)` (top contributing terms behind each score)
- `All Candidates`

### Ranking Process

1. **Per-method candidate ranking (`bestClass`):** For each method *m*, all non-interface classes *Ci* beating the current class *C* (by more than `--margin`) are sorted by `contextSim(m, Ci)` descending (ties broken alphabetically by qualified class name). The top candidate becomes `Recommended Class`.
2. **Global CSV row ranking:** All recommendations across the project are sorted by:
   1. **`Similarity Gain` descending** (`Recommended Similarity - Current Similarity`)
   2. **`Recommended Similarity` descending** (tie-breaker)
   3. **`Class#methodSignature` ascending** (deterministic tie-breaker)
   Rows are then numbered sequentially in the `Rank` column (`1, 2, 3, ...`).

## Sample dataset

`dataset/SampleShop` is a small project with three planted misplaced methods
and the reference scores (`expected_results.csv`). Try:

```powershell
java -jar MoveMethodRefactoring.jar dataset/SampleShop dataset/SampleShop/actual_results.csv
```
