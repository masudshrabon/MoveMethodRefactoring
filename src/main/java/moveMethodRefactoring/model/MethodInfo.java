package moveMethodRefactoring.model;

import moveMethodRefactoring.text.TermBag;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * A method of the analysed system.
 *
 * bodyTerms - the method's document for contextual similarity
 *             (Algorithm 3, Line 1: used fields, invoked methods and
 *             declared local variables, tokenized and stemmed).
 * nameTerms - the terms of the method's own name; they are part of the
 *             owning class's document (Algorithm 3, Line 2).
 */
public final class MethodInfo {

    private final ClassInfo owner;
    private final String name;
    private final String signature;
    private final TermBag bodyTerms;
    private final TermBag nameTerms;
    private final boolean trivial;
    private final int selfCoupling;
    private final Map<String, Integer> classCoupling;

    public MethodInfo(ClassInfo owner, String name, String signature,
                      TermBag bodyTerms, TermBag nameTerms) {
        this(owner, name, signature, bodyTerms, nameTerms, false, 0, Collections.<String, Integer>emptyMap());
    }

    public MethodInfo(ClassInfo owner, String name, String signature,
                      TermBag bodyTerms, TermBag nameTerms,
                      boolean trivial, int selfCoupling, Map<String, Integer> classCoupling) {
        this.owner = owner;
        this.name = name;
        this.signature = signature;
        this.bodyTerms = bodyTerms;
        this.nameTerms = nameTerms;
        this.trivial = trivial;
        this.selfCoupling = selfCoupling;
        this.classCoupling = classCoupling.isEmpty()
                ? Collections.<String, Integer>emptyMap()
                : Collections.unmodifiableMap(new HashMap<>(classCoupling));
    }

    public ClassInfo getOwner()     { return owner; }
    public String getName()         { return name; }
    /** Name plus parameter types, e.g. {@code print(String, int)}; unique within a class. */
    public String getSignature()    { return signature; }
    public TermBag getBodyTerms()   { return bodyTerms; }
    public TermBag getNameTerms()   { return nameTerms; }
    public boolean isTrivial()      { return trivial; }
    public int getSelfCoupling()    { return selfCoupling; }

    /** Number of member accesses / references targeting the given class (by simple name). */
    public int couplingTo(ClassInfo target) {
        Integer count = classCoupling.get(target.getSimpleName());
        return count == null ? 0 : count;
    }

    @Override
    public String toString() {
        return owner.getQualifiedName() + "#" + signature;
    }
}
