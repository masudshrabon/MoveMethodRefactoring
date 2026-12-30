#!/usr/bin/env python3
"""Misplaced-method experiment for MoveMethodRefactoring, in one file.

Clones the latest Maven and JMeter, moves 150 methods per project into wrong
classes (3 batches of 50), runs the tool, and writes CSV results.

Needs: Python 3.8+, Git, and a JDK (java and javac on PATH), version 11 or later.

  python run_injection.py                      # clone everything and run
  python run_injection.py --jar D:\\path\\MoveMethodRefactoring.jar
  python run_injection.py --tool D:\\path\\repo   # test your local tool code
  python run_injection.py --tool-args=--margin=0.1
  python run_injection.py --tool-cp "target/classes;libs/*"   # tool with extra JARs
"""
import argparse, collections, csv, hashlib, os, random, re, shutil, stat, subprocess, sys, tempfile, time
from pathlib import Path

TOOL_URL = "https://github.com/masudshrabon/MoveMethodRefactoring"
PROJECTS = {"maven": "https://github.com/apache/maven", "jmeter": "https://github.com/apache/jmeter"}

# Java helper: lists classes and methods so that they can be moved safely.
DUMP_JAVA = r'''
import com.github.javaparser.*;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import java.io.PrintStream;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

public class Dump {
    static String refs(MethodDeclaration m, Set<String> fields, Set<String> methods) {
        Set<String> local = new HashSet<>();
        m.findAll(Parameter.class).forEach(x -> local.add(x.getNameAsString()));
        m.findAll(VariableDeclarator.class).forEach(x -> local.add(x.getNameAsString()));
        List<String> out = new ArrayList<>();
        m.getBody().ifPresent(b -> {
            b.findAll(NameExpr.class).forEach(e -> {
                if (fields.contains(e.getNameAsString()) && !local.contains(e.getNameAsString()))
                    out.add(e.getBegin().get().line + ":" + e.getBegin().get().column + ":0"); });
            b.findAll(MethodCallExpr.class).forEach(e -> {
                if (!e.getScope().isPresent() && methods.contains(e.getNameAsString())
                        && !e.getNameAsString().equals(m.getNameAsString()))
                    out.add(e.getBegin().get().line + ":" + e.getBegin().get().column + ":0"); });
            b.findAll(ThisExpr.class).forEach(e -> {
                Object p = e.getParentNode().orElse(null);
                if (p instanceof FieldAccessExpr
                        || p instanceof MethodCallExpr && ((MethodCallExpr) p).getScope().orElse(null) == e)
                    out.add(e.getBegin().get().line + ":" + e.getBegin().get().column + ":4"); });
        });
        return String.join(",", out);
    }

    public static void main(String[] args) throws Exception {
        PrintStream o = new PrintStream(System.out, true, "UTF-8");
        JavaParser p = new JavaParser(new ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE).setAttributeComments(false));
        Path root = Paths.get(args[0]);
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(f -> f.toString().endsWith(".java") && Files.isRegularFile(f))
                     .sorted().collect(Collectors.toList());
        }
        for (Path f : files) {
            com.github.javaparser.ast.CompilationUnit cu;
            try {
                ParseResult<com.github.javaparser.ast.CompilationUnit> r = p.parse(f);
                if (!r.isSuccessful()) continue;
                cu = r.getResult().get();
            } catch (Exception e) { continue; }
            for (TypeDeclaration<?> t : cu.getTypes()) {
                if (!(t instanceof ClassOrInterfaceDeclaration)) continue;
                ClassOrInterfaceDeclaration c = (ClassOrInterfaceDeclaration) t;
                String cls = c.getFullyQualifiedName().orElse(c.getNameAsString());
                o.println(String.join("\t", "C", cls, root.relativize(f).toString().replace('\\', '/'),
                    "" + c.isInterface(), "" + c.getEnd().get().line, "" + c.getEnd().get().column));
                Set<String> fields = new HashSet<>(), methods = new HashSet<>();
                c.getFields().forEach(x -> x.getVariables().forEach(v -> fields.add(v.getNameAsString())));
                c.getMethods().forEach(m -> methods.add(m.getNameAsString()));
                for (MethodDeclaration m : c.getMethods()) {
                    String n = m.getNameAsString(), r = refs(m, fields, methods);
                    boolean ok = !r.isEmpty() && !n.matches("(get|set|is)([A-Z].*)?") && !n.equals("main")
                        && !m.getAnnotationByName("Override").isPresent();
                    o.println(String.join("\t", "M", cls, m.getSignature().asString(), n,
                        "" + m.getBegin().get().line, "" + m.getEnd().get().line,
                        "" + m.getBegin().get().column, "" + m.getEnd().get().column, "" + ok, r));
                }
            }
        }
    }
}
'''


