package moveMethodRefactoring.parsing;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import moveMethodRefactoring.SuggesterOptions;
import moveMethodRefactoring.model.ClassInfo;
import moveMethodRefactoring.model.MethodInfo;
import moveMethodRefactoring.text.IdentifierTokenizer;
import moveMethodRefactoring.text.TermBag;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Parses every .java file under a root folder and builds the class/method
 * model with tokenized, stemmed term bags.
 *
 * Only identifiers written by the project's developers are used: declared
 * field and method names for class documents, and - for method documents -
 * calls and field uses that refer to names declared in the project
 * (see {@link ProjectVocabulary}). Java keywords never appear as terms.
 *
 * Classes are keyed by fully-qualified name (so equal simple names in
 * different packages do not overwrite each other) and overloaded methods are
 * kept apart by signature. Only top-level classes are analysed unless
 * {@link SuggesterOptions#includeNestedClasses} is set.
 * Files that fail to parse are reported and skipped.
 */
public final class ProjectParser {

    private final JavaParser parser;
    private final SuggesterOptions options;
    private final IdentifierTokenizer tokenizer = new IdentifierTokenizer();
    private final List<String> skippedFiles = new ArrayList<>();
    private ProjectVocabulary vocabulary;

    public ProjectParser(SuggesterOptions options) {
        this.options = options;
        ParserConfiguration config = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
                .setCharacterEncoding(StandardCharsets.UTF_8)
                .setAttributeComments(false);
        this.parser = new JavaParser(config);
    }

    public List<ClassInfo> parse(Path root) throws IOException {
        // Pass 1: parse each file, collect developer-declared names, and discard ASTs immediately.
        vocabulary = new ProjectVocabulary();
        List<Path> validFiles = new ArrayList<>();
        for (Path file : javaFiles(root)) {
            ParseResult<CompilationUnit> result = parser.parse(file);
            Optional<CompilationUnit> cu = result.getResult();
            if (!result.isSuccessful() || !cu.isPresent()) {
                skippedFiles.add(file + " : " + result.getProblems());
                continue;
            }
            vocabulary.add(cu.get());
            validFiles.add(file);
        }

        // Pass 2: re-parse one file at a time so only one AST is in memory at once.
        Map<String, ClassInfo> classes = new LinkedHashMap<>();
        for (Path file : validFiles) {
            ParseResult<CompilationUnit> result = parser.parse(file);
            Optional<CompilationUnit> cu = result.getResult();
            if (!result.isSuccessful() || !cu.isPresent()) {
                continue;
            }
            for (ClassOrInterfaceDeclaration type : classesOf(cu.get())) {
                ClassInfo info = toClassInfo(type);
                if (classes.containsKey(info.getQualifiedName())) {
                    skippedFiles.add(file + " : duplicate class " + info.getQualifiedName() + " ignored");
                    continue;
                }
                classes.put(info.getQualifiedName(), info);
            }
        }
        return new ArrayList<>(classes.values());
    }

    /** Files that could not be parsed, with the reason. */
    public List<String> getSkippedFiles() {
        return skippedFiles;
    }

    private List<ClassOrInterfaceDeclaration> classesOf(CompilationUnit cu) {
        if (options.includeNestedClasses) {
            return cu.findAll(ClassOrInterfaceDeclaration.class);
        }
        List<ClassOrInterfaceDeclaration> topLevel = new ArrayList<>();
        for (TypeDeclaration<?> type : cu.getTypes()) {
            if (type instanceof ClassOrInterfaceDeclaration) {
                topLevel.add((ClassOrInterfaceDeclaration) type);
            }
        }
        return topLevel;
    }

    private static List<Path> javaFiles(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java"))
                        .sorted()
                        .collect(Collectors.toList());
        }
    }

    private ClassInfo toClassInfo(ClassOrInterfaceDeclaration type) {
        String name = type.getFullyQualifiedName().orElse(type.getNameAsString());
        ClassInfo info = new ClassInfo(name, type.isInterface());

        Set<String> ownFields = new HashSet<>();
        Map<String, String> ownFieldTypes = new HashMap<>();
        for (FieldDeclaration field : type.getFields()) {
            String fieldType = ProjectVocabulary.simpleTypeName(field.getElementType().asString());
            for (VariableDeclarator var : field.getVariables()) {
                String fieldName = var.getNameAsString();
                ownFields.add(fieldName);
                if (fieldType != null) ownFieldTypes.put(fieldName, fieldType);
                addTerms(info.getFieldTerms(), fieldName);
            }
        }

        Set<String> ownMethods = new HashSet<>();
        for (MethodDeclaration md : type.getMethods()) {
            ownMethods.add(md.getNameAsString());
        }

        for (MethodDeclaration md : type.getMethods()) {
            TermBag nameTerms = new TermBag();
            addTerms(nameTerms, md.getNameAsString());

            TermBag bodyTerms = new TermBag();
            int selfCoupling = 0;
            Map<String, Integer> classCoupling = Collections.emptyMap();
            Optional<BlockStmt> body = md.getBody();
            boolean trivial = !body.isPresent() || isTrivialMethod(md, body.get());
            if (body.isPresent()) {
                List<String> identifiers = new ArrayList<>();
                Map<String, String> varTypes = variableTypes(md, body.get(), ownFieldTypes);
                MethodBodyTermCollector collector =
                        new MethodBodyTermCollector(vocabulary, info.getSimpleName(),
                                ownFields, ownMethods, localNames(md, body.get()),
                                varTypes, options.includeLocalVariables);
                body.get().accept(collector, identifiers);
                for (String id : identifiers) addTerms(bodyTerms, id);
                selfCoupling = collector.getSelfCoupling();
                classCoupling = collector.getClassCoupling();
            }

            info.addMethod(new MethodInfo(info, md.getNameAsString(),
                    md.getSignature().asString(), bodyTerms, nameTerms,
                    trivial, selfCoupling, classCoupling));
        }
        return info;
    }

    /** True for {@code main} and single-statement getters/setters. */
    private static boolean isTrivialMethod(MethodDeclaration md, BlockStmt body) {
        if ("main".equals(md.getNameAsString())) return true;
        if (body.getStatements().size() != 1) return false;
        Statement stmt = body.getStatement(0);
        if (stmt instanceof ReturnStmt) {
            Optional<Expression> expr = ((ReturnStmt) stmt).getExpression();
            if (!expr.isPresent()) return true;
            Expression e = expr.get();
            return e.isNameExpr() || (e.isFieldAccessExpr() && e.asFieldAccessExpr().getScope().isThisExpr());
        }
        if (stmt instanceof ExpressionStmt) {
            Expression e = ((ExpressionStmt) stmt).getExpression();
            if (e instanceof AssignExpr) {
                AssignExpr assign = (AssignExpr) e;
                Expression target = assign.getTarget();
                Expression value = assign.getValue();
                boolean simpleTarget = target.isNameExpr()
                        || (target.isFieldAccessExpr() && target.asFieldAccessExpr().getScope().isThisExpr());
                return simpleTarget && value.isNameExpr();
            }
        }
        return false;
    }

    /** Maps field, parameter, and local variable names to their declared simple type names. */
    private static Map<String, String> variableTypes(MethodDeclaration md, BlockStmt body,
                                                     Map<String, String> ownFieldTypes) {
        Map<String, String> types = new HashMap<>(ownFieldTypes);
        for (Parameter p : md.getParameters()) {
            String t = ProjectVocabulary.simpleTypeName(p.getType().asString());
            if (t != null) types.put(p.getNameAsString(), t);
        }
        for (Parameter p : body.findAll(Parameter.class)) {
            String t = ProjectVocabulary.simpleTypeName(p.getType().asString());
            if (t != null) types.put(p.getNameAsString(), t);
        }
        for (VariableDeclarator v : body.findAll(VariableDeclarator.class)) {
            String t = ProjectVocabulary.simpleTypeName(v.getType().asString());
            if (t != null) types.put(v.getNameAsString(), t);
        }
        return types;
    }

    /** Parameters, local variables, lambda and catch parameters of a method. */
    private static Set<String> localNames(MethodDeclaration md, BlockStmt body) {
        Set<String> names = new HashSet<>();
        for (Parameter p : md.getParameters()) names.add(p.getNameAsString());
        for (Parameter p : body.findAll(Parameter.class)) names.add(p.getNameAsString());
        for (VariableDeclarator v : body.findAll(VariableDeclarator.class)) names.add(v.getNameAsString());
        return names;
    }

    private void addTerms(TermBag bag, String identifier) {
        for (String term : tokenizer.tokenize(identifier)) {
            bag.add(term);
        }
    }
}
