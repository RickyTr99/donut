package io.github.yestermester.simpsons;

import android.app.ActivityManager;
import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Builds libmain.so on the device, from the player's own copy of the game: the recompiler turns default.xex into C++,
 * clang compiles it and lld links it with game.o, the part written by hand. The result never leaves the app's storage.
 */
final class GameBuilder {
    interface Progress {
        void checkCancelled() throws IOException;
        void update(int percent);
    }

    // The only edition the patches and the added functions are for.
    private static final String GAME_SHA256 = "cd477e4dfd8ef35aeb380790de90ab52130a118dc342e0650f32cc09f2c29704";
    private static final String TARGET = "--target=aarch64-linux-android29";

    private final Context context;
    private final Progress progress;
    private final File work, tools;

    GameBuilder(Context context, Progress progress) {
        this.context = context;
        this.progress = progress;
        work = new File(context.getFilesDir(), "build");
        tools = new File(context.getApplicationInfo().nativeLibraryDir);
    }

    static File library(Context context) { return new File(context.getFilesDir(), "engine/libmain.so"); }
    private static File stamp(Context context) { return new File(context.getFilesDir(), "engine/version"); }

    /** Whether the library was built by this version of the app. */
    static boolean ready(Context context) {
        try {
            return library(context).isFile() && read(stamp(context)).equals(version(context));
        } catch (IOException error) { return false; }
    }

    private static String version(Context context) throws IOException {
        try (InputStream in = context.getAssets().open("builder.version")) { return text(in); }
    }

    void build(File game) throws Exception {
        File xex = null;
        File[] files = game.listFiles();
        if (files != null) for (File file : files) if (file.getName().equalsIgnoreCase("default.xex")) xex = file;
        if (xex == null) throw new IOException(context.getString(R.string.not_ready));
        if (!sha256(xex).equals(GAME_SHA256)) throw new IOException(context.getString(R.string.other_edition));
        delete(work);
        if (work.getParentFile().getUsableSpace() < 1_500_000_000L) throw new IOException(context.getString(R.string.build_space));
        try {
            unpack();
            progress.update(4);
            build(xex.getAbsolutePath());
        } finally {
            delete(work);
        }
    }