def run(cmd, **kw):
    p = subprocess.run([str(c) for c in cmd], capture_output=True, encoding="utf-8", errors="replace", **kw)
    if p.returncode:
        sys.exit("Command failed: %s\n%s" % (" ".join(map(str, cmd)), (p.stderr or p.stdout)[-3000:]))
    return p.stdout


def clone(url, dest):
    if not dest.exists():
        print("Cloning", url)
        run(["git", "-c", "core.longpaths=true", "clone", "--quiet", "--depth", "1", url, dest])
    return run(["git", "-C", dest, "rev-parse", "--short", "HEAD"]).strip()


def remove_tree(path):
    def force(func, p, _):  # Windows: clear read-only flags
        os.chmod(p, stat.S_IWRITE)
        func(p)
    shutil.rmtree(path, onerror=force)


def read_lines(path):
    with open(path, encoding="utf-8", errors="surrogateescape", newline="") as f:
        return re.findall(r"[^\r\n]*(?:\r\n|\r|\n)|[^\r\n]+$", f.read())


def write_lines(path, lines):
    with open(path, "w", encoding="utf-8", errors="surrogateescape", newline="") as f:
        f.write("".join(lines))


def write_csv(path, rows):
    with open(path, "w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0]))
        w.writeheader()
        w.writerows(rows)


def build_tool(tool, work):
    jar = tool / "MoveMethodRefactoring.jar"  # used only as the JavaParser library
    out = work / "tool_classes"
    if out.exists():
        remove_tree(out)
    out.mkdir(parents=True)
    sources = list((tool / "src" / "main" / "java").rglob("*.java"))
    run(["javac", "-encoding", "UTF-8", "-nowarn", "-cp", jar, "-d", out] + sources)
    return os.pathsep.join([str(out), str(jar)]), jar


def dump(dump_cp, root):
    out = run(["java", "-Xmx2g", "-cp", dump_cp, "Dump", root])
    classes, methods, duplicates, keep = {}, [], set(), False
    for line in out.splitlines():
        p = line.split("\t")
        if p[0] == "C":
            keep = p[1] not in classes
            if keep:
                classes[p[1]] = dict(file=p[2], interface=p[3] == "true", end=int(p[4]),
                                     endcol=int(p[5]), names=set())
            else:
                duplicates.add(p[1])
        elif p[0] == "M" and keep:
            classes[p[1]]["names"].add(p[3])
            methods.append(dict(cls=p[1], sig=p[2], name=p[3], begin=int(p[4]), end=int(p[5]),
                                bcol=int(p[6]), ecol=int(p[7]), ok=p[8] == "true",
                                refs=[tuple(map(int, x.split(":"))) for x in p[9].split(",") if x]))
    return classes, methods, duplicates


def is_test(cls, path):
    folders = path.split("/")[:-1]
    name = cls.split(".")[-1]
    return (any(d.lower() in ("test", "tests", "it", "its", "testfixtures") for d in folders)
            or name.startswith("Test") or re.search(r"(Test|Tests|TestCase|IT)$", name) is not None)


def choose_moves(root, classes, methods, duplicates, batch, seed):
    usable = {c: i for c, i in classes.items()
              if not i["interface"] and c not in duplicates and not is_test(c, i["file"])}
    overloads = collections.Counter((m["cls"], m["name"]) for m in methods)
    cache = {}

    def own_lines(m):
        f = usable[m["cls"]]["file"]
        if f not in cache:
            cache[f] = read_lines(root / f)
        lines = cache[f]
        return (not lines[m["begin"] - 1][:m["bcol"] - 1].strip()
                and not lines[m["end"] - 1][m["ecol"]:].strip())

    eligible = [m for m in methods if m["ok"] and m["cls"] in usable
                and overloads[(m["cls"], m["name"])] == 1 and own_lines(m)]
    rng = random.Random(seed)
    rng.shuffle(eligible)
    names_of_classes = sorted(usable)
    moves, sources, targets, names = [], set(), set(), set()
    for m in eligible:
        if len(moves) == batch:
            break
        if m["cls"] in sources or m["cls"] in targets or m["name"] in names:
            continue
        options = [c for c in names_of_classes
                   if c not in sources and c != m["cls"] and m["name"] not in usable[c]["names"]
                   and usable[c]["file"] != usable[m["cls"]]["file"]]
        if not options:
            continue
        target = rng.choice(options)
        moves.append((m, target))
        sources.add(m["cls"])
        targets.add(target)
        names.add(m["name"])
    return moves


def apply_moves(original, copy, classes, moves):
    edits = collections.defaultdict(list)  # file -> (line, column, lines removed, inserted text)
    for m, target in moves:
        source_file, target_file = classes[m["cls"]]["file"], classes[target]["file"]
        lines = read_lines(original / source_file)
        owner = m["cls"].split(".")[-1]
        # Qualify references to the old class, as real misplaced code would have to.
        for line, col, skip in sorted(m["refs"], reverse=True):
            x = lines[line - 1]
            lines[line - 1] = x[:col - 1] + (owner if skip else owner + ".") + x[col - 1 + skip:]
        block = "".join(lines[m["begin"] - 1:m["end"]])
        edits[source_file].append((m["begin"] - 1, 0, m["end"] - m["begin"] + 1, ""))
        end = classes[target]
        edits[target_file].append((end["end"] - 1, end["endcol"] - 1, 0, "\n" + block))
    for f, changes in edits.items():
        lines = read_lines(original / f)
        for line, col, removed, text in sorted(changes, reverse=True):
            if removed:
                del lines[line:line + removed]
            else:
                lines[line] = lines[line][:col] + text + lines[line][col:]
        write_lines(copy / f, lines)


def run_tool(launch, root, out, extra, heap):
    start = time.time()
    log = run(["java", "-Xmx" + heap, "-Dfile.encoding=UTF-8"] + launch + [root, out] + extra)
    with open(out, encoding="utf-8-sig", newline="") as f:
        rows = list(csv.DictReader(f))
    return rows, log, time.time() - start


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--work", default="injection_work", help="folder for clones and results")
    ap.add_argument("--tool", help="local tool repository (default: clone from GitHub)")
    ap.add_argument("--jar", help="run this JAR instead of building the tool from source")
    ap.add_argument("--tool-cp", help="ready-built class path of the tool, including its libraries")
    ap.add_argument("--tool-args", action="append", default=[], help="option passed to the tool")
    ap.add_argument("--total", type=int, default=150, help="methods moved per project")
    ap.add_argument("--batch", type=int, default=50, help="methods moved per run")
    ap.add_argument("--heap", default="3g")
    args = ap.parse_args()
    for exe in ("git", "java", "javac"):
        if not shutil.which(exe):
            sys.exit(exe + " was not found on PATH")
    csv.field_size_limit(10 ** 9)
    work = Path(args.work).resolve()
    work.mkdir(parents=True, exist_ok=True)
    results = work / "results"
    results.mkdir(exist_ok=True)

    if args.jar:
        jar = Path(args.jar).resolve()
        if not jar.is_file():
            sys.exit("JAR not found: %s" % jar)
        tool_version = "jar: %s (sha256 %s)" % (jar.name, hashlib.sha256(jar.read_bytes()).hexdigest()[:12])
    elif args.tool:
        tool = Path(args.tool).resolve()
        tool_version = "local: " + str(tool)
    else:
        tool = work / "tool"
        tool_version = clone(TOOL_URL, tool)
    if args.jar:
        launch = ["-jar", str(jar)]
        # Fail early, before the long clones, if this Java cannot run the JAR.
        p = subprocess.run(["java"] + launch, capture_output=True, text=True, errors="replace")
        if "UnsupportedClassVersionError" in p.stderr:
            sys.exit("This JAR needs a newer Java (the repository's JAR needs JDK 23 or later).")
    elif args.tool_cp:
        launch = ["-cp", args.tool_cp, "moveMethodRefactoring.Main"]
        jar = tool / "MoveMethodRefactoring.jar"
    else:
        tool_cp, jar = build_tool(tool, work)
        launch = ["-cp", tool_cp, "moveMethodRefactoring.Main"]
    helper = work / "helper"
    helper.mkdir(exist_ok=True)
    (helper / "Dump.java").write_text(DUMP_JAVA, encoding="utf-8")
    run(["javac", "-encoding", "UTF-8", "-cp", jar, "-d", helper, helper / "Dump.java"])
    dump_cp = os.pathsep.join([str(helper), str(jar)])

    everything, summary = [], []
    for name, url in PROJECTS.items():
        root = work / name
        commit = clone(url, root)
        print("\n== %s (commit %s): reading source" % (name, commit))
        classes, methods, duplicates = dump(dump_cp, root)
        base, _, _ = run_tool(launch, root, results / (name + "_unmodified.csv"), args.tool_args, args.heap)
        rows, batch_no, remaining = [], 0, args.total
        while remaining > 0:
            batch_no += 1
            moves = choose_moves(root, classes, methods, duplicates, min(args.batch, remaining), batch_no)
            if not moves:
                sys.exit("No eligible methods found in " + name)
            with tempfile.TemporaryDirectory(dir=str(work)) as tmp:
                copy = Path(tmp) / "p"
                shutil.copytree(root, copy, symlinks=True, ignore=shutil.ignore_patterns(".git"))
                apply_moves(root, copy, classes, moves)
                out = results / ("%s_batch%d_tool_output.csv" % (name, batch_no))
                found_rows, log, seconds = run_tool(launch, copy, out, args.tool_args, args.heap)
            found = {(r["Source Class"], r["Method"]): r for r in found_rows}
            skipped = sum(line.startswith("Skipped") for line in log.splitlines())
            print("   batch %d: moved %d, tool took %.0f s, %d skip messages"
                  % (batch_no, len(moves), seconds, skipped))
            for m, target in moves:
                r = found.get((target, m["sig"]))
                cands = [c.rsplit("=", 1)[0].strip() for c in r["All Candidates"].split("; ")] if r else []
                top = r["Recommended Class"] if r else ""
                rows.append(collections.OrderedDict(
                    project=name, batch=batch_no, method=m["sig"], original_class=m["cls"], moved_to=target,
                    detected="yes" if r else "no", suggested_class=top,
                    original_is_top_suggestion="yes" if top == m["cls"] else "no",
                    original_in_candidates="yes" if m["cls"] in cands else "no",
                    original_position=cands.index(m["cls"]) + 1 if m["cls"] in cands else "",
                    candidate_count=len(cands), all_candidates="; ".join(cands)))
            remaining -= len(moves)
        write_csv(results / (name + "_injected_methods.csv"), rows)
        everything += rows
        n = len(rows)
        counts = [sum(r[k] == "yes" for r in rows)
                  for k in ("detected", "original_is_top_suggestion", "original_in_candidates")]
        summary.append(collections.OrderedDict(
            project=name, commit=commit, tool=tool_version, options=" ".join(args.tool_args),
            unmodified_suggestions=len(base), injected=n,
            detected=counts[0], detected_percent=round(100 * counts[0] / n, 1),
            original_top=counts[1], recall_top1_percent=round(100 * counts[1] / n, 1),
            original_in_candidates=counts[2], in_candidates_percent=round(100 * counts[2] / n, 1)))

    write_csv(results / "all_injected_methods.csv", everything)
    write_csv(results / "summary.csv", summary)
    print("\n%-8s %8s %9s %12s %15s" % ("project", "injected", "detected", "top (recall)", "in candidates"))
    for s in summary:
        print("%-8s %8d %8s%% %11s%% %14s%%" % (s["project"], s["injected"], s["detected_percent"],
              s["recall_top1_percent"], s["in_candidates_percent"]))
    print("\nResults are in", results)


if __name__ == "__main__":
    main()
