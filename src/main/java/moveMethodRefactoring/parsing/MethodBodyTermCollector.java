package moveMethodRefactoring.parsing;

import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.visitor.VoidVisitorAdapter;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Collects the identifiers that make up a method's context
 * (Algorithm 3, Line 1): invoked methods and used fields - only those
 * declared in the analysed project (see {@link ProjectVocabulary}).
 *
 * Also tracks lightweight structural coupling: how many member accesses target
 * the owning class vs. other project classes.
 */
final class MethodBodyTermCollector extends VoidVisitorAdapter<List<String>> {

    private final ProjectVocabulary vocabulary;
    private final String ownerSimpleName;
    private final Set<String> ownFields;
    private final Set<String> ownMethods;
    private final Set<String> localNames;
    private final Map<String, String> varTypes;
    private final boolean includeLocals;

    private final Set<String> selfMembers = new HashSet<>();
    private final Map<String, Integer> classCoupling = new HashMap<>();

    MethodBodyTermCollector(ProjectVocabulary vocabulary, String ownerSimpleName,
                            Set<String> ownFields, Set<String> ownMethods,
                            Set<String> localNames, Map<String, String> varTypes,
                            boolean includeLocals) {
        this.vocabulary = vocabulary;
        this.ownerSimpleName = ownerSimpleName;
        this.ownFields = ownFields;
        this.ownMethods = ownMethods;
        this.localNames = localNames;
        this.varTypes = varTypes;
        this.includeLocals = includeLocals;
    }

    int getSelfCoupling() {
        return selfMembers.size();
    }

    Map<String, Integer> getClassCoupling() {
        return classCoupling;
    }

    @Override
    public void visit(MethodCallExpr n, List<String> identifiers) {
        if (vocabulary.isProjectMethod(n.getNameAsString())) {
            identifiers.add(n.getNameAsString());
        }
        if (n.getScope().isPresent()) {
            Expression scope = n.getScope().get();
            if (scope.isThisExpr()) {
                if (ownMethods.contains(n.getNameAsString())) selfMembers.add(n.getNameAsString());
            } else {
                recordScopeCoupling(scope);
            }
        } else if (ownMethods.contains(n.getNameAsString())) {
            selfMembers.add(n.getNameAsString());
        }
        super.visit(n, identifiers);
    }

    @Override
    public void visit(MethodReferenceExpr n, List<String> identifiers) {
        if (vocabulary.isProjectMethod(n.getIdentifier())) {
            identifiers.add(n.getIdentifier());
        }
        recordScopeCoupling(n.getScope());
        super.visit(n, identifiers);
    }

    @Override
    public void visit(FieldAccessExpr n, List<String> identifiers) {
        if (vocabulary.isProjectField(n.getNameAsString())) {
            identifiers.add(n.getNameAsString());
        }
        if (n.getScope().isThisExpr()) {
            if (ownFields.contains(n.getNameAsString())) selfMembers.add(n.getNameAsString());
        } else {
            recordScopeCoupling(n.getScope());
        }
        super.visit(n, identifiers);
    }

    @Override
    public void visit(NameExpr n, List<String> identifiers) {
        String name = n.getNameAsString();
        if (localNames.contains(name)) {
            if (includeLocals) identifiers.add(name);      // a local shadows a field of the same name
        } else {
            if (vocabulary.isProjectField(name)) {
                identifiers.add(name);                     // class names / library names are not project fields
            }
            if (ownFields.contains(name)) {
                selfMembers.add(name);
            }
        }
        super.visit(n, identifiers);
    }

    @Override
    public void visit(VariableDeclarator n, List<String> identifiers) {
        if (includeLocals) {
            identifiers.add(n.getNameAsString());
        }
        super.visit(n, identifiers);
    }

    private void recordScopeCoupling(Expression scope) {
        String targetType = resolveScopeType(scope);
        if (targetType == null || !vocabulary.isProjectClass(targetType)) return;
        if (targetType.equals(ownerSimpleName)) {
            selfMembers.add(targetType);
        } else {
            Integer old = classCoupling.get(targetType);
            classCoupling.put(targetType, old == null ? 1 : old + 1);
        }
    }

    private String resolveScopeType(Expression scope) {
        if (scope.isNameExpr()) {
            String name = scope.asNameExpr().getNameAsString();
            String type = varTypes.get(name);
            if (type != null) return type;
            return vocabulary.isProjectClass(name) ? name : null;
        }
        if (scope.isFieldAccessExpr()) {
            String name = scope.asFieldAccessExpr().getNameAsString();
            return varTypes.get(name);
        }
        if (scope.isMethodCallExpr()) {
            return vocabulary.returnTypeOf(scope.asMethodCallExpr().getNameAsString());
        }
        return null;
    }
}
