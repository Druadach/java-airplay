package com.github.serezhka.airplay.launcher;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class ServerProcessManager implements AutoCloseable {
    enum State {
        STOPPED,
        STARTING,
        RUNNING,
        STOPPING,
        FAILED
    }

    enum Detail {
        SERVICE_STOPPED,
        STARTING_SERVICE,
        WAITING_FOR_CONTROL,
        START_FAILED,
        STOPPING_SERVICE,
        FULLSCREEN_MODE,
        WINDOWED_MODE,
        SERVICE_RUNNING,
        SERVICE_INITIALIZING,
        CONTROL_UNAVAILABLE,
        ABNORMAL_EXIT
    }

    enum LogType {
        RAW,
        PROCESS_STARTED,
        QUIT_ACCEPTED,
        QUIT_FALLBACK,
        SWITCHED_FULLSCREEN,
        SWITCHED_WINDOWED,
        CONTROL_DISCONNECTED,
        LOG_READ_FAILED,
        PROCESS_EXITED,
        LISTENER_FAILED
    }

    record LogEntry(LogType type, Object argument1, Object argument2) {
        static LogEntry raw(String line) {
            return new LogEntry(LogType.RAW, line, null);
        }

        static LogEntry message(LogType type, Object... arguments) {
            Object first = arguments.length > 0 ? arguments[0] : null;
            Object second = arguments.length > 1 ? arguments[1] : null;
            return new LogEntry(type, first, second);
        }
    }

    record Snapshot(
            State state,
            long pid,
            boolean controlConnected,
            boolean fullscreenAvailable,
            boolean fullscreen,
            Instant startedAt,
            Detail detail,
            Object detailArgument) {

        static Snapshot stopped() {
            return new Snapshot(
                    State.STOPPED, 0, false, false, false, null, Detail.SERVICE_STOPPED, null);
        }

        String uptime() {
            if (startedAt == null) {
                return "--:--:--";
            }
            Duration duration = Duration.between(startedAt, Instant.now());
            long seconds = Math.max(0, duration.toSeconds());
            return "%02d:%02d:%02d".formatted(seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
    }

    private record ControlSession(int port, String token) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Object monitor = new Object();
    private final Path baseDirectory;
    private final Path javaExecutable;
    private final Path configuration;
    private final ControlClient controlClient = new ControlClient();
    private final Consumer<Snapshot> stateListener;
    private final Consumer<LogEntry> logListener;
    private final ExecutorService lifecycleExecutor = Executors.newSingleThreadExecutor(
            namedDaemonFactory("airplay-launcher-lifecycle"));
    private final ScheduledExecutorService statusExecutor = Executors.newSingleThreadScheduledExecutor(
            namedDaemonFactory("airplay-launcher-status"));

    private Process process;
    private ControlSession controlSession;
    private Snapshot snapshot = Snapshot.stopped();
    private volatile LauncherSettings activeSettings;
    private boolean expectedStop;
    private boolean closed;
    private long generation;
    private final Duration startupTimeout;
    private boolean timedOut;

    ServerProcessManager(
            Path baseDirectory,
            Path configuration,
            Consumer<Snapshot> stateListener,
            Consumer<LogEntry> logListener) {
        this(baseDirectory, configuration, stateListener, logListener, Duration.ofSeconds(45));
    }

    ServerProcessManager(Path baseDirectory, Path configuration, Consumer<Snapshot> stateListener,
                         Consumer<LogEntry> logListener, Duration startupTimeout) {
        this(baseDirectory, baseDirectory.toAbsolutePath().normalize().resolve("jre/bin/javaw.exe"),
                configuration, stateListener, logListener, startupTimeout);
    }

    ServerProcessManager(Path baseDirectory, Path javaExecutable, Path configuration,
                         Consumer<Snapshot> stateListener, Consumer<LogEntry> logListener,
                         Duration startupTimeout) {
        this.startupTimeout = startupTimeout;
        this.baseDirectory = baseDirectory.toAbsolutePath().normalize();
        this.javaExecutable = javaExecutable.toAbsolutePath().normalize();
        this.configuration = configuration.toAbsolutePath().normalize();
        this.stateListener = Objects.requireNonNull(stateListener, "stateListener");
        this.logListener = Objects.requireNonNull(logListener, "logListener");
        statusExecutor.scheduleWithFixedDelay(this::pollStatus, 300, 700, TimeUnit.MILLISECONDS);
    }

    Snapshot snapshot() {
        synchronized (monitor) {
            return snapshot;
        }
    }

    CompletableFuture<Void> startAsync() {
        return runLifecycle(this::startBlocking);
    }

    LauncherSettings activeSettings() {
        return activeSettings;
    }

    CompletableFuture<Void> stopAsync() {
        return runLifecycle(this::stopBlocking);
    }

    boolean isProcessRunning() {
        synchronized (monitor) {
            return process != null && process.isAlive();
        }
    }

    CompletableFuture<Void> restartAsync() {
        return runLifecycle(() -> {
            LauncherSettings settings = new ConfigStore(configuration).load();
            PlayerOption.fromImplementation(settings.playerImplementation())
                    .requireAvailable(baseDirectory, System.getenv("PATH"));
            stopBlocking();
            startBlocking();
        });
    }

    CompletableFuture<Boolean> setFullscreenAsync(boolean fullscreen) {
        return CompletableFuture.supplyAsync(() -> setFullscreen(fullscreen), lifecycleExecutor);
    }

    private CompletableFuture<Void> runLifecycle(CheckedRunnable action) {
        return CompletableFuture.runAsync(() -> {
            try {
                action.run();
            } catch (Exception exception) {
                throw new CompletionException(exception);
            }
        }, lifecycleExecutor);
    }

    private void startBlocking() throws IOException {
        synchronized (monitor) {
            if (closed) {
                throw new LauncherIOException(LauncherMessages.Key.ERROR_LAUNCHER_CLOSING);
            }
            if (process != null && process.isAlive()) {
                return;
            }
        }
        requireFile(javaExecutable, LauncherMessages.Key.ERROR_MISSING_JAVA_RUNTIME);
        requireFile(configuration, LauncherMessages.Key.ERROR_MISSING_CONFIGURATION);

        LauncherSettings settings = new ConfigStore(configuration).load();
        Path serverJar = serverJar(settings);
        requireFile(serverJar, LauncherMessages.Key.ERROR_MISSING_SERVER_JAR);
        ControlSession newSession = new ControlSession(0, randomToken());
        long newGeneration;
        synchronized (monitor) {
            expectedStop = false;
            timedOut = false;
            newGeneration = ++generation;
            snapshot = new Snapshot(
                    State.STARTING, 0, false, false, false, Instant.now(),
                    Detail.STARTING_SERVICE, null);
        }
        publishSnapshot();

        List<String> command = List.of(
                javaExecutable.toString(),
                "-Dfile.encoding=UTF-8",
                // JmDNS opens its mDNS socket through a dual-stack DatagramChannel.
                // On Windows that makes MulticastSocket.setNetworkInterface fail with
                // "SocketException: Invalid argument: setsockopt"; JmDNS.create() then throws
                // for every interface and the receiver answers no mDNS query at all, so
                // Apple devices never list this PC. Force the IPv4 stack.
                "-Djava.net.preferIPv4Stack=true",
                "-jar",
                serverJar.toString(),
                "--spring.config.additional-location=" + configuration.toUri(),
                "--spring.output.ansi.enabled=NEVER",
                "--logging.file.name=",
                "--airplay.tray-enabled=false",
                "--launcher.control.enabled=true",
                "--launcher.control.port=" + newSession.port(),
                "--launcher.control.token=" + newSession.token());
        ProcessBuilder processBuilder = new ProcessBuilder(command)
                .directory(baseDirectory.toFile())
                .redirectErrorStream(true);
        configureEnvironment(processBuilder);

        try {
            PlayerOption.fromImplementation(settings.playerImplementation())
                    .requireAvailable(baseDirectory, System.getenv("PATH"));
            activeSettings = settings;
            Process startedProcess = processBuilder.start();
            boolean rejectStartedProcess;
            synchronized (monitor) {
                rejectStartedProcess = closed;
                if (!rejectStartedProcess) {
                    process = startedProcess;
                    controlSession = newSession;
                    snapshot = new Snapshot(
                            State.STARTING,
                            startedProcess.pid(),
                            false,
                            false,
                            false,
                            Instant.now(),
                            Detail.WAITING_FOR_CONTROL,
                            null);
                }
            }
            if (rejectStartedProcess) {
                terminateProcessTreeForcibly(startedProcess);
                throw new LauncherIOException(
                        LauncherMessages.Key.ERROR_LAUNCHER_CLOSED_DURING_START);
            }
            statusExecutor.schedule(() -> runLifecycle(() -> {
                synchronized (monitor) {
                    if (generation != newGeneration || process != startedProcess || expectedStop
                            || snapshot.state() != State.STARTING) {
                        return;
                    }
                    timedOut = true;
                }
                stopBlocking();
            }), startupTimeout.toMillis(), TimeUnit.MILLISECONDS);
            publishSnapshot();
            startLogReader(startedProcess, newGeneration);
            startedProcess.onExit().thenAccept(exited -> handleProcessExit(exited, newGeneration));
        } catch (IOException exception) {
            synchronized (monitor) {
                process = null;
                controlSession = null;
                snapshot = new Snapshot(State.FAILED, 0, false, false, false, null,
                        Detail.START_FAILED, exception);
            }
            publishSnapshot();
            throw exception;
        }
    }

    private Path serverJar(LauncherSettings settings) {
        String implementation = settings.playerImplementation();
        if (!"gstreamer".equals(implementation) && !"ffmpeg".equals(implementation)) {
            throw new LauncherInputException(
                    LauncherMessages.Key.VALIDATION_PLAYER, implementation);
        }
        return baseDirectory.resolve("java-airplay-" + implementation + ".jar");
    }

    private void stopBlocking() {
        Process target;
        ControlSession session;
        Map<Long, ProcessHandle> descendants = new LinkedHashMap<>();
        synchronized (monitor) {
            target = process;
            session = controlSession;
            if (target == null || !target.isAlive()) {
                process = null;
                controlSession = null;
                snapshot = Snapshot.stopped();
                publishSnapshotLater(snapshot);
                return;
            }
            expectedStop = true;
            snapshot = new Snapshot(
                    State.STOPPING,
                    target.pid(),
                    snapshot.controlConnected(),
                    snapshot.fullscreenAvailable(),
                    snapshot.fullscreen(),
                    snapshot.startedAt(),
                    Detail.STOPPING_SERVICE,
                    null);
        }
        publishSnapshot();
        rememberDescendants(target, descendants);

        boolean accepted = false;
        if (session != null && session.port() != 0) {
            try {
                controlClient.quit(session.port(), session.token());
                accepted = true;
                logMessage(LogType.QUIT_ACCEPTED);
            } catch (IOException exception) {
                logMessage(LogType.QUIT_FALLBACK, exception);
            }
        }
        if (!accepted || !waitFor(target, 6_000)) {
            rememberDescendants(target, descendants);
            terminateDescendants(descendants, false);
            target.destroy();
        }
        if (!waitFor(target, 800)) {
            rememberDescendants(target, descendants);
            terminateDescendants(descendants, true);
            target.destroyForcibly();
            waitFor(target, 500);
        }
        terminateDescendants(descendants, true);
    }

    private boolean setFullscreen(boolean fullscreen) {
        ControlSession session;
        Process target;
        synchronized (monitor) {
            session = controlSession;
            target = process;
        }
        if (session == null || session.port() == 0 || target == null || !target.isAlive()) {
            throw new CompletionException(
                    new LauncherInputException(LauncherMessages.Key.ERROR_SERVICE_NOT_RUNNING));
        }
        try {
            boolean actual = controlClient.setFullscreen(session.port(), session.token(), fullscreen);
            synchronized (monitor) {
                if (session.equals(controlSession) && !expectedStop
                        && snapshot.state() != State.STOPPING) {
                    snapshot = new Snapshot(
                            snapshot.state(), snapshot.pid(), true, true, actual,
                            snapshot.startedAt(), actual ? Detail.FULLSCREEN_MODE : Detail.WINDOWED_MODE, null);
                }
            }
            logMessage(actual ? LogType.SWITCHED_FULLSCREEN : LogType.SWITCHED_WINDOWED);
            publishSnapshot();
            return actual;
        } catch (IOException exception) {
            throw new CompletionException(exception);
        }
    }

    private void pollStatus() {
        Process target;
        ControlSession session;
        synchronized (monitor) {
            target = process;
            session = controlSession;
            if (expectedStop || snapshot.state() == State.STOPPING) {
                return;
            }
        }
        if (target == null || session == null || session.port() == 0 || !target.isAlive()) {
            return;
        }

        try {
            ControlClient.Status status = controlClient.status(session.port(), session.token());
            synchronized (monitor) {
                if (target != process || !session.equals(controlSession) || expectedStop
                        || snapshot.state() == State.STOPPING) {
                    return;
                }
                State state = status.running() ? State.RUNNING : State.STARTING;
                snapshot = new Snapshot(
                        state,
                        target.pid(),
                        true,
                        status.fullscreenAvailable(),
                        status.fullscreen(),
                        snapshot.startedAt(),
                        status.running() ? Detail.SERVICE_RUNNING : Detail.SERVICE_INITIALIZING,
                        null);
            }
            publishSnapshot();
        } catch (IOException exception) {
            boolean changed;
            synchronized (monitor) {
                if (target != process || !session.equals(controlSession) || expectedStop
                        || snapshot.state() == State.STOPPING) {
                    return;
                }
                changed = snapshot.controlConnected();
                snapshot = new Snapshot(
                        snapshot.state() == State.RUNNING ? State.RUNNING : State.STARTING,
                        target.pid(),
                        false,
                        false,
                        snapshot.fullscreen(),
                        snapshot.startedAt(),
                        snapshot.state() == State.RUNNING
                                ? Detail.CONTROL_UNAVAILABLE : Detail.WAITING_FOR_CONTROL,
                        null);
            }
            if (changed) {
                logMessage(LogType.CONTROL_DISCONNECTED, exception);
            }
            publishSnapshot();
        }
    }

    private void startLogReader(Process target, long processGeneration) {
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(target.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    synchronized (monitor) {
                        if (generation != processGeneration) {
                            return;
                        }
                    }
                    if (line.matches("AIRPLAY_CONTROL_PORT=[0-9]{1,5}")) {
                        int port = Integer.parseInt(line.substring(line.indexOf('=') + 1));
                        synchronized (monitor) {
                            if (process != target || generation != processGeneration || expectedStop
                                    || controlSession.port() != 0 || port < 1 || port > 65535) {
                                continue;
                            }
                            controlSession = new ControlSession(port, controlSession.token());
                        }
                        logMessage(LogType.PROCESS_STARTED, target.pid(), port);
                        pollStatus();
                        continue;
                    }
                    logRaw(line);
                }
            } catch (IOException exception) {
                if (target.isAlive()) {
                    logMessage(LogType.LOG_READ_FAILED, exception);
                }
            }
        }, "airplay-server-log-" + target.pid());
        thread.setDaemon(true);
        thread.start();
    }

    private void handleProcessExit(Process exited, long processGeneration) {
        Snapshot next;
        synchronized (monitor) {
            if (process != exited || generation != processGeneration) {
                return;
            }
            int exitCode = exited.exitValue();
            boolean normal = expectedStop || exitCode == 0;
            process = null;
            controlSession = null;
            next = timedOut
                    ? new Snapshot(State.FAILED, 0, false, false, false, null, Detail.START_FAILED,
                            new LauncherIOException(LauncherMessages.Key.ERROR_START_TIMEOUT, startupTimeout.toSeconds()))
                    : normal
                    ? Snapshot.stopped()
                    : new Snapshot(State.FAILED, 0, false, false, false, null,
                            Detail.ABNORMAL_EXIT, Integer.toString(exitCode));
            snapshot = next;
        }
        logMessage(LogType.PROCESS_EXITED, exited.exitValue());
        publishSnapshotLater(next);
    }

    private void configureEnvironment(ProcessBuilder builder) {
        Path javaBin = javaExecutable.getParent();
        Path javaHome = javaBin.getParent();
        Path gstreamer = baseDirectory.resolve("gstreamer");
        Path gstreamerBin = gstreamer.resolve("bin");
        String originalPath = builder.environment().getOrDefault("PATH", "");
        builder.environment().put("PATH",
                javaBin + File.pathSeparator + gstreamerBin + File.pathSeparator + originalPath);
        builder.environment().put("JAVA_HOME", javaHome.toString());
        builder.environment().put("GSTREAMER_PATH", gstreamer.toString());
        builder.environment().put("GST_PLUGIN_PATH", gstreamer.resolve("lib/gstreamer-1.0").toString());
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static void requireFile(Path path, LauncherMessages.Key messageKey) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new LauncherIOException(messageKey, path);
        }
    }

    private static boolean waitFor(Process process, long timeoutMillis) {
        try {
            return process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void rememberDescendants(Process target, Map<Long, ProcessHandle> descendants) {
        target.descendants().forEach(process -> descendants.put(process.pid(), process));
    }

    private static void terminateDescendants(
            Map<Long, ProcessHandle> descendants,
            boolean forcibly) {
        List<ProcessHandle> ordered = new ArrayList<>(descendants.values());
        Map<ProcessHandle, Integer> depths = new LinkedHashMap<>();
        for (ProcessHandle handle : ordered) {
            depths.put(handle, processDepth(handle));
        }
        ordered.sort(Comparator.comparingInt(depths::get).reversed());
        for (ProcessHandle descendant : ordered) {
            if (descendant.isAlive()) {
                if (forcibly) {
                    descendant.destroyForcibly();
                } else {
                    descendant.destroy();
                }
            }
        }
    }

    private static void terminateProcessTreeForcibly(Process target) {
        Map<Long, ProcessHandle> descendants = new LinkedHashMap<>();
        rememberDescendants(target, descendants);
        terminateDescendants(descendants, true);
        if (target.isAlive()) {
            target.destroyForcibly();
            waitFor(target, 500);
        }
    }

    private static int processDepth(ProcessHandle process) {
        int depth = 0;
        ProcessHandle current = process;
        while (depth < 64) {
            var parent = current.parent();
            if (parent.isEmpty()) {
                break;
            }
            current = parent.get();
            depth++;
        }
        return depth;
    }

    private void publishSnapshot() {
        Snapshot current = snapshot();
        publishSnapshotLater(current);
    }

    private void publishSnapshotLater(Snapshot current) {
        try {
            stateListener.accept(current);
        } catch (RuntimeException exception) {
            logMessage(LogType.LISTENER_FAILED, exception);
        }
    }

    private void logRaw(String message) {
        publishLog(LogEntry.raw(message));
    }

    private void logMessage(LogType type, Object... arguments) {
        publishLog(LogEntry.message(type, arguments));
    }

    private void publishLog(LogEntry entry) {
        try {
            logListener.accept(entry);
        } catch (RuntimeException ignored) {
            // A failed view must not take down the managed service.
        }
    }

    private static ThreadFactory namedDaemonFactory(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    @Override
    public void close() {
        Process target;
        synchronized (monitor) {
            closed = true;
            target = process;
        }
        statusExecutor.shutdownNow();
        lifecycleExecutor.shutdownNow();
        if (target != null && target.isAlive()) {
            terminateProcessTreeForcibly(target);
        }
    }

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
