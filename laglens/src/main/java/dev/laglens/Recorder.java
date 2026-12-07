package dev.laglens;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Perekam lag. Dipanggil dari mixin di Minecraft.runTick (satu panggilan = satu frame).
 * Thread watchdog mengambil stack thread render selama frame yang lama, sehingga
 * kita tahu kode apa yang sedang berjalan saat lag terjadi.
 */
public final class Recorder {
    private Recorder() { }

    // ---- pengaturan (config/laglens.properties) ----
    private static long spikeNs = 80_000_000L;       // frame >= ini dicatat sebagai spike
    private static long sampleAfterNs = 25_000_000L; // mulai ambil stack setelah frame berjalan selama ini
    private static long sampleEveryNs = 8_000_000L;
    private static boolean enabled = true;
    private static boolean threadCpu = true;
    private static double dropMs = 25.0;               // jarak antar frame >= ini dianggap "drop frame" (frames.csv)

    // ---- pencatat drop frame (jarak mulai-ke-mulai antar frame) ----
    private static long lastStartNs;
    private static long curIntervalNs;
    private static BufferedWriter framesOut;
    private static final List<double[]> drops = new ArrayList<>(); // {t_s, interval, dur, cpuRatio(-1), gcMs}
    private static long dropFramesSeen;                             // frame non-loading yang diamati
    private static final int MAX_DROPS = 60000;

    private static final int MAX_SAMPLES = 300;
    private static final int KEEP_SPIKES = 60;
    private static final int KEEP_SECONDS = 25;

    // ---- keadaan frame (render thread menulis, watchdog membaca) ----
    private static volatile long frameStartNs;
    private static volatile long frameSeq;
    private static volatile Thread renderThread;
    private static final ConcurrentLinkedQueue<Sample> samples = new ConcurrentLinkedQueue<>();

    private record Sample(long seq, StackTraceElement[] st) { }

    private static long seq;
    private static long sessionStartNs;
    private static long lastEndNs;
    private static long lastSecNs;
    private static boolean started;

    // posisi
    private static final double[] startPos = new double[7];
    private static final double[] endPos = new double[7];
    private static final double[] prevEndPos = new double[7];
    private static boolean havePrev;
    private static boolean haveStart;
    private static long prevChunkKey = Long.MIN_VALUE;

    // MXBean
    private static ThreadMXBean threads;
    private static List<GarbageCollectorMXBean> gcs = new ArrayList<>();
    private static long startCpu;
    private static long lastGcCount;
    private static long lastGcMs;
    private static Map<Long, Long> lastThreadCpu = new HashMap<>();

    // ---- agregat (dikunci oleh LOCK) ----
    private static final Object LOCK = new Object();
    private static final int HIST_N = 1001; // bucket 0.5 ms
    private static final int[] hist = new int[HIST_N];
    private static long totalFrames;
    private static double totalMs;
    private static double maxMs;
    private static long spikeCount;
    private static long loadFrames, loadSpikes;
    private static double loadMs, loadMaxMs;
    private static long playSecs, lockedSecs;
    private static double lockedCpuSum;

    private static final String[] FLAG_NAMES = {
        "sprint", "elytra", "riding", "water", "falling", "rising", "fastTurn", "chunkCross", "moving", "still", "loading"
    };
    private static final long[] flagFrames = new long[FLAG_NAMES.length];
    private static final long[] flagSpikes = new long[FLAG_NAMES.length];
    private static final double[] flagMs = new double[FLAG_NAMES.length];

    private static final class Region {
        long frames; double sumMs; double maxMs; long spikes; double x, z; String dim = "?"; double cpuMs; long cpuN;
    }

    private static final Map<Long, Region> regions = new HashMap<>();
    private static final PriorityQueue<SpikeRec> worstSpikes = new PriorityQueue<>(Comparator.comparingDouble(s -> s.durMs));
    private static final PriorityQueue<SecRec> worstSecs = new PriorityQueue<>(Comparator.comparingDouble((SecRec s) -> s.avgMs));
    private static final Map<String, Integer> topFrameCount = new HashMap<>();
    private static final Map<String, Integer> modFrameCount = new HashMap<>();
    private static final Map<String, Integer> modInclusive = new HashMap<>();
    private static final Map<String, Integer> hintCount = new HashMap<>();
    private static final Map<String, Integer> phaseCount = new HashMap<>();
    private static int totalSamples;
    private static double gcSpikeMs;
    private static long gcSpikeCount;
    private static long spikesWithGc;
    private static double cpuRatioSumSpike;
    private static long cpuRatioN;

    // profiler thread lain (Thread-10, Thread-11, dll)
    private static volatile long[] hotIds = new long[0];

    // sensus objek (mob / block entity / block) + regresi terhadap CPU render per frame
    private static final Map<String, double[]> reg = new HashMap<>();
    private static long gN;
    private static double gSy, gSyy;
    private static Map<String, Integer> blkCache;
    private static volatile String latestScene = "";
    private static volatile long warmUntilNs;
    private static long warmSecs;
    private static final long WARM_NS = 30_000_000_000L;
    private static final PriorityQueue<SecRec> worstCpu = new PriorityQueue<>(Comparator.comparingDouble((SecRec s) -> s.avgMs));
    private static final Map<String, TProf> tprofs = new HashMap<>();

    private static final class TProf {
        long samples, running;
        final Map<String, Integer> top = new HashMap<>();
        final Map<String, Integer> first = new HashMap<>();
        final Map<String, Integer> incl = new HashMap<>();
        final Map<String, Integer> phase = new HashMap<>();
        final Map<String, String> example = new HashMap<>();
    }

    // 1 detik
    private static long secFrames;
    private static double secSumMs, secMaxMs, secCpuNs, secWallNs;

    // ---- output ----
    private static Path dir;
    private static Path sessionDir;
    private static BufferedWriter spikesOut;
    private static BufferedWriter timelineOut;
    private static ExecutorService io;
    private static ScheduledExecutorService sched;
    private static String header = "";
    private static long wallStartMs;

    private static final Pattern HINT_A = Pattern.compile("^(?:handler|redirect|wrap[A-Za-z]*|modify[A-Za-z]*|constant|localvar)\\$[a-z]{2,4}\\d+\\$([A-Za-z0-9_]+)\\$.*");
    private static final Pattern HINT_B = Pattern.compile("^([a-z][a-z0-9_]{2,})\\$.*");
    private static final Set<String> HINT_IGNORE = Set.of("lambda", "access", "handler", "redirect", "modify", "wrap", "constant", "static", "synthetic");

    // =====================================================================
    // inisialisasi
    // =====================================================================
    public static void init() {
        if (started) return;
        started = true;
        loadConfig();
        if (!enabled) return;
        try {
            threads = ManagementFactory.getThreadMXBean();
            if (threadCpu && threads.isCurrentThreadCpuTimeSupported()) {
                try { threads.setThreadCpuTimeEnabled(true); } catch (Throwable ignored) { }
            } else {
                threads = null;
            }
        } catch (Throwable t) {
            threads = null;
        }
        try {
            gcs = new ArrayList<>(ManagementFactory.getGarbageCollectorMXBeans());
        } catch (Throwable t) {
            gcs = new ArrayList<>();
        }

        wallStartMs = System.currentTimeMillis();
        sessionStartNs = System.nanoTime();
        lastSecNs = sessionStartNs;
        try {
            dir = FabricLoader.getInstance().getGameDir().resolve("laglens");
            Files.createDirectories(dir);
            String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            sessionDir = dir.resolve("session-" + stamp);
            Files.createDirectories(sessionDir);
            spikesOut = Files.newBufferedWriter(sessionDir.resolve("spikes.jsonl"), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            timelineOut = Files.newBufferedWriter(sessionDir.resolve("timeline.csv"), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            timelineOut.write("t_s,fps,avg_ms,max_ms,heap_mb,gc_count,gc_ms,main_cpu_pct,x,y,z,dim,flags,extra,busy_threads\n");
            timelineOut.flush();
            framesOut = Files.newBufferedWriter(sessionDir.resolve("frames.csv"), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            framesOut.write("jam,t_s,interval_ms,render_ms,gap_luar_ms,cpu_render_pct,gc_ms\n");
            framesOut.flush();
        } catch (IOException e) {
            System.err.println("[LagLens] cannot create output: " + e);
            enabled = false;
            return;
        }

        io = Executors.newSingleThreadExecutor(r -> daemon(r, "LagLens-IO"));
        sched = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "LagLens-Summary"));
        sched.scheduleWithFixedDelay(() -> safeWriteSummary(false), 10, 10, TimeUnit.SECONDS);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> safeWriteSummary(true), "LagLens-Shutdown"));

