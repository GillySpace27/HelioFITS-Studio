package org.helioviewer.jhv.app;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * HS-24 Tasks 1 and 4: every settings key the code reads or writes is registered in {@link Pref}, with
 * its type and scope, and the registry names nothing that is gone.
 *
 * <p>The keys are found in the code, never in a list kept by hand. A site is every call of
 * {@code Settings.getProperty}, {@code setProperty}, {@code isSet} and {@code peekProperty} in src/
 * (and the unqualified calls inside Settings.java itself). Its first argument is resolved statically:
 * <ul>
 * <li>a string literal, a {@code static final String} constant (same file, {@code Class.NAME} or fully
 * qualified), a {@code +} of those, or a {@code c ? A : B} of two of them, is an exact key;</li>
 * <li>a resolvable start followed by something dynamic ({@code PREFIX + id}) is a prefix, which must
 * fall under a registered prefix family;</li>
 * <li>a local {@code String x = <constant>;} earlier in the method resolves to its constant, and a
 * {@code String} parameter of the enclosing method resolves through every call of that method (in its
 * own file, and as {@code Class.method(} elsewhere), so a helper like {@code flag(String key)} is
 * covered by what its callers pass;</li>
 * <li>anything else (an array element, a method call, a loop variable) needs a marker on its line or
 * the line above: {@code // pref: <key or prefix>}, several separated by commas, each a registered key
 * or family, or {@code <prefix>*} for "one of the registered keys under this prefix". Every marker is
 * checked.</li>
 * </ul>
 * The keys of the shipped layout preset and the exact keys GlobalPreferences names (ALLOW_EXACT, NEVER,
 * PATH_KEYS, by reflection) must be registered too.
 *
 * <p>The other direction: a registered key that no site, marker, preset entry or GlobalPreferences list
 * names fails as stale, and so does a family no key falls under.
 *
 * <p>Scope agreement: SHARED keys are the ones GlobalPreferences exports by default, PATH keys the ones
 * it holds back as paths, and MACHINE and SECRET keys the ones it never exports. The two classify
 * independently, so a disagreement is a mistake in one of them. Every default (Settings' table and the
 * layout preset) must read as its registered type.
 *
 * <p>Run from the repository root. {@code -Dpref.dump=true} prints every site and how it resolved.
 * Settings is never loaded or written, and user.home points at a temporary folder before any class
 * that reads it is touched.
 */
public final class PrefRegistryCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    static final Pattern CALL = Pattern.compile("(?<![\\w.])(?:(?:org\\.helioviewer\\.jhv\\.app\\.)?Settings\\.)?"
            + "(getProperty|setProperty|isSet|peekProperty)\\(");
    static final Pattern QUALIFIED_CALL = Pattern.compile("\\b(?:org\\.helioviewer\\.jhv\\.app\\.)?Settings\\.(getProperty|setProperty|isSet|peekProperty)\\(");
    static final Pattern CONST = Pattern.compile("\\bstatic\\s+final\\s+String\\s+(\\w+)\\s*=\\s*([^;]+);");
    static final Pattern MARK = Pattern.compile("//\\s*pref:\\s*(.+?)\\s*(?://.*)?$");
    static final Pattern IDENT = Pattern.compile("(?:[A-Za-z_]\\w*\\.)*[A-Za-z_]\\w*");

    /** A resolved first argument: an exact key, a prefix (dynamic tail), or null when not resolvable. */
    record Resolved(String text, boolean prefix) {}

    /** Constants by "SimpleClass.NAME", with the raw initializer and the file it is in. */
    static final Map<String, String> constants = new HashMap<>();

    public static void main(String[] args) throws IOException {
        Path src = Path.of("src");
        if (!Files.isDirectory(src)) {
            System.out.println("SKIP: run from the repository root (no src/ here)");
            return;
        }
        // Before anything reaches Settings or Directories: their static setup looks at user.home.
        System.setProperty("user.home", Files.createTempDirectory("hfs-pref-registry").toString());
        boolean dump = Boolean.getBoolean("pref.dump");

        Map<Path, List<String>> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path p : (Iterable<Path>) walk.filter(p -> p.toString().endsWith(".java"))::iterator)
                files.put(p, Files.readAllLines(p));
        }
        for (Map.Entry<Path, List<String>> e : files.entrySet())
            texts.put(e.getKey(), String.join("\n", e.getValue()));
        for (Map.Entry<Path, List<String>> e : files.entrySet()) {
            String cls = className(e.getKey());
            Matcher m = CONST.matcher(String.join("\n", e.getValue()));
            while (m.find()) { // one declaration may hold several: A = "a", B = "b"
                String[] parts = (m.group(1) + " = " + m.group(2)).split(",\\s*(?=[A-Za-z_]\\w*\\s*=[^=])");
                for (String part : parts) {
                    int eq = part.indexOf('=');
                    constants.put(cls + "." + part.substring(0, eq).strip(), part.substring(eq + 1).strip());
                }
            }
        }

        Set<String> named = new TreeSet<>(); // every exact key or prefix the code names, for the stale check
        List<String> unresolved = new ArrayList<>();
        List<String> unregistered = new ArrayList<>();
        List<String> badMarks = new ArrayList<>();
        int sites = 0;
        for (Map.Entry<Path, List<String>> e : files.entrySet()) {
            Path file = e.getKey();
            String cls = className(file);
            boolean inSettings = cls.equals("Settings") && file.toString().replace('\\', '/').endsWith("jhv/app/Settings.java");
            List<String> lines = e.getValue();
            String text = String.join("\n", lines);
            boolean staticImport = text.contains("import static org.helioviewer.jhv.app.Settings.");
            Matcher m = (inSettings || staticImport ? CALL : QUALIFIED_CALL).matcher(text);
            while (m.find()) {
                int line = lineOf(text, m.start());
                String code = lines.get(line - 1).strip();
                if (code.startsWith("*") || code.startsWith("//") || code.startsWith("/*"))
                    continue; // in a comment
                if (inSettings && isDeclaration(text, m.start()))
                    continue;
                sites++;
                String arg = firstArg(text, m.end());
                String where = file + ":" + line;
                String mark = marker(lines, line);
                if (mark != null) {
                    for (String k : mark.split(",")) {
                        String key = k.strip();
                        boolean ok = key.endsWith("*") ? Pref.namespace(key.substring(0, key.length() - 1))
                                : Pref.lookup(key) != null || Pref.family(key) != null;
                        if (!ok)
                            badMarks.add(where + " marks '" + key + "'");
                        named.add(key.endsWith("*") ? key.substring(0, key.length() - 1) : key);
                    }
                    if (dump)
                        System.out.println("    " + where + "  " + arg + "  -> marked " + mark);
                }
                List<Resolved> rs = resolveAt(file, text, m.start(), arg, 0);
                if (rs == null && mark != null)
                    continue; // covered by its marker
                if (dump)
                    System.out.println("    " + where + "  " + arg + "  -> " + (rs == null ? "UNRESOLVED" : rs));
                if (rs == null) {
                    unresolved.add(where + "  " + arg);
                    continue;
                }
                for (Resolved r : rs) {
                    named.add(r.text);
                    boolean ok = r.prefix ? Pref.family(r.text) != null : Pref.lookup(r.text) != null;
                    if (!ok)
                        unregistered.add((r.prefix ? "prefix " : "") + r.text + " at " + where);
                }
            }
        }
        expect("found the settings call sites in src/ (" + sites + ")", sites > 300);
        for (String s : unresolved)
            System.out.println("       unresolved: " + s + "  (add // pref: <key or prefix>)");
        expect("every site's key resolves or carries a // pref: marker (" + unresolved.size() + " do not)", unresolved.isEmpty());
        for (String s : unregistered)
            System.out.println("       unregistered key " + s);
        expect("every key the code uses is registered in Pref (" + unregistered.size() + " are not)", unregistered.isEmpty());
        for (String s : badMarks)
            System.out.println("       " + s);
        expect("every // pref: marker names a registered key or prefix (" + badMarks.size() + " do not)", badMarks.isEmpty());

        // The shipped layout preset: its keys are settings keys too.
        Properties preset = new Properties();
        try (InputStream in = Files.newInputStream(Path.of("resources").resolve(Settings.LAYOUT_PRESET.substring(1)))) {
            preset.load(in);
        }
        List<String> presetMissing = new ArrayList<>();
        for (String k : preset.stringPropertyNames()) {
            named.add(k);
            if (Pref.lookup(k) == null)
                presetMissing.add(k);
        }
        expect("every key of the layout preset is registered (" + preset.size() + " keys, missing " + presetMissing + ")",
                presetMissing.isEmpty());

        // The exact keys GlobalPreferences names (what travels, what never does, what is a path) are
        // settings keys too: a name there that is registered nowhere is a typo or a key that is gone.
        List<String> gpMissing = new ArrayList<>();
        int gpKeys = 0;
        for (String field : new String[]{"ALLOW_EXACT", "NEVER", "PATH_KEYS"}) {
            for (Object k : globalPreferencesSet(field)) {
                gpKeys++;
                named.add((String) k);
                if (Pref.lookup((String) k) == null)
                    gpMissing.add(field + ": " + k);
            }
        }
        expect("every key GlobalPreferences names is registered (" + gpKeys + " keys, missing " + gpMissing + ")",
                gpKeys > 20 && gpMissing.isEmpty());

        // Stale entries: an exact key nothing names any more.
        List<String> stale = new ArrayList<>();
        for (Pref p : Pref.values())
            if (!p.family && !named.contains(p.key))
                stale.add(p.key);
        expect("no registered key is stale (" + stale + ")", stale.isEmpty());
        List<String> staleFamilies = new ArrayList<>();
        for (Pref p : Pref.values())
            if (p.family && named.stream().noneMatch(k -> k.startsWith(p.key)))
                staleFamilies.add(p.key);
        expect("no registered prefix family is stale (" + staleFamilies + ")", staleFamilies.isEmpty());

        // Keys are unique and families do not swallow exact keys silently.
        Set<String> seen = new HashSet<>();
        List<String> dup = new ArrayList<>();
        for (Pref p : Pref.values())
            if (!seen.add(p.key))
                dup.add(p.key);
        expect("every registered key is unique (" + dup + ")", dup.isEmpty());

        // Scope agrees with what GlobalPreferences carries.
        Map<String, String> disagree = new LinkedHashMap<>();
        for (Pref p : Pref.values()) {
            if (p.family)
                continue;
            GlobalPreferences.Kind k = GlobalPreferences.classify(p.key, "");
            boolean ok = switch (p.scope) {
                case SHARED -> k == GlobalPreferences.Kind.SETTING;
                case PATH -> k == GlobalPreferences.Kind.PATH;
                case MACHINE, SECRET -> k == GlobalPreferences.Kind.SKIP;
            };
            if (!ok)
                disagree.put(p.key, p.scope + " but GlobalPreferences says " + k);
        }
        for (Map.Entry<String, String> d : disagree.entrySet())
            System.out.println("       " + d.getKey() + ": " + d.getValue());
        expect("every key's scope agrees with what GlobalPreferences exports (" + disagree.size() + " disagree)", disagree.isEmpty());

        // Typed defaults parse as their type.
        List<String> badDefaults = new ArrayList<>();
        for (Pref p : Pref.values()) {
            if (p.family)
                continue;
            String v = Settings.getProperty(p.key);
            if (v != null && !p.type.accepts(v))
                badDefaults.add(p.key + "=" + v + " is not " + p.type);
        }
        expect("every default value parses as its registered type (" + badDefaults + ")", badDefaults.isEmpty());

        expect("Pref registers " + Pref.values().length + " entries", Pref.values().length > 0);
        if (failures > 0) {
            System.out.println("PrefRegistryCheck: " + failures + " failed");
            System.exit(1);
        }
        System.out.println("PrefRegistryCheck: ok");
    }

    static Set<?> globalPreferencesSet(String name) {
        try {
            java.lang.reflect.Field f = GlobalPreferences.class.getDeclaredField(name);
            f.setAccessible(true);
            return (Set<?>) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("GlobalPreferences." + name + " is not a Set any more", e);
        }
    }

    static String className(Path p) {
        String n = p.getFileName().toString();
        return n.substring(0, n.length() - 5);
    }

    static int lineOf(String text, int pos) {
        int line = 1;
        for (int i = 0; i < pos; i++)
            if (text.charAt(i) == '\n')
                line++;
        return line;
    }

    /** Inside Settings.java the methods themselves are declared with these names. */
    static boolean isDeclaration(String text, int pos) {
        int ls = text.lastIndexOf('\n', pos) + 1;
        String before = text.substring(ls, pos);
        return before.matches(".*\\b(static|void|String|boolean)\\s+$");
    }

    static String firstArg(String text, int from) {
        return args(text, from).getFirst();
    }

    /** The arguments of a call whose '(' ends just before {@code from}, comments left out. */
    static List<String> args(String text, int from) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        boolean str = false;
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (str) {
                sb.append(c);
                if (c == '\\') {
                    sb.append(text.charAt(++i));
                    continue;
                }
                if (c == '"')
                    str = false;
                continue;
            }
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                int nl = text.indexOf('\n', i);
                i = nl < 0 ? text.length() : nl;
                continue;
            }
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                i = end < 0 ? text.length() : end + 1;
                continue;
            }
            if (c == '"') {
                str = true;
                sb.append(c);
                continue;
            }
            if (depth == 0 && (c == ',' || c == ')')) {
                out.add(sb.toString().replaceAll("\\s+", " ").strip());
                sb.setLength(0);
                if (c == ')')
                    break;
                continue;
            }
            if (c == '(' || c == '[' || c == '{')
                depth++;
            if (c == ')' || c == ']' || c == '}')
                depth--;
            sb.append(c);
        }
        return out;
    }

    static final Map<Path, String> texts = new TreeMap<>();
    static final Pattern TERNARY = Pattern.compile("[^?\"]+\\?\\s*([\\w.]+|\"[^\"]*\")\\s*:\\s*([\\w.]+|\"[^\"]*\")");
    static final Pattern METHOD = Pattern.compile("(?m)^[ \\t]*(?:(?:public|private|protected|static|final|synchronized)\\s+)*"
            + "[\\w<>\\[\\], .?@]+?\\s+(?!(?:if|for|while|switch|catch|synchronized|return|new|else)\\b)(\\w+)\\s*\\(([^()]*)\\)\\s*(?:throws [^{;]*)?\\{");

    /**
     * The keys a call site's first argument can be. A literal or constant resolves directly. A local
     * {@code String x = <constant>;} earlier in the method resolves to that. A parameter of the
     * enclosing method resolves through every call of that method (in its own file, and as
     * {@code Class.method(} elsewhere), one level at a time. Null when any path cannot be resolved.
     */
    static List<Resolved> resolveAt(Path file, String text, int pos, String arg, int depth) {
        String cls = className(file);
        Matcher ternary = TERNARY.matcher(arg);
        if (ternary.matches()) {
            Resolved a = resolve(ternary.group(1), cls, 0), b = resolve(ternary.group(2), cls, 0);
            return a == null || b == null || a.prefix || b.prefix ? null : List.of(a, b);
        }
        Resolved direct = resolve(arg, cls, 0);
        if (direct != null)
            return direct.prefix && direct.text.isEmpty() ? null : List.of(direct);
        if (depth > 4 || !arg.matches("\\w+"))
            return null;
        // The enclosing method: the last declaration before the site.
        Matcher md = METHOD.matcher(text);
        int declStart = -1, declEnd = -1;
        String name = null, params = null;
        while (md.find() && md.start() < pos) {
            declStart = md.start();
            declEnd = md.end();
            name = md.group(1);
            params = md.group(2);
        }
        if (name == null)
            return null;
        // A local assigned once from something resolvable.
        String body = text.substring(declEnd, pos);
        Matcher local = Pattern.compile("\\bString\\s+" + arg + "\\s*=\\s*([^;]+);").matcher(body);
        if (local.find()) {
            if (Pattern.compile("(?<![\\w.])" + arg + "\\s*[+]?=(?!=)").matcher(body.substring(local.end())).find())
                return null; // reassigned before the call: needs a marker
            Resolved r = resolve(local.group(1).strip(), cls, 0);
            return r == null || (r.prefix && r.text.isEmpty()) ? null : List.of(r);
        }
        int index = -1;
        String[] ps = params.split(",");
        for (int i = 0; i < ps.length; i++)
            if (ps[i].strip().matches("(?:final\\s+)?(?:@\\w+\\s+)?String\\s+" + arg))
                index = i;
        if (index < 0)
            return null;
        List<Resolved> out = new ArrayList<>();
        int callers = 0;
        Pattern own = Pattern.compile("(?<![\\w.])" + name + "\\(");
        Pattern qualified = Pattern.compile("\\b" + cls + "\\." + name + "\\(");
        for (Map.Entry<Path, String> e : texts.entrySet()) {
            boolean same = e.getKey().equals(file);
            Matcher c = (same ? own : qualified).matcher(e.getValue());
            while (c.find()) {
                if (same && c.start() >= declStart && c.start() < declEnd)
                    continue; // the declaration itself
                if (same) {
                    int ls = e.getValue().lastIndexOf('\n', c.start()) + 1;
                    String lineStart = e.getValue().substring(ls, c.start()).strip();
                    if (lineStart.startsWith("*") || lineStart.startsWith("//"))
                        continue;
                }
                List<String> a = args(e.getValue(), c.end());
                if (a.size() <= index)
                    continue; // an overload with fewer arguments
                callers++;
                List<Resolved> r = resolveAt(e.getKey(), e.getValue(), c.start(), a.get(index), depth + 1);
                if (r == null)
                    return null;
                out.addAll(r);
            }
        }
        return callers == 0 ? null : out;
    }

    static String marker(List<String> lines, int line) {
        for (int l = line; l >= Math.max(1, line - 1); l--) {
            Matcher m = MARK.matcher(lines.get(l - 1));
            if (m.find())
                return m.group(1);
        }
        return null;
    }

    /** Split on top-level '+', outside strings and brackets. */
    static List<String> terms(String expr) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        boolean str = false;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < expr.length(); i++) {
            char c = expr.charAt(i);
            if (str) {
                sb.append(c);
                if (c == '\\')
                    sb.append(expr.charAt(++i));
                else if (c == '"')
                    str = false;
                continue;
            }
            if (c == '"')
                str = true;
            if (c == '(' || c == '[')
                depth++;
            if (c == ')' || c == ']')
                depth--;
            if (c == '+' && depth == 0) {
                out.add(sb.toString().strip());
                sb.setLength(0);
                continue;
            }
            sb.append(c);
        }
        out.add(sb.toString().strip());
        return out;
    }

    /** Resolve an expression in the context of class {@code cls}; null when its start is not static text. */
    static Resolved resolve(String expr, String cls, int depth) {
        if (depth > 8)
            return null;
        StringBuilder sb = new StringBuilder();
        for (String t : terms(expr)) {
            String piece = term(t, cls, depth);
            if (piece == null) // dynamic from here on
                return sb.isEmpty() ? null : new Resolved(sb.toString(), true);
            sb.append(piece);
        }
        return new Resolved(sb.toString(), false);
    }

    /** One term as text, or null when it is not a literal or a resolvable constant. */
    static String term(String t, String cls, int depth) {
        if (t.startsWith("\"") && t.endsWith("\"") && t.length() >= 2)
            return t.substring(1, t.length() - 1);
        if (!IDENT.matcher(t).matches())
            return null;
        String[] parts = t.split("\\.");
        String key = parts.length == 1 ? cls + "." + parts[0] : parts[parts.length - 2] + "." + parts[parts.length - 1];
        String init = constants.get(key);
        if (init == null)
            return null;
        String owner = key.substring(0, key.indexOf('.'));
        Resolved r = resolve(init, owner, depth + 1);
        return r == null || r.prefix ? null : r.text;
    }
}
