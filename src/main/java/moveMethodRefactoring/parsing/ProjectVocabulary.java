package moveMethodRefactoring.parsing;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The identifiers written by the project's developers: every field (and enum
 * constant) and every method declared anywhere in the analysed sources.
 *
 * A method body identifier is part of the context only if it is in this
 * vocabulary, so calls and fields of the JDK or third-party libraries
 * ({@code println}, {@code equals}, {@code size}, {@code out}) are ignored.
 *
 * Matching is by name (no type resolution): a library call is still counted
 * if the project itself declares a method with the same name, e.g. when it
 * overrides {@code toString()}.
 */
final class ProjectVocabulary {

    private final Set<String> fieldNames = new HashSet<>();
    private final Set<String> methodNames = new HashSet<>();
    private final Set<String> classNames = new HashSet<>();
    private final Map<String, String> methodReturnTypes = new HashMap<>();

    static ProjectVocabulary of(Collection<CompilationUnit> units) {
        ProjectVocabulary v = new ProjectVocabulary();
        for (CompilationUnit cu : units) {
            v.add(cu);
        }
        return v;
    }

    void add(CompilationUnit cu) {
        for (ClassOrInterfaceDeclaration c : cu.findAll(ClassOrInterfaceDeclaration.class)) {
            classNames.add(c.getNameAsString());
        }
        for (FieldDeclaration f : cu.findAll(FieldDeclaration.class)) {
            for (VariableDeclarator var : f.getVariables()) {
                fieldNames.add(var.getNameAsString());
            }
        }
        for (EnumConstantDeclaration e : cu.findAll(EnumConstantDeclaration.class)) {
            fieldNames.add(e.getNameAsString());
        }
        for (MethodDeclaration m : cu.findAll(MethodDeclaration.class)) {
            String name = m.getNameAsString();
            methodNames.add(name);
            String retType = simpleTypeName(m.getType().asString());
            if (retType != null && !methodReturnTypes.containsKey(name)) {
                methodReturnTypes.put(name, retType);
            }
        }
    }

    boolean isProjectField(String name) {
        return fieldNames.contains(name);
    }

    boolean isProjectMethod(String name) {
        return methodNames.contains(name);
    }

    boolean isProjectClass(String simpleName) {
        return classNames.contains(simpleName);
    }

    String returnTypeOf(String methodName) {
        return methodReturnTypes.get(methodName);
    }

    /** Strips package qualifiers, generic parameters, and array brackets to get a simple type name. */
    static String simpleTypeName(String rawType) {
        if (rawType == null || rawType.isEmpty()) return null;
        int lt = rawType.indexOf('<');
        String base = lt >= 0 ? rawType.substring(0, lt) : rawType;
        int br = base.indexOf('[');
        if (br >= 0) base = base.substring(0, br);
        base = base.trim();
        int dot = base.lastIndexOf('.');
        if (dot >= 0) base = base.substring(dot + 1);
        return base.isEmpty() ? null : base;
    }
}
