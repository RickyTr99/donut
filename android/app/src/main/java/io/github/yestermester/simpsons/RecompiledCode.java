package io.github.yestermester.simpsons;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Prepares the C++ the recompiler wrote for the compiler. Plain Java, so it also runs on a computer:
 * java RecompiledCode.java BASE EXTRA RECOMPILE_DIR HOOKS OUT
 *
 * BASE is the game with the known function starts. EXTRA is the same game with the starts only reached through
 * pointers added: declaring those in BASE would cut the functions around them, so only the new ones are taken.
 */
final class RecompiledCode {
    private static final String DEFINE = "DEFINE_REX_FUNC(";
    private static final String[] LOCALS = {"ctr", "xer", "reserved", "cr0", "cr1", "cr2", "cr3", "cr4", "cr5", "cr6", "cr7"};
    private static final int EXTRA_UNIT_LINES = 60000;

    private final Map<String, List<String>> patches = new HashMap<>();
    private final Set<String> hooks;
    private final Set<String> applied = ConcurrentHashMap.newKeySet();

    RecompiledCode(Path patchFile, Path hookFile) throws IOException {
        List<String> patch = null;
        for (String line : Files.readAllLines(patchFile)) {
            if (line.startsWith("@ ")) patches.put(line.split(" ")[1], patch = new ArrayList<>());
            if (patch != null) patch.add(line);
        }
        hooks = new HashSet<>(Files.readAllLines(hookFile));
    }

    /** Writes game.h and the units into out; returns the units, largest first. */
    List<Path> write(Path base, Path extra, Path out, ExecutorService pool) throws Exception {
        Files.createDirectories(out);
        Set<String> known = ConcurrentHashMap.newKeySet();
        List<Future<Path>> units = new ArrayList<>();
        for (Path unit : units(base)) units.add(pool.submit(() -> {
            StringBuilder text = new StringBuilder((int) Files.size(unit));
            functions(unit, (name, lines) -> { known.add(name); function(name, lines, text); });
            return save(out.resolve(unit.getFileName()), text);
        }));
        List<Path> written = new ArrayList<>();
        for (Future<Path> unit : units) written.add(unit.get());

        List<String> added = new ArrayList<>();
        StringBuilder[] text = {new StringBuilder()};
        int[] lineCount = {0};
        for (Path unit : units(extra)) functions(unit, (name, lines) -> {
            if (known.contains(name)) return;
            added.add(name);
            function(name, lines, text[0]);
            lineCount[0] += lines.size();
            if (lineCount[0] >= EXTRA_UNIT_LINES) {
                written.add(save(out.resolve("extra." + written.size() + ".cpp"), text[0]));
                text[0] = new StringBuilder();
                lineCount[0] = 0;
            }
        });
        written.add(save(out.resolve("extra." + written.size() + ".cpp"), text[0]));
        if (!applied.equals(patches.keySet())) {
            Set<String> missing = new TreeSet<>(patches.keySet());
            missing.removeAll(applied);
            throw new IOException("Functions to patch not found: " + missing);
        }

        header(base, added, out.resolve("game.h"));
        table(base, added, out.resolve("table.cpp"));
        Map<Path, Long> size = new HashMap<>();
        for (Path unit : written) size.put(unit, Files.size(unit));
        written.sort((a, b) -> Long.compare(size.get(b), size.get(a)));
        written.add(out.resolve("table.cpp"));
        return written;
    }

    private static List<Path> units(Path dir) throws IOException {
        List<Path> units = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*_recomp.*.cpp")) { for (Path file : files) units.add(file); }
        if (units.isEmpty()) throw new IOException("No generated code in " + dir);
        units.sort(Comparator.comparingInt(p -> Integer.parseInt(p.getFileName().toString().split("\\.")[1])));
        return units;
    }

    private interface Function { void accept(String name, List<String> lines) throws IOException; }

    /** Every function of a unit, from its DEFINE_REX_FUNC line to the closing brace. */
    private static void functions(Path unit, Function each) throws IOException {
        try (BufferedReader in = Files.newBufferedReader(unit)) {
            for (String line; (line = in.readLine()) != null; ) {
                if (!line.startsWith(DEFINE)) continue;
                String name = line.substring(DEFINE.length(), line.indexOf(')'));
                List<String> lines = new ArrayList<>();
                while (line != null && !line.equals("}")) { lines.add(line); line = in.readLine(); }
                if (line == null) throw new IOException("Unfinished function " + name + " in " + unit);
                lines.add(line);
                each.accept(name, lines);
            }
        }
    }

    private void function(String name, List<String> lines, StringBuilder out) throws IOException {
        List<String> patch = patches.get(name);
        if (patch != null) { lines = patched(name, lines, patch); applied.add(name); }
        // Functions the app replaces keep a weak public name; the others are called directly, so they can be inlined.
        out.append(direct(name) ? "REX_EXTERN(__imp__" + name + ") {\n" : DEFINE + name + ") {\n");
        StringBuilder body = new StringBuilder();
        boolean[] used = new boolean[LOCALS.length];
        for (String line : lines.subList(1, lines.size())) if (!comment(line)) { rewrite(line, body, used); body.append('\n'); }
        // Condition fields, CTR, XER and the reservation never carry a value across calls: locals let the compiler keep
        // them in registers.
        for (int i = 0; i < LOCALS.length; i++) if (used[i])
            out.append(i == 1 ? "PPCXERRegister " : i > 2 ? "PPCCRRegister " : "PPCRegister ").append(LOCALS[i]).append("{};\n");
        out.append(body).append('\n');
    }