    private void build(String xex) throws Exception {
        int jobs = jobs();
        ExecutorService pool = Executors.newFixedThreadPool(jobs);
        try {
            // 1. The game as C++, twice (see RecompiledCode).
            List<Future<?>> steps = new ArrayList<>();
            for (String pass : new String[]{"base", "extra"}) steps.add(pool.submit(() -> { recompile(pass, xex); return null; }));
            await(steps, 4, 18);

            File code = new File(work, "code");
            Path rules = new File(work, "recompile").toPath();
            List<Path> units = new RecompiledCode(rules.resolve("patches.txt"), rules.resolve("hooks.txt"))
                    .write(new File(work, "base").toPath(), new File(work, "extra").toPath(), code.toPath(), pool);
            delete(new File(work, "base"));
            delete(new File(work, "extra"));
            progress.update(20);

            // 2. The objects.
            File header = new File(work, "game.pch"), objects = new File(work, "objects");
            compile("-x", "c++-header", new File(code, "game.h").getPath(), "-o", header.getPath());
            if (!objects.mkdir()) throw new IOException("Cannot create " + objects);
            List<String> link = new ArrayList<>();
            steps.clear();
            for (Path unit : units) {
                String object = new File(objects, unit.getFileName() + ".o").getPath();
                link.add(object);
                steps.add(pool.submit(() -> {
                    compile("-include-pch", header.getPath(), "-c", unit.toString(), "-o", object);
                    return null;
                }));
            }
            await(steps, 22, 97);
            link(link);
            progress.update(100);
        } finally {
            pool.shutdownNow();  // the interruption also ends the programs (see run)
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    /** One clang per core, but no more than the memory can hold: each takes up to 700 MB. */
    private int jobs() {
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        context.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        return (int) Math.max(2, Math.min(Runtime.getRuntime().availableProcessors(), memory.totalMem / 1_200_000_000L));
    }

    private void await(List<Future<?>> steps, int from, int to) throws Exception {
        for (int done = 0; done < steps.size(); Thread.sleep(200)) {
            progress.checkCancelled();
            done = 0;
            for (Future<?> step : steps) if (step.isDone()) {
                try { step.get(); }
                catch (ExecutionException error) { throw error.getCause() instanceof Exception ? (Exception) error.getCause() : error; }
                done++;
            }
            progress.update(from + (to - from) * done / steps.size());
        }
    }

    private void recompile(String pass, String xex) throws Exception {
        File dir = new File(work, "project-" + pass);
        if (!dir.mkdir()) throw new IOException("Cannot create " + dir);
        Files.write(new File(dir, "game.toml").toPath(), ("[project]\nname = \"simpsons\"\nsdk_version = \"0.8.0\"\n"
                + "[entrypoint]\nfile_path = \"" + xex + "\"\nout_directory_path = \"../" + pass + "\"\n"
                + "includes = [\"../recompile/" + pass + ".toml\"]\n").getBytes(StandardCharsets.UTF_8));
        run(dir, "librexglue_tool.so", "codegen", "game.toml");
    }

    private void compile(String... arguments) throws Exception {
        List<String> command = new ArrayList<>(Arrays.asList("--driver-mode=g++", TARGET, "-std=c++23", "-O2", "-fPIC",
                "-fvisibility=hidden", "-fno-strict-aliasing", "-ffp-model=strict", "-fno-char8_t", "-DNDEBUG",
                "-DREX_PLATFORM_LINUX=1", "-w", "-nostdinc", "-isystem", "sys/c++/v1", "-isystem", "clang",
                "-isystem", "sys/aarch64-linux-android", "-isystem", "sys", "-Iinc"));
        command.addAll(Arrays.asList(arguments));
        run(work, "libclang_tool.so", command.toArray(new String[0]));
    }

    private void link(List<String> objects) throws Exception {
        File library = library(context), made = new File(work, "libmain.so");
        List<String> command = new ArrayList<>(Arrays.asList("-flavor", "gnu", "-m", "aarch64linux", "-shared", "-soname", "libmain.so",
                "-z", "now", "-z", "relro", "-z", "max-page-size=16384", "--hash-style=gnu", "--build-id", "--gc-sections", "--strip-all",
                "--no-undefined", "-o", made.getPath(), "link/crtbegin_so.o", "link/game.o"));
        command.addAll(objects);
        for (String name : new String[]{"librexruntime.so", "libSDL3.so", "libc++_shared.so"}) command.add(new File(tools, name).getPath());
        command.addAll(Arrays.asList("link/libclang_rt.builtins-aarch64-android.a", "link/libunwind.a", "link/libandroid.so",
                "link/liblog.so", "link/libm.so", "link/libdl.so", "link/libc.so", "link/crtend_so.o"));
        run(work, "liblld_tool.so", command.toArray(new String[0]));
        if (!made.setReadOnly()) throw new IOException("Cannot protect " + made);  // newer Androids only load read-only code
        File parent = library.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
        Files.deleteIfExists(stamp(context).toPath());
        Files.move(made.toPath(), library.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.write(stamp(context).toPath(), version(context).getBytes(StandardCharsets.UTF_8));
    }

    /** Runs one of the programs the app carries as libraries: Android only lets an app run files from there. */
    private void run(File dir, String tool, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(Collections.singletonList(new File(tools, tool).getPath()));
        command.addAll(Arrays.asList(arguments));
        File log = File.createTempFile("log", ".txt", work);
        ProcessBuilder builder = new ProcessBuilder(command).directory(dir).redirectErrorStream(true).redirectOutput(log);
        builder.environment().put("LD_LIBRARY_PATH", new File(work, "lib") + ":" + tools);
        builder.environment().put("HOME", work.getPath());
        builder.environment().put("TMPDIR", work.getPath());
        progress.checkCancelled();
        Process process = builder.start();
        try {
            int code = process.waitFor();
            if (code == 0) return;
            String output = read(log);
            android.util.Log.e("GameBuilder", tool + " returned " + code + "\n" + output.substring(Math.max(0, output.length() - 3500)));
            throw new IOException(tool.replaceAll("^lib|_tool.so$", "") + " (" + code + ") " + firstError(output));
        } finally {
            process.destroyForcibly();
            Files.deleteIfExists(log.toPath());
        }
    }

    private static String firstError(String output) {
        for (String line : output.split("\n")) if (line.contains("error:") || line.contains("Failed")) return line.trim();
        return "";
    }

    private void unpack() throws IOException {
        byte[] buffer = new byte[256 * 1024];
        String root = work.getCanonicalPath() + "/";
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(context.getAssets().open("builder.zip"), 1 << 16))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                File file = new File(work, entry.getName());
                if (!file.getCanonicalPath().startsWith(root)) throw new IOException("Invalid path " + entry.getName());
                if (entry.isDirectory()) continue;
                progress.checkCancelled();
                File parent = file.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
                try (OutputStream out = new FileOutputStream(file)) { for (int n; (n = zip.read(buffer)) != -1; ) out.write(buffer, 0, n); }
            }
        }
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[256 * 1024];
        try (InputStream in = new FileInputStream(file)) { for (int n; (n = in.read(buffer)) != -1; ) digest.update(buffer, 0, n); }
        StringBuilder text = new StringBuilder();
        for (byte b : digest.digest()) text.append(String.format("%02x", b));
        return text.toString();
    }

    private static String text(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
        return out.toString("UTF-8").trim();
    }
    private static String read(File file) throws IOException { try (InputStream in = new FileInputStream(file)) { return text(in); } }

    static void delete(File file) throws IOException {
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
        try (java.util.stream.Stream<Path> tree = Files.walk(file.toPath())) {
            for (Object path : tree.sorted(Comparator.reverseOrder()).toArray()) Files.deleteIfExists((Path) path);
        }
    }
}