        Thread wd = daemon(Recorder::watchdog, "LagLens-Watchdog");
        wd.start();
        if (threads != null) daemon(Recorder::profiler, "LagLens-Profiler").start();

        io.submit(() -> header = buildHeader());
        System.out.println("[LagLens] aktif. Output: " + sessionDir
            + " | spike>=" + (spikeNs / 1_000_000L) + "ms");
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    private static void loadConfig() {
        try {
            Path cfg = FabricLoader.getInstance().getConfigDir().resolve("laglens.properties");
            java.util.Properties p = new java.util.Properties();
            if (Files.exists(cfg)) {
                try (var r = Files.newBufferedReader(cfg)) { p.load(r); }
            }
            enabled = Boolean.parseBoolean(p.getProperty("enabled", "true"));
            if (!"2".equals(p.getProperty("cfgVersion"))) { // ambang lama (80 ms) terlalu tinggi untuk drop frame
                p.remove("spikeMs"); p.remove("sampleAfterMs"); p.remove("sampleEveryMs");
            }
            p.setProperty("cfgVersion", "2");
            spikeNs = Long.parseLong(p.getProperty("spikeMs", "30").trim()) * 1_000_000L;
            sampleAfterNs = Long.parseLong(p.getProperty("sampleAfterMs", "10").trim()) * 1_000_000L;
            sampleEveryNs = Long.parseLong(p.getProperty("sampleEveryMs", "3").trim()) * 1_000_000L;
            dropMs = Double.parseDouble(p.getProperty("dropMs", "25").trim());
            p.setProperty("dropMs", Double.toString(dropMs));
            threadCpu = Boolean.parseBoolean(p.getProperty("threadCpu", "true"));
            p.setProperty("enabled", Boolean.toString(enabled));
            p.setProperty("spikeMs", Long.toString(spikeNs / 1_000_000L));
            p.setProperty("sampleAfterMs", Long.toString(sampleAfterNs / 1_000_000L));
            p.setProperty("sampleEveryMs", Long.toString(sampleEveryNs / 1_000_000L));
            p.setProperty("threadCpu", Boolean.toString(threadCpu));
            try (var w = Files.newBufferedWriter(cfg)) { p.store(w, "LagLens"); }
        } catch (Throwable ignored) { }
    }

    // =====================================================================
    // watchdog: ambil stack thread render selama frame lambat
    // =====================================================================
    private static void watchdog() {
        long lastSample = 0;
        long lastSeq = -1;
        int count = 0;
        while (true) {
            try {
                Thread.sleep(4);
            } catch (InterruptedException e) {
                return;
            }
            long fs = frameStartNs;
            Thread rt = renderThread;
            if (fs == 0 || rt == null) continue;
            long cur = frameSeq;
            if (cur != lastSeq) {
                lastSeq = cur;
                count = 0;
                lastSample = 0;
            }
            long now = System.nanoTime();
            if (now - fs < sampleAfterNs || count >= MAX_SAMPLES) continue;
            if (now - lastSample < sampleEveryNs) continue;
            try {
                StackTraceElement[] st = rt.getStackTrace();
                if (st.length > 0 && frameStartNs == fs) {
                    samples.add(new Sample(cur, st));
                    count++;
                    lastSample = now;
                }
            } catch (Throwable ignored) { }
        }
    }

    // =====================================================================
    // profiler: sampel stack thread yang sibuk (selain thread render juga)
    // =====================================================================
    private static void profiler() {
        while (true) {
            try {
                Thread.sleep(40);
            } catch (InterruptedException e) {
                return;
            }
            long[] ids = hotIds;
            if (ids.length == 0 || threads == null) continue;
            try {
                ThreadInfo[] infos = threads.getThreadInfo(ids, 32);
                for (ThreadInfo ti : infos) {
                    if (ti == null) continue;
                    StackTraceElement[] st = ti.getStackTrace();
                    if (st.length == 0) continue;
                    String name = ti.getThreadName().replaceAll("#\\d+$", "#n");
                    String top = frameStr(st[0]);
                    String ph = phase(st);
                    String first = null;
                    Set<String> seen = new HashSet<>();
                    for (StackTraceElement e : st) {
                        String mod = modOf(e.getClassName());
                        if (!mod.equals("jvm") && !mod.equals("minecraft")) {
                            seen.add(mod);
                            if (first == null && !mod.equals("lwjgl")) first = mod + " :: " + frameStr(e);
                        }
                    }
                    if (first == null) first = "(vanilla/JVM/lwjgl)";
                    StringBuilder ex = new StringBuilder();
                    for (int i = 0; i < Math.min(14, st.length); i++) ex.append("        ").append(st[i]).append('\n');
                    boolean run = ti.getThreadState() == Thread.State.RUNNABLE;
                    synchronized (LOCK) {
                        TProf tp = tprofs.computeIfAbsent(name, k -> new TProf());
                        tp.samples++;
                        if (run) tp.running++;
                        tp.top.merge(top, 1, Integer::sum);
                        tp.first.merge(first, 1, Integer::sum);
                        tp.phase.merge(ph, 1, Integer::sum);
                        for (String m : seen) tp.incl.merge(m, 1, Integer::sum);
                        if (tp.example.size() < 40) tp.example.putIfAbsent(top, ex.toString());
                    }
                }
            } catch (Throwable ignored) { }
        }
    }

    // =====================================================================
    // hook frame
    // =====================================================================
    public static void frameStart() {
        if (!enabled) return;
        long now = System.nanoTime();
        if (renderThread == null) renderThread = Thread.currentThread();
        seq++;
        frameSeq = seq;
        curIntervalNs = lastStartNs == 0 ? 0 : now - lastStartNs;
        lastStartNs = now;
        startCpu = threads != null ? safeCpu() : 0L;
        haveStart = Pos.read(startPos);
        frameStartNs = now;
    }