    private static boolean comment(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) <= ' ') i++;
        return i == line.length() || line.startsWith("//", i);
    }

    /** "- line count" replaces lines, "+ line" inserts after one, "$line" in the new text stands for an original line. */
    private static List<String> patched(String name, List<String> lines, List<String> patch) throws IOException {
        if (lines.size() != Integer.parseInt(patch.get(0).split(" ")[2]))
            throw new IOException(name + " has " + lines.size() + " lines: these patches are for another version of the game");
        List<String> out = new ArrayList<>();
        int next = 0;  // lines copied or dropped so far
        for (String line : patch.subList(1, patch.size())) {
            boolean replace = line.startsWith("- ");
            if (replace || line.startsWith("+ ")) {
                String[] op = line.split(" ");
                int upTo = Integer.parseInt(op[1]) - (replace ? 1 : 0);
                while (next < upTo) out.add(lines.get(next++));
                if (replace) next += Integer.parseInt(op[2]);
            } else {
                int at = line.indexOf('$');
                out.add(at < 0 ? line : line.substring(0, at) + lines.get(Integer.parseInt(line.substring(at + 1)) - 1).trim());
            }
        }
        while (next < lines.size()) out.add(lines.get(next++));
        return out;
    }

    private static boolean word(char c) { return c == '_' || c >= '0' && c <= '9' || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z'; }

    private boolean direct(String name) {
        return (name.startsWith("sub_") || name.startsWith("__save") || name.startsWith("__rest")) && !hooks.contains(name);
    }

    private void rewrite(String line, StringBuilder out, boolean[] used) {
        int n = line.length(), copied = 0;
        boolean quoted = false;
        for (int i = 0; i < n; ) {
            char c = line.charAt(i);
            if (c == '"') quoted = !quoted;
            if (quoted || !word(c)) { i++; continue; }
            int end = i + 1;
            while (end < n && word(line.charAt(end))) end++;
            if (end - i == 3 && end < n && line.charAt(end) == '.' && line.startsWith("ctx", i)) {
                int last = end + 1;
                while (last < n && word(line.charAt(last))) last++;
                String field = line.substring(end + 1, last);
                char first = field.isEmpty() ? 0 : field.charAt(0);
                if (first == 'c' || first == 'x' || first == 'r') for (int k = 0; k < LOCALS.length; k++) if (LOCALS[k].equals(field)) {
                    used[k] = true;
                    out.append(line, copied, i);
                    copied = end + 1;
                    break;
                }
                end = last;
            } else if (end < n && line.charAt(end) == '(' && (c == 's' || c == '_') && direct(line.substring(i, end))) {
                out.append(line, copied, i).append("__imp__");
                copied = i;
            }
            i = end;
        }
        out.append(line, copied, n);
    }

    /** The declarations of the generated header, once for every unit: it is compiled ahead. */
    private void header(Path base, List<String> added, Path out) throws IOException {
        StringBuilder text = new StringBuilder();
        List<String> names = new ArrayList<>();
        for (String line : Files.readAllLines(base.resolve("simpsons_init.h"))) {
            if (line.startsWith("DECLARE_REX_FUNC(")) names.add(line.substring(17, line.indexOf(')')));
            else text.append(line).append('\n');
        }
        names.addAll(added);
        text.append("#include \"game_patches.h\"\n");
        for (String name : names)
            text.append(direct(name) ? "REX_EXTERN(__imp__" : "DECLARE_REX_FUNC(").append(name).append(");\n");
        save(out, text);
    }

    private void table(Path base, List<String> added, Path out) throws IOException {
        StringBuilder text = new StringBuilder();
        for (String line : Files.readAllLines(base.resolve("simpsons_init.cpp"))) {
            if (line.startsWith("#include")) continue;
            if (line.contains("{ 0, nullptr }"))
                for (String name : added) text.append("{ 0x").append(name.substring(4)).append(", ").append(call(name)).append(" },\n");
            int comma = line.startsWith("\t{ 0x") ? line.indexOf(", ") : -1;
            if (comma < 0) text.append(line).append('\n');
            else text.append(line, 0, comma + 2).append(call(line.substring(comma + 2, line.indexOf(' ', comma + 2)))).append(" },\n");
        }
        save(out, text);
    }

    private String call(String name) { return direct(name) ? "__imp__" + name : name; }

    private static Path save(Path file, StringBuilder text) throws IOException {
        try (Writer out = new OutputStreamWriter(Files.newOutputStream(file), StandardCharsets.UTF_8)) { out.append(text); }
        return file;
    }

    public static void main(String[] args) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors());
        try {
            Path rules = Paths.get(args[2]);
            List<Path> units = new RecompiledCode(rules.resolve("patches.txt"), Paths.get(args[3]))
                    .write(Paths.get(args[0]), Paths.get(args[1]), Paths.get(args[4]), pool);
            System.out.println(units.size() + " units");
        } finally { pool.shutdown(); }
    }
}