    public static void frameEnd() {
        if (!enabled) return;
        long fs = frameStartNs;
        if (fs == 0) return;
        long end = System.nanoTime();
        frameStartNs = 0;
        long durNs = end - fs;
        double durMs = durNs / 1_000_000.0;

        long cpuNs = threads != null ? Math.max(0, safeCpu() - startCpu) : -1;

        boolean havePos = Pos.read(endPos);
        int flags = 0;
        boolean cross = false;
        long key = Long.MIN_VALUE;
        double speed = 0, vy = 0, turn = 0;
        String dimName = null;
        if (havePos) {
            if (!havePrev || endPos[6] != prevEndPos[6]) warmUntilNs = end + WARM_NS;
            long chunkX = (long) Math.floor(endPos[0]) >> 4;
            long chunkZ = (long) Math.floor(endPos[2]) >> 4;
            key = (chunkX & 0xFFFFFL) | ((chunkZ & 0xFFFFFL) << 20) | (((long) endPos[6] & 0xFFFFFL) << 40);
            cross = prevChunkKey != Long.MIN_VALUE && key != prevChunkKey;
            prevChunkKey = key;
            if (havePrev && lastEndNs != 0 && endPos[6] == prevEndPos[6]) {
                double dt = Math.max(0.001, (end - lastEndNs) / 1_000_000_000.0);
                double dx = endPos[0] - prevEndPos[0];
                double dz = endPos[2] - prevEndPos[2];
                speed = Math.sqrt(dx * dx + dz * dz) / dt;
                vy = (endPos[1] - prevEndPos[1]) / dt;
                double dyaw = Math.abs(((endPos[3] - prevEndPos[3]) + 540.0) % 360.0 - 180.0);
                turn = dyaw;
                if (speed > 200) { speed = 0; vy = 0; warmUntilNs = end + WARM_NS; } // teleport
            }
            int pf = (int) endPos[5];
            if ((pf & 1) != 0) flags |= 1;
            if ((pf & 2) != 0) flags |= 1 << 1;
            if ((pf & 4) != 0) flags |= 1 << 2;
            if ((pf & 8) != 0) flags |= 1 << 3;
            if (vy < -6) flags |= 1 << 4;
            if (vy > 4) flags |= 1 << 5;
            if (turn > 30) flags |= 1 << 6;
            if (cross) flags |= 1 << 7;
            if (speed > 0.5) flags |= 1 << 8;
            if (speed < 0.3) flags |= 1 << 9;
            System.arraycopy(endPos, 0, prevEndPos, 0, 7);
            havePrev = true;
        } else {
            havePrev = false;
            prevChunkKey = Long.MIN_VALUE;
        }

        boolean loading = false;
        try { loading = Ovl.active(); } catch (Throwable ignored) { }
        if (loading) flags |= 1 << 10;
        boolean spike = durNs >= spikeNs;

        long gcCount = 0, gcMs = 0;
        if (!gcs.isEmpty()) {
            try {
                for (GarbageCollectorMXBean g : gcs) {
                    long c = g.getCollectionCount();
                    long t = g.getCollectionTime();
                    if (c > 0) gcCount += c;
                    if (t > 0) gcMs += t;
                }
            } catch (Throwable ignored) { }
        }
        long dGcCount = gcCount - lastGcCount;
        long dGcMs = gcMs - lastGcMs;
        lastGcCount = gcCount;
        lastGcMs = gcMs;

        if (!loading && end > warmUntilNs) {
            dropFramesSeen++;
            double intMs = curIntervalNs / 1e6;
            if (curIntervalNs > 0 && intMs >= dropMs) {
                final double tS = (end - sessionStartNs) / 1e9;
                final double cr = cpuNs >= 0 && durNs > 0 ? (double) cpuNs / durNs : -1;
                final double[] rec = {tS, intMs, durMs, cr, (double) dGcMs};
                synchronized (drops) { if (drops.size() < MAX_DROPS) drops.add(rec); }
                final long wallMs = wallStartMs + (end - sessionStartNs) / 1_000_000L;
                io.submit(() -> {
                    try {
                        framesOut.write(String.format(Locale.ROOT, "%s,%.3f,%.1f,%.1f,%.1f,%.0f,%d\n",
                            java.time.LocalTime.ofInstant(java.time.Instant.ofEpochMilli(wallMs), java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm:ss.SSS")),
                            rec[0], rec[1], rec[2], Math.max(0, rec[1] - rec[2]), rec[3] < 0 ? -1.0 : rec[3] * 100, (long) rec[4]));
                    } catch (Throwable ignored) { }
                });
            }
        }

        synchronized (LOCK) {
          if (loading) {
            loadFrames++;
            loadMs += durMs;
            if (spike) loadSpikes++;
            if (durMs > loadMaxMs) loadMaxMs = durMs;
          } else {
            totalFrames++;
            totalMs += durMs;
            if (durMs > maxMs) maxMs = durMs;
            int b = (int) Math.min(HIST_N - 1, Math.round(durMs * 2));
            hist[b]++;
            for (int i = 0; i < FLAG_NAMES.length; i++) {
                if ((flags & (1 << i)) != 0) {
                    flagFrames[i]++;
                    flagMs[i] += durMs;
                    if (spike) flagSpikes[i]++;
                }
            }
            if (havePos && key != Long.MIN_VALUE) {
                Region r = regions.get(key);
                if (r == null) {
                    r = new Region();
                    r.x = Math.floor(endPos[0] / 16) * 16;
                    r.z = Math.floor(endPos[2] / 16) * 16;
                    regions.put(key, r);
                }
                r.frames++;
                r.sumMs += durMs;
                if (durMs > r.maxMs) r.maxMs = durMs;
                if (spike) r.spikes++;
                if (cpuNs >= 0) { r.cpuMs += cpuNs / 1e6; r.cpuN++; }
                if (r.dim.equals("?")) {
                    dimName = Pos.dim();
                    r.dim = dimName;
                }
            }
            if (spike) spikeCount++;
          }
        }

        // detik berjalan
        secFrames++;
        secSumMs += durMs;
        if (durMs > secMaxMs) secMaxMs = durMs;
        if (cpuNs >= 0) {
            secCpuNs += cpuNs;
            secWallNs += durNs;
        }

        if (spike) {
            List<Sample> mine = new ArrayList<>();
            Sample s;
            while ((s = samples.poll()) != null) {
                if (s.seq == seq) mine.add(s);
            }
            final double fx = endPos[0], fy = endPos[1], fz = endPos[2];
            final double sx = startPos[0], sz = startPos[2];
            final boolean hp = havePos, hs = haveStart;
            final int ff = flags;
            final boolean fcross = cross;
            final double fspeed = speed, fvy = vy, fturn = turn;
            final double cpuRatio = cpuNs >= 0 && durNs > 0 ? (double) cpuNs / durNs : -1;
            final long tMs = (end - sessionStartNs) / 1_000_000L;
            final double yaw = endPos[3], pitch = endPos[4];
            final long gc1 = dGcCount, gc2 = dGcMs;
            final long hmem = usedHeapMb();
            io.submit(() -> {
                try {
                    handleSpike(tMs, durMs, hp, hs, sx, sz, fx, fy, fz, yaw, pitch, ff, fcross, fspeed, fvy, fturn, cpuRatio, gc1, gc2, hmem, mine);
                } catch (Throwable t) {
                    System.err.println("[LagLens] spike handler: " + t);
                }
            });
        } else {
            samples.clear();
        }

        if (end - lastSecNs >= 1_000_000_000L) {
            final long tS = (end - sessionStartNs) / 1_000_000_000L;
            final long frames = secFrames;
            final double sum = secSumMs, mx = secMaxMs;
            final double cpuPct = secWallNs > 0 ? secCpuNs * 100.0 / secWallNs : -1;
            final double cpuMsFrame = secCpuNs > 0 && secFrames > 0 ? secCpuNs / 1e6 / secFrames : -1;
            final double px = endPos[0], py = endPos[1], pz = endPos[2];
            final int ff = flags;
            final long gcc = gcCount, gct = gcMs;
            final boolean hp = havePos;
            final long elapsedNs = end - lastSecNs;
            io.submit(() -> {
                try {
                    handleSecond(tS, frames, sum, mx, cpuPct, hp, px, py, pz, ff, gcc, gct, elapsedNs, cpuMsFrame);
                } catch (Throwable t) {
                    System.err.println("[LagLens] second handler: " + t);
                }
            });
            secFrames = 0;
            secSumMs = 0;
            secMaxMs = 0;
            secCpuNs = 0;
            secWallNs = 0;
            lastSecNs = end;
        }
        lastEndNs = end;
    }

    private static long safeCpu() {
        try {
            return threads.getCurrentThreadCpuTime();
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static long usedHeapMb() {
        Runtime rt = Runtime.getRuntime();
        return (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
    }

    // =====================================================================
    // spike (di thread IO)
    // =====================================================================
    private static final class SpikeRec {
        double durMs;
        String text;
    }

    private static final class SecRec {
        double avgMs;
        String text;
    }

    private static void handleSpike(long tMs, double durMs, boolean hasPos, boolean hasStart,
                                    double sx, double sz, double x, double y, double z,
                                    double yaw, double pitch, int flags, boolean cross,
                                    double speed, double vy, double turn, double cpuRatio,
                                    long gcCount, long gcMs, long heapMb, List<Sample> smp) {
        Map<String, Integer> tops = new HashMap<>();
        Map<String, Integer> firstMod = new HashMap<>();
        Map<String, Integer> incl = new HashMap<>();
        Map<String, Integer> hints = new HashMap<>();
        Map<String, Integer> phases = new HashMap<>();
        for (Sample s : smp) {
            StackTraceElement[] st = s.st;
            String top = frameStr(st[0]);
            tops.merge(top, 1, Integer::sum);
            phases.merge(phase(st), 1, Integer::sum);
            Set<String> seen = new HashSet<>();
            String first = null;
            for (StackTraceElement e : st) {
                String mod = modOf(e.getClassName());
                String hint = hintOf(e.getMethodName());
                if (hint != null) {
                    seen.add("mixin:" + hint);
                    hints.merge(hint + " @ " + shortClass(e.getClassName()), 1, Integer::sum);
                }
                if (!mod.equals("jvm") && !mod.equals("lwjgl") && !mod.equals("minecraft")) {
                    seen.add(mod);
                    if (first == null) first = mod + " :: " + frameStr(e);
                }
            }
            for (String m : seen) incl.merge(m, 1, Integer::sum);
            firstMod.merge(first == null ? "(tidak ada mod, kode vanilla/JVM)" : first, 1, Integer::sum);
        }
        String phaseTxt = topN(phases, 3);
        String domPhase = phases.isEmpty() ? "?" : phases.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();

        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "#%s t=%s dur=%.0fms fase=%s", "", fmtT(tMs), durMs, domPhase));
        if (hasPos) {
            sb.append(String.format(Locale.ROOT, " pos=(%.1f,%.1f,%.1f) dim=%s yaw=%.0f pitch=%.0f", x, y, z, Pos.dim(), yaw, pitch));
            sb.append(String.format(Locale.ROOT, " speed=%.1fb/s vy=%.1f turn=%.0f°/frame", speed, vy, turn));
            sb.append(" state=").append(flagStr(flags));
            if (hasStart) sb.append(String.format(Locale.ROOT, " dari=(%.1f,%.1f)", sx, sz));
        }
        sb.append(String.format(Locale.ROOT, " heap=%dMB gc=%d/%dms", heapMb, gcCount, gcMs));
        if (cpuRatio >= 0) sb.append(String.format(Locale.ROOT, " cpuThreadRender=%.0f%%", cpuRatio * 100));
        sb.append(" sampel=").append(smp.size());
        sb.append(' ').append(extra());
        sb.append(" scene=[").append(latestScene).append(']');
        sb.append("\n");
        if (!tops.isEmpty()) {
            sb.append("    frame teratas : ").append(topN(tops, 4)).append("\n");
            sb.append("    mod pertama   : ").append(topN(firstMod, 3)).append("\n");
            sb.append("    mod di stack  : ").append(topN(incl, 8)).append("\n");
            if (!hints.isEmpty()) sb.append("    mixin handler : ").append(topN(hints, 5)).append("\n");
            sb.append("    fase          : ").append(phaseTxt).append("\n");
            StackTraceElement[] deepest = null;
            int best = -1;
            for (Sample s : smp) if (s.st.length > best) { best = s.st.length; deepest = s.st; }
            if (deepest != null) {
                sb.append("    stack contoh  :\n");
                for (int i = 0; i < Math.min(18, deepest.length); i++) {
                    sb.append("        ").append(deepest[i]).append("\n");
                }
            }
        }

        if ((flags & (1 << 10)) == 0) synchronized (LOCK) {
            totalSamples += smp.size();
            merge(topFrameCount, tops);
            merge(modFrameCount, firstMod);
            merge(modInclusive, incl);
            merge(hintCount, hints);
            merge(phaseCount, phases);
            if (gcMs > 0) {
                spikesWithGc++;
                gcSpikeMs += gcMs;
                gcSpikeCount += gcCount;
            }
            if (cpuRatio >= 0) {
                cpuRatioSumSpike += cpuRatio;
                cpuRatioN++;
            }
            SpikeRec rec = new SpikeRec();
            rec.durMs = durMs;
            rec.text = sb.toString();
            worstSpikes.add(rec);
            while (worstSpikes.size() > KEEP_SPIKES) worstSpikes.poll();
        }

        try {
            StringBuilder j = new StringBuilder();
            j.append("{\"t\":\"").append(fmtT(tMs)).append("\",\"ms\":").append(Math.round(durMs));
            if (hasPos) {
                j.append(String.format(Locale.ROOT, ",\"x\":%.1f,\"y\":%.1f,\"z\":%.1f,\"dim\":\"%s\"", x, y, z, Pos.dim()));
                j.append(",\"state\":\"").append(flagStr(flags)).append("\"");
                j.append(String.format(Locale.ROOT, ",\"speed\":%.1f,\"vy\":%.1f,\"turn\":%.0f", speed, vy, turn));
            }
            j.append(",\"gcMs\":").append(gcMs).append(",\"heapMb\":").append(heapMb);
            j.append(",\"phase\":\"").append(jesc(domPhase)).append("\"");
            j.append(",\"top\":\"").append(jesc(topN(tops, 3))).append("\"");
            j.append(",\"mods\":\"").append(jesc(topN(incl, 6))).append("\"}\n");
            spikesOut.write(j.toString());
            spikesOut.flush();
        } catch (IOException ignored) { }

        long now = System.currentTimeMillis();
        if (now - lastLogMs > 1000) {
            lastLogMs = now;
            System.out.println(String.format(Locale.ROOT, "[LagLens] spike %.0fms fase=%s pos=(%.0f,%.0f,%.0f) gc=%dms top=%s",
                durMs, domPhase, x, y, z, gcMs, tops.isEmpty() ? "-" : topN(tops, 1)));
        }
    }

    private static long lastLogMs;

    // =====================================================================
    // timeline per detik (di thread IO)
    // =====================================================================
    private static void handleSecond(long tS, long frames, double sumMs, double maxMsSec, double cpuPct,
                                     boolean hasPos, double x, double y, double z, int flags,
                                     long gcCount, long gcMs, long elapsedNs, double cpuMsFrame) {
        double secs = Math.max(0.001, elapsedNs / 1_000_000_000.0);
        double fps = frames / secs;
        double avg = frames > 0 ? sumMs / frames : 0;
        String busy = busyThreads();
        String ex = extra();
        String dim = hasPos ? Pos.dim() : "";
        StringBuilder sb = new StringBuilder();
        sb.append(tS).append(',')
            .append(String.format(Locale.ROOT, "%.1f,%.1f,%.0f,", fps, avg, maxMsSec))
            .append(usedHeapMb()).append(',').append(gcCount).append(',').append(gcMs).append(',')
            .append(cpuPct < 0 ? "" : String.format(Locale.ROOT, "%.0f", cpuPct)).append(',');
        if (hasPos) sb.append(String.format(Locale.ROOT, "%.1f,%.1f,%.1f,", x, y, z));
        else sb.append(",,,");
        sb.append(dim).append(',').append(flagStr(flags)).append(',').append(csv(ex)).append(',').append(csv(busy)).append('\n');
        try {
            timelineOut.write(sb.toString());
            timelineOut.flush();
        } catch (IOException ignored) { }

        boolean loadSec = (flags & (1 << 10)) != 0;
        if (hasPos) {
            try {
                census(tS, frames, loadSec, cpuMsFrame, fps, avg, x, y, z, dim);
            } catch (Throwable t) {
                System.err.println("[LagLens] census: " + t);
            }
        }
        if (frames > 3 && !loadSec) {
            synchronized (LOCK) {
                playSecs++;
                if (fps >= 25 && fps <= 35 && maxMsSec < 70) {
                    lockedSecs++;
                    if (cpuPct >= 0) { lockedCpuSum += cpuPct; }
                }
            }
        }
        if (frames > 3 && !loadSec) {
            SecRec r = new SecRec();
            r.avgMs = avg;
            r.text = String.format(Locale.ROOT, "t=%s fps=%.0f avg=%.1fms max=%.0fms%s state=%s gc=%dms %s busy=[%s]",
                fmtT(tS * 1000), fps, avg, maxMsSec,
                hasPos ? String.format(Locale.ROOT, " pos=(%.0f,%.0f,%.0f) dim=%s", x, y, z, dim) : "",
                flagStr(flags), gcMs, ex, busy);
            synchronized (LOCK) {
                worstSecs.add(r);
                while (worstSecs.size() > KEEP_SECONDS) worstSecs.poll();
            }
        }
    }

    private static void census(long tS, long frames, boolean loadSec, double cpuMsFrame,
                               double fps, double avg, double x, double y, double z, String dim) {
        Map<String, Integer> cen = new HashMap<>();
        try { SceneEnt.count(cen); } catch (Throwable ignored) { }
        if (blkCache == null || tS % 5 == 0) {
            Map<String, Integer> b = new HashMap<>();
            try { SceneBe.count(b); } catch (Throwable ignored) { }
            try { SceneBlk.count(b); } catch (Throwable ignored) { }
            blkCache = b;
        }
        cen.putAll(blkCache);
        latestScene = sceneStr(cen, "mob:", 5) + " " + sceneStr(cen, "be:", 3);
        boolean warm = System.nanoTime() < warmUntilNs;
        if (warm) blkCache = null;
        if (loadSec || frames <= 3 || cpuMsFrame < 0 || cen.isEmpty()) return;
        if (warm) {
            synchronized (LOCK) {
                warmSecs++;
                SecRec r = new SecRec();
                r.avgMs = cpuMsFrame;
                r.text = String.format(Locale.ROOT, "[WARM-UP, tidak dihitung] t=%s cpuRender=%.1fms/frame fps=%.0f pos=(%.0f,%.0f,%.0f) dim=%s mob: %s",
                    fmtT(tS * 1000), cpuMsFrame, fps, x, y, z, dim, sceneStr(cen, "mob:", 5));
                worstCpu.add(r);
                while (worstCpu.size() > 8) worstCpu.poll();
            }
            return;
        }
        synchronized (LOCK) {
            gN++;
            gSy += cpuMsFrame;
            gSyy += cpuMsFrame * cpuMsFrame;
            for (Map.Entry<String, Integer> e : cen.entrySet()) {
                if (!reg.containsKey(e.getKey())) {
                    if (reg.size() >= 600) continue;
                    reg.put(e.getKey(), new double[] {gN - 1, 0, gSy - cpuMsFrame, 0, 0, gSyy - cpuMsFrame * cpuMsFrame, 0});
                }
            }
            for (Map.Entry<String, double[]> e : reg.entrySet()) {
                Integer c = cen.get(e.getKey());
                double xv = c == null ? 0 : c;
                double[] a = e.getValue();
                a[0]++;
                a[1] += xv;
                a[2] += cpuMsFrame;
                a[3] += xv * xv;
                a[4] += xv * cpuMsFrame;
                a[5] += cpuMsFrame * cpuMsFrame;
                if (xv > 0) a[6]++;
            }
            SecRec r = new SecRec();
            r.avgMs = cpuMsFrame;
            r.text = String.format(Locale.ROOT, "t=%s cpuRender=%.1fms/frame fps=%.0f pos=(%.0f,%.0f,%.0f) dim=%s\n    mob: %s\n    block entity: %s\n    block terbanyak: %s",
                fmtT(tS * 1000), cpuMsFrame, fps, x, y, z, dim, sceneStr(cen, "mob:", 8), sceneStr(cen, "be:", 8), sceneStr(cen, "blk:", 6));
            worstCpu.add(r);
            while (worstCpu.size() > 8) worstCpu.poll();
        }
    }

    private static String sceneStr(Map<String, Integer> cen, String prefix, int n) {
        List<Map.Entry<String, Integer>> l = new ArrayList<>();
        for (Map.Entry<String, Integer> e : cen.entrySet()) if (e.getKey().startsWith(prefix)) l.add(e);
        l.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, l.size()); i++) {
            if (i > 0) sb.append(", ");
            sb.append(l.get(i).getKey().substring(prefix.length())).append('=').append(l.get(i).getValue());
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }

    private static String extra() {
        StringBuilder sb = new StringBuilder();
        try { sb.append(Ent.info()); } catch (Throwable ignored) { }
        try { String s = Prt.info(); if (!s.isEmpty()) sb.append(' ').append(s); } catch (Throwable ignored) { }
        try { String s = Png.info(); if (!s.isEmpty()) sb.append(' ').append(s); } catch (Throwable ignored) { }
        return sb.toString().trim();
    }

    /** Tiga thread paling sibuk dalam detik terakhir (CPU). */
    private static String busyThreads() {
        if (threads == null) return "";
        try {
            long[] ids = threads.getAllThreadIds();
            Map<Long, Long> now = new HashMap<>();
            List<long[]> deltas = new ArrayList<>();
            for (long id : ids) {
                long c = threads.getThreadCpuTime(id);
                if (c < 0) continue;
                now.put(id, c);
                Long prev = lastThreadCpu.get(id);
                if (prev != null && c > prev) deltas.add(new long[] {id, c - prev});
            }
            lastThreadCpu = now;
            deltas.sort((a, b) -> Long.compare(b[1], a[1]));
            List<Long> hot = new ArrayList<>();
            for (int i = 0; i < Math.min(5, deltas.size()); i++) {
                if (deltas.get(i)[1] > 100_000_000L) hot.add(deltas.get(i)[0]);
            }
            long[] ha = new long[hot.size()];
            for (int i = 0; i < ha.length; i++) ha[i] = hot.get(i);
            if (ha.length > 0 || hotIds.length == 0) hotIds = ha;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(3, deltas.size()); i++) {
                ThreadInfo ti = threads.getThreadInfo(deltas.get(i)[0]);
                if (ti == null) continue;
                if (i > 0) sb.append(" | ");
                sb.append(ti.getThreadName()).append(' ')
                    .append(String.format(Locale.ROOT, "%.0f%%", deltas.get(i)[1] / 10_000_000.0));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    // =====================================================================
    // helper stack / mod
    // =====================================================================
    private static final Map<String, String> modCache = new HashMap<>();

    private static String modOf(String cls) {
        String c = modCache.get(cls);
        if (c != null) return c;
        String r;
        if (cls.startsWith("java.") || cls.startsWith("jdk.") || cls.startsWith("sun.") || cls.startsWith("javax.")) {
            r = "jvm";
        } else if (cls.startsWith("org.lwjgl.") || cls.startsWith("org.lwjgl")) {
            r = "lwjgl";
        } else if (cls.startsWith("net.minecraft.") || cls.startsWith("com.mojang.")) {
            r = "minecraft";
        } else {
            r = null;
            String path = cls.replace('.', '/') + ".class";
            try {
                for (ModContainer m : FabricLoader.getInstance().getAllMods()) {
                    if (m.findPath(path).isPresent()) {
                        r = m.getMetadata().getId();
                        break;
                    }
                }
            } catch (Throwable ignored) { }
            if (r == null) {
                String[] p = cls.split("\\.");
                r = "?" + (p.length >= 3 ? p[0] + "." + p[1] + "." + p[2] : cls);
            }
        }
        modCache.put(cls, r);
        return r;
    }

    private static String hintOf(String method) {
        Matcher m = HINT_A.matcher(method);
        if (m.matches()) return m.group(1);
        m = HINT_B.matcher(method);
        if (m.matches() && !HINT_IGNORE.contains(m.group(1))) return m.group(1);
        return null;
    }

    private static String phase(StackTraceElement[] st) {
        for (int i = 0; i < Math.min(6, st.length); i++) {
            String c = st[i].getClassName();
            String m = st[i].getMethodName();
            if (c.startsWith("org.lwjgl.glfw") || m.equals("glfwSwapBuffers") || m.contains("SwapBuffers") || m.contains("swapBuffers")) {
                return "GPU/VSync (swap buffer)";
            }
            if (c.startsWith("org.lwjgl.opengl") || c.startsWith("org.lwjgl.vulkan") || m.startsWith("nglGet") || m.startsWith("nglFinish")) {
                return "driver GL/Vulkan";
            }
        }
        String c0 = st[0].getClassName();
        String m0 = st[0].getMethodName();
        if (m0.equals("park") || m0.equals("parkNanos") || m0.equals("sleep") || m0.equals("wait") || m0.equals("await")
            || c0.contains("LockSupport") || c0.contains("Unsafe")) {
            return "menunggu (lock/park)";
        }
        if (c0.startsWith("sun.nio") || c0.startsWith("java.io") || c0.startsWith("java.util.zip") || c0.contains("FileChannel")
            || c0.contains("ZipFile") || c0.startsWith("jdk.internal.jimage")) {
            return "I/O file";
        }
        if (c0.contains("Gc") || c0.contains("GC")) return "GC";
        return "CPU (kode jalan)";
    }

    private static String frameStr(StackTraceElement e) {
        return shortClass(e.getClassName()) + "." + e.getMethodName();
    }

    private static String shortClass(String c) {
        int i = c.lastIndexOf('.');
        String pkg = i > 0 ? c.substring(0, i) : "";
        String cn = i > 0 ? c.substring(i + 1) : c;
        if (pkg.length() > 22) {
            String[] parts = pkg.split("\\.");
            pkg = parts.length > 2 ? parts[0] + "." + parts[1] + ".." + parts[parts.length - 1] : pkg;
        }
        return pkg.isEmpty() ? cn : pkg + "." + cn;
    }

    private static String topN(Map<String, Integer> m, int n) {
        if (m.isEmpty()) return "-";
        List<Map.Entry<String, Integer>> l = new ArrayList<>(m.entrySet());
        l.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, l.size()); i++) {
            if (i > 0) sb.append(" ; ");
            sb.append(l.get(i).getKey()).append(" x").append(l.get(i).getValue());
        }
        return sb.toString();
    }

    private static void merge(Map<String, Integer> into, Map<String, Integer> from) {
        for (Map.Entry<String, Integer> e : from.entrySet()) into.merge(e.getKey(), e.getValue(), Integer::sum);
    }

    private static String flagStr(int flags) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < FLAG_NAMES.length; i++) {
            if ((flags & (1 << i)) != 0) {
                if (sb.length() > 0) sb.append('+');
                sb.append(FLAG_NAMES[i]);
            }
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }

    private static String fmtT(long ms) {
        long s = ms / 1000;
        return String.format(Locale.ROOT, "%d:%02d:%02d.%03d", s / 3600, (s / 60) % 60, s % 60, ms % 1000);
    }

    private static String jesc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }

    private static String csv(String s) {
        return "\"" + s.replace("\"", "'") + "\"";
    }

    // =====================================================================
    // ringkasan
    // =====================================================================
    private static String buildHeader() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== LagLens laporan ===\n");
        sb.append("Mulai sesi : ").append(LocalDateTime.now().minusSeconds((System.currentTimeMillis() - wallStartMs) / 1000)).append("\n");
        sb.append("Ambang spike: ").append(spikeNs / 1_000_000L).append(" ms\n");
        sb.append("Java        : ").append(System.getProperty("java.version")).append(" / ").append(System.getProperty("os.name")).append("\n");
        sb.append("Heap maks   : ").append(Runtime.getRuntime().maxMemory() / (1024 * 1024)).append(" MB, CPU: ").append(Runtime.getRuntime().availableProcessors()).append(" core\n");
        try { sb.append("Setelan     : ").append(Cfg.info()).append("\n"); } catch (Throwable ignored) { }
        sb.append("GC          : ");
        for (GarbageCollectorMXBean g : gcs) sb.append(g.getName()).append("; ");
        sb.append("\n");
        List<String> mods = new ArrayList<>();
        try {
            for (ModContainer m : FabricLoader.getInstance().getAllMods()) {
                if (m.getContainingMod().isPresent()) continue;
                mods.add(m.getMetadata().getId() + " " + m.getMetadata().getVersion().getFriendlyString());
            }
        } catch (Throwable ignored) { }
        mods.sort(String::compareTo);
        sb.append("Mod (").append(mods.size()).append("): ").append(String.join(", ", mods)).append("\n");
        return sb.toString();
    }

    private static void appendDropAnalysis(StringBuilder sb) {
        List<double[]> d;
        synchronized (drops) { d = new ArrayList<>(drops); }
        sb.append("\n--- DROP FRAME BERKALA (jarak mulai-ke-mulai antar frame >= ").append(String.format(Locale.ROOT, "%.0f", dropMs)).append(" ms; frames.csv) ---\n");
        sb.append(String.format(Locale.ROOT, "Frame diamati (di luar loading/warm-up): %d, drop: %d (%.2f%%)\n",
            dropFramesSeen, d.size(), dropFramesSeen > 0 ? d.size() * 100.0 / dropFramesSeen : 0));
        if (d.size() < 3) { sb.append("Belum cukup data drop.\n"); return; }
        // gabungkan drop yang berdekatan (<0.3 s) jadi satu kejadian
        List<double[]> ev = new ArrayList<>();
        for (double[] r : d) if (ev.isEmpty() || r[0] - ev.get(ev.size() - 1)[0] >= 0.3) ev.add(r);
        sb.append("Kejadian drop (digabung bila <0.3 detik): ").append(ev.size()).append("\n");
        // jarak antar kejadian
        List<Double> gaps = new ArrayList<>();
        for (int i = 1; i < ev.size(); i++) gaps.add(ev.get(i)[0] - ev.get(i - 1)[0]);
        if (gaps.size() >= 2) {
            List<Double> sg = new ArrayList<>(gaps);
            java.util.Collections.sort(sg);
            double med = sg.get(sg.size() / 2);
            int near = 0;
            for (double g : gaps) if (Math.abs(g - med) <= Math.max(0.15, med * 0.15)) near++;
            sb.append(String.format(Locale.ROOT, "Jarak antar kejadian: median %.2f dtk, p25 %.2f, p75 %.2f. %.0f%% jarak berada dalam +-15%% dari median %s\n",
                med, sg.get(sg.size() / 4), sg.get(sg.size() * 3 / 4), near * 100.0 / gaps.size(),
                near * 100.0 / gaps.size() >= 50 ? "=> POLA BERKALA (periodik)" : "=> tidak terlalu periodik"));
            int[] hb = new int[22];
            for (double g : gaps) hb[(int) Math.min(21, Math.floor(g * 2))]++;
            sb.append("Histogram jarak (bucket 0.5 dtk): ");
            for (int i = 0; i < hb.length; i++) if (hb[i] > 0) sb.append(String.format(Locale.ROOT, "%.1f-%.1fs:%d  ", i / 2.0, (i + 1) / 2.0, hb[i]));
            sb.append("\n");
        }
        // jenis drop berdasarkan lamanya interval
        int[] kinds = new int[4];
        double cpuSum = 0; int cpuN = 0, gcN = 0, outside = 0;
        for (double[] r : d) {
            double iv = r[1];
            kinds[iv < 40 ? 0 : iv < 60 ? 1 : iv < 100 ? 2 : 3]++;
            if (r[3] >= 0) { cpuSum += r[3]; cpuN++; }
            if (r[4] > 0) gcN++;
            if (r[1] - r[2] > 0.5 * r[1]) outside++;
        }
        sb.append(String.format(Locale.ROOT, "Ukuran drop: 25-40ms=%d (1 vsync terlewat), 40-60ms=%d, 60-100ms=%d, >=100ms=%d\n", kinds[0], kinds[1], kinds[2], kinds[3]));
        sb.append(String.format(Locale.ROOT, "Drop bertepatan dengan GC: %d dari %d (%.0f%%)\n", gcN, d.size(), gcN * 100.0 / d.size()));
        if (cpuN > 0) {
            double c = cpuSum / cpuN * 100;
            sb.append(String.format(Locale.ROOT, "CPU thread render saat drop: %.0f%% %s\n", c,
                c < 40 ? "(rendah = menunggu GPU/driver/present/vsync)" : "(tinggi = thread render sibuk menghitung)"));
        }
        sb.append(String.format(Locale.ROOT, "Drop yang jedanya di LUAR runTick (antar frame, mis. limiter/vsync): %d dari %d (%.0f%%)\n", outside, d.size(), outside * 100.0 / d.size()));
        sb.append("20 kejadian pertama (t_s, interval, render, cpu%, gc_ms): ");
        for (int i = 0; i < Math.min(20, ev.size()); i++) {
            double[] r = ev.get(i);
            sb.append(String.format(Locale.ROOT, "[%.1f %.0f/%.0f %s %d] ", r[0], r[1], r[2], r[3] < 0 ? "-" : String.format(Locale.ROOT, "%.0f", r[3] * 100), (long) r[4]));
        }
        sb.append("\n");
    }

    private static void safeWriteSummary(boolean fin) {
        try {
            if (framesOut != null) {
                final BufferedWriter fo = framesOut;
                if (io != null) io.submit(() -> { try { fo.flush(); } catch (Throwable ignored) { } });
            }
            writeSummary(fin);
        } catch (Throwable t) {
            System.err.println("[LagLens] summary: " + t);
        }
    }

    private static double percentile(double p) {
        long target = (long) Math.ceil(totalFrames * p);
        long acc = 0;
        for (int i = 0; i < HIST_N; i++) {
            acc += hist[i];
            if (acc >= target) return i / 2.0;
        }
        return (HIST_N - 1) / 2.0;
    }

    private static void writeSummary(boolean fin) throws IOException {
        if (dir == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append(header);
        synchronized (LOCK) {
            double secsTotal = (System.nanoTime() - sessionStartNs) / 1e9;
            sb.append(String.format(Locale.ROOT, "Durasi      : %.0f detik%s\n", secsTotal, fin ? " (final)" : " (sementara)"));
            sb.append(String.format(Locale.ROOT, "Frame       : %d, rata-rata %.1f ms (%.0f FPS), p50=%.1f p95=%.1f p99=%.1f maks=%.0f ms\n",
                totalFrames, totalFrames > 0 ? totalMs / totalFrames : 0, totalMs > 0 ? totalFrames * 1000.0 / totalMs : 0,
                percentile(0.5), percentile(0.95), percentile(0.99), maxMs));
            sb.append(String.format(Locale.ROOT, "Loading/reload (dikeluarkan dari statistik di bawah): %d frame, total %.1f detik, spike %d, terpanjang %.0f ms\n",
                loadFrames, loadMs / 1000.0, loadSpikes, loadMaxMs));
            if (playSecs > 0) {
                sb.append(String.format(Locale.ROOT, "Detik gameplay terkunci ~30 FPS (kemungkinan telat VSync 60Hz): %d dari %d (%.0f%%)%s\n",
                    lockedSecs, playSecs, lockedSecs * 100.0 / playSecs,
                    lockedSecs > 0 ? String.format(Locale.ROOT, ", CPU render saat itu rata-rata %.0f%%", lockedCpuSum / lockedSecs) : ""));
            }
            sb.append(String.format(Locale.ROOT, "Spike (>=%d ms): %d kali (%.2f%% frame)\n", spikeNs / 1_000_000L, spikeCount,
                totalFrames > 0 ? spikeCount * 100.0 / totalFrames : 0));
            if (spikeCount > 0) {
                sb.append(String.format(Locale.ROOT, "Spike yang bertepatan dengan GC: %d dari %d (total jeda GC %.0f ms)\n", spikesWithGc, spikeCount, gcSpikeMs));
                if (cpuRatioN > 0) {
                    double r = cpuRatioSumSpike / cpuRatioN * 100;
                    sb.append(String.format(Locale.ROOT, "Rata-rata CPU thread render saat spike: %.0f%% %s\n", r,
                        r < 40 ? "(rendah = thread render banyak MENUNGGU: GPU/driver/IO/lock)" : "(tinggi = thread render sibuk MENGHITUNG: CPU)"));
                }
            }
            appendDropAnalysis(sb);
            sb.append("\n--- Korelasi gerakan (status pemain vs spike) ---\n");
            sb.append("status        frame%   spike%   rata2ms   lift(>1 = lebih sering lag)\n");
            for (int i = 0; i < FLAG_NAMES.length; i++) {
                if (flagFrames[i] == 0 && flagSpikes[i] == 0) continue;
                double fp = totalFrames > 0 ? flagFrames[i] * 100.0 / totalFrames : 0;
                double sp = spikeCount > 0 ? flagSpikes[i] * 100.0 / spikeCount : 0;
                double lift = fp > 0 ? sp / fp : 0;
                sb.append(String.format(Locale.ROOT, "%-13s %6.1f   %6.1f   %7.1f   %.2f\n", FLAG_NAMES[i], fp, sp,
                    flagFrames[i] > 0 ? flagMs[i] / flagFrames[i] : 0, lift));
            }

            sb.append("\n--- Fase saat spike (dari sampel stack) ---\n").append(topN(phaseCount, 6)).append("\n");
            sb.append("\n--- Frame teratas saat spike (sampel=").append(totalSamples).append(") ---\n");
            appendRank(sb, topFrameCount, 15);
            sb.append("\n--- Mod pertama di stack saat spike ---\n");
            appendRank(sb, modFrameCount, 12);
            sb.append("\n--- Mod yang muncul di stack saat spike (inklusif) ---\n");
            appendRank(sb, modInclusive, 15);
            if (!hintCount.isEmpty()) {
                sb.append("\n--- Mixin handler yang muncul ---\n");
                appendRank(sb, hintCount, 12);
            }

            sb.append("\n--- PROFIL THREAD SIBUK (sampel tiap 40ms, seluruh sesi) ---\n");
            List<Map.Entry<String, TProf>> tl = new ArrayList<>(tprofs.entrySet());
            tl.sort((a, b) -> Long.compare(b.getValue().samples, a.getValue().samples));
            for (int ti = 0; ti < Math.min(6, tl.size()); ti++) {
                TProf tp = tl.get(ti).getValue();
                sb.append(String.format(Locale.ROOT, "[%s] sampel=%d runnable=%.0f%%\n", tl.get(ti).getKey(), tp.samples, tp.running * 100.0 / tp.samples));
                sb.append("  fase   : ").append(topN(tp.phase, 4)).append("\n");
                List<Map.Entry<String, Integer>> l = new ArrayList<>(tp.top.entrySet());
                l.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
                for (int i = 0; i < Math.min(8, l.size()); i++) {
                    sb.append(String.format(Locale.ROOT, "  %5.1f%% %s\n", l.get(i).getValue() * 100.0 / tp.samples, l.get(i).getKey()));
                }
                sb.append("  mod pertama: ").append(topN(tp.first, 5)).append("\n");
                sb.append("  mod di stack: ").append(topN(tp.incl, 8)).append("\n");
                if (!l.isEmpty()) {
                    sb.append("  stack contoh untuk ").append(l.get(0).getKey()).append(":\n");
                    String ex = tp.example.get(l.get(0).getKey());
                    if (ex != null) sb.append(ex);
                }
            }

            sb.append("\n--- OBJEK YANG MEMBEBANI CPU RENDER (regresi per detik: CPU thread render per frame vs jumlah objek) ---\n");
            sb.append("Catatan: ini KORELASI, bukan bukti sebab. 'slope' = tambahan ms CPU per frame untuk tiap +1 objek.\n");
            if (gN < 30) {
                sb.append("(belum cukup data: butuh minimal 30 detik gameplay dengan sensus aktif; kalau kosong terus, fitur sensus mati karena API)\n");
            } else {
                double ym = gSy / gN;
                double vy = gSyy / gN - ym * ym;
                sb.append(String.format(Locale.ROOT, "Detik dianalisis: %d (warm-up 30 dtk setelah join/ganti dunia/teleport dikeluarkan: %d dtk), CPU render rata-rata %.1f ms/frame (sd %.1f)\n", gN, warmSecs, ym, Math.sqrt(Math.max(0, vy))));
                for (String pre : new String[] {"mob:", "be:", "blk:"}) {
                    List<String[]> rows = new ArrayList<>();
                    List<Double> sc = new ArrayList<>();
                    for (Map.Entry<String, double[]> e : reg.entrySet()) {
                        if (!e.getKey().startsWith(pre)) continue;
                        double[] a = e.getValue();
                        double n = a[0];
                        if (n < 30 || a[6] < 15) continue;
                        double vx = a[3] / n - (a[1] / n) * (a[1] / n);
                        double vyy = a[5] / n - (a[2] / n) * (a[2] / n);
                        if (vx < 1e-6 || vyy < 1e-9) continue;
                        double cov = a[4] / n - (a[1] / n) * (a[2] / n);
                        double r = cov / Math.sqrt(vx * vyy);
                        double slope = cov / vx;
                        if (r < 0.3 || slope <= 0) continue;
                        rows.add(new String[] {e.getKey().substring(pre.length()),
                            String.format(Locale.ROOT, "r=%.2f slope=%.3fms/objek rata2=%.1f (sd %.1f) => +%.2fms bila +1 sd", r, slope, a[1] / n, Math.sqrt(vx), slope * Math.sqrt(vx))});
                        sc.add(r);
                    }
                    Integer[] idx = new Integer[rows.size()];
                    for (int i = 0; i < idx.length; i++) idx[i] = i;
                    java.util.Arrays.sort(idx, (a, b) -> Double.compare(sc.get(b), sc.get(a)));
                    sb.append(pre.equals("mob:") ? "[Mob/entity]\n" : pre.equals("be:") ? "[Block entity]\n" : "[Block]\n");
                    for (int i = 0; i < Math.min(pre.equals("blk:") ? 10 : 8, idx.length); i++) {
                        sb.append("  ").append(rows.get(idx[i])[0]).append("  ").append(rows.get(idx[i])[1]).append('\n');
                    }
                    if (idx.length == 0) sb.append("  (tidak ada yang berkorelasi >= 0.3)\n");
                }
            }
            sb.append("\n--- Detik dengan CPU render tertinggi + isi sekitarnya (baris WARM-UP = sedang loading chunk setelah join/teleport) ---\n");
            List<SecRec> wl = new ArrayList<>(worstCpu);
            wl.sort((a, b) -> Double.compare(b.avgMs, a.avgMs));
            for (SecRec r : wl) sb.append(r.text).append('\n');

            sb.append("\n--- Lokasi paling lag (per chunk 16x16; min 20 frame) ---\n");
            List<Region> rl = new ArrayList<>();
            for (Region r : regions.values()) if (r.frames >= 20) rl.add(r);
            rl.sort((a, b) -> {
                double ca = a.cpuN > 0 ? a.cpuMs / a.cpuN : 0, cb = b.cpuN > 0 ? b.cpuMs / b.cpuN : 0;
                int c = Long.compare(b.spikes, a.spikes);
                return c != 0 ? c : Double.compare(cb, ca);
            });
            for (int i = 0; i < Math.min(15, rl.size()); i++) {
                Region r = rl.get(i);
                sb.append(String.format(Locale.ROOT, "x=%.0f..%.0f z=%.0f..%.0f dim=%s  frame=%d rata2=%.1fms maks=%.0fms spike=%d cpuRender=%.1fms\n",
                    r.x, r.x + 15, r.z, r.z + 15, r.dim, r.frames, r.sumMs / r.frames, r.maxMs, r.spikes, r.cpuN > 0 ? r.cpuMs / r.cpuN : -1.0));
            }
            if (rl.isEmpty()) sb.append("(belum cukup data)\n");

            sb.append("\n--- Detik terburuk (FPS terendah) ---\n");
            List<SecRec> sl = new ArrayList<>(worstSecs);
            sl.sort((a, b) -> Double.compare(b.avgMs, a.avgMs));
            for (SecRec r : sl) sb.append(r.text).append('\n');

            sb.append("\n--- Spike terburuk (").append(worstSpikes.size()).append(" teratas) ---\n");
            List<SpikeRec> pl = new ArrayList<>(worstSpikes);
            pl.sort((a, b) -> Double.compare(b.durMs, a.durMs));
            int n = 1;
            for (SpikeRec r : pl) sb.append(r.text.replaceFirst("^#", "#" + (n++))).append('\n');
        }
        byte[] data = sb.toString().getBytes(StandardCharsets.UTF_8);
        Path tmp = sessionDir.resolve("summary.tmp");
        Files.write(tmp, data);
        Files.move(tmp, sessionDir.resolve("summary.txt"), StandardCopyOption.REPLACE_EXISTING);
        Path tmp2 = dir.resolve("latest-summary.tmp");
        Files.write(tmp2, data);
        Files.move(tmp2, dir.resolve("latest-summary.txt"), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void appendRank(StringBuilder sb, Map<String, Integer> m, int n) {
        if (m.isEmpty()) {
            sb.append("(tidak ada data)\n");
            return;
        }
        List<Map.Entry<String, Integer>> l = new ArrayList<>(m.entrySet());
        l.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        int total = 0;
        for (Map.Entry<String, Integer> e : l) total += e.getValue();
        for (int i = 0; i < Math.min(n, l.size()); i++) {
            sb.append(String.format(Locale.ROOT, "%5.1f%%  %s\n", l.get(i).getValue() * 100.0 / Math.max(1, totalSamples > 0 && m != topFrameCount && m != modFrameCount ? totalSamples : total),
                l.get(i).getKey()));
        }
    }
}
