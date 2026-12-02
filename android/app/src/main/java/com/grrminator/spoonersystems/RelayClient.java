package com.grrminator.spoonersystems;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The Spooner-PC side of SpoonerRelay, for Android. Talks to the game PC's relay ("source")
 * with exactly the same protocol as SpoonerRelay's Sink.cs, so the game PC needs no changes.
 *
 * Channels (one TCP connection each, after the handshake):
 *   state  game PC says whether Star Citizen is running            -> Listener.onGameRunning
 *   log    live Game.log                                            -> mirror/LIVE/Game.log
 *   cfg    USER.cfg       (game PC is the master copy)              -> mirror/LIVE/USER.cfg
 *   binds  actionmaps.xml (game PC is the master copy)              -> mirror/LIVE/user/client/0/Profiles/default/actionmaps.xml
 *   keys   key presses to the game PC                               <- pressKey()
 *   grpc   game telemetry, tunnelled: listens on 127.0.0.1:50051 here
 *
 * Plain Java (no Android classes), so it can be tested off-device.
 */
public final class RelayClient {

    public interface Listener {
        void onStatus(String text);
        void onGameRunning(boolean running);
        void onLog(String line);
    }

    static final String MAGIC = "SPOONER-RELAY/1";
    static final int MAX_FRAME = 4 * 1024 * 1024;
    static final int MAX_FILE = 3 * 1024 * 1024;

    final String host;
    final int port;
    final String token;
    final File mirrorBuild;      // <mirror>/LIVE
    final File stateDir;         // where the log-resume marker lives
    final int localGrpcPort;
    final Listener listener;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean stateUp, logUp, cfgUp, bindsUp, keysUp, gameRunning;
    private final AtomicInteger grpcConns = new AtomicInteger();
    private final AtomicInteger keysSent = new AtomicInteger();
    private final LinkedBlockingQueue<byte[]> keyQueue = new LinkedBlockingQueue<>(512);
    private ServerSocket grpcServer;
    private final java.util.List<Thread> threads = new java.util.ArrayList<>();
    private final java.util.Set<Socket> open = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public RelayClient(String host, int port, String token, File mirrorRoot, File stateDir, int localGrpcPort, Listener listener) {
        this.host = host;
        this.port = port;
        this.token = token;
        this.mirrorBuild = new File(mirrorRoot, "LIVE");
        this.stateDir = stateDir;
        this.localGrpcPort = localGrpcPort;
        this.listener = listener;
    }

    public File userCfg() { return new File(mirrorBuild, "USER.cfg"); }
    public File actionMaps() { return new File(mirrorBuild, "user/client/0/Profiles/default/actionmaps.xml"); }
    public File gameLog() { return new File(mirrorBuild, "Game.log"); }
    public boolean isGameRunning() { return gameRunning; }
    /** True while the game PC's relay is reachable (its 2-second heartbeat is arriving). */
    public boolean isConnected() { return stateUp; }

    // ------------------------------------------------------------------ start / stop

    public synchronized void start() {
        if (!running.compareAndSet(false, true)) return;
        mirrorBuild.mkdirs();
        new File(mirrorBuild, "Bin64").mkdirs();
        stateDir.mkdirs();
        spawn("relay-state", () -> reconnect("state", this::stateLoop, v -> { stateUp = v; if (!v) setGame(false); }));
        spawn("relay-log", () -> reconnect("log", this::logLoop, v -> logUp = v));
        spawn("relay-cfg", () -> reconnect("cfg", (s, in, out) -> fileSync(in, out, userCfg(), "USER.cfg"), v -> cfgUp = v));
        spawn("relay-binds", () -> reconnect("binds", (s, in, out) -> fileSync(in, out, actionMaps(), "keybinds"), v -> bindsUp = v));
        spawn("relay-keys", () -> reconnect("keys", this::keysLoop, v -> keysUp = v));
        spawn("relay-grpc", this::grpcListener);
        status();
    }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) return;
        try { if (grpcServer != null) grpcServer.close(); } catch (IOException ignored) { }
        for (Thread t : threads) t.interrupt();
        threads.clear();
        for (Socket s : open) closeQuietly(s);        // unblocks threads waiting in socket reads
        open.clear();
        setGame(false);
    }

    private void spawn(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        threads.add(t);
        t.start();
    }

    // ------------------------------------------------------------------ status

    private void status() {
        String s = "Game PC " + host + " | game " + (!stateUp ? "?" : gameRunning ? "running" : "off")
                + " | log " + (logUp ? "live" : "down") + " | cfg " + (cfgUp ? "synced" : "down")
                + " | binds " + (bindsUp ? "synced" : "down") + " | keys " + (keysUp ? keysSent.get() : "down")
                + " | gRPC " + grpcConns.get();
        listener.onStatus(s);
    }

    private void setGame(boolean r) {
        if (r != gameRunning) {
            gameRunning = r;
            listener.onGameRunning(r);
            log("game PC says Star Citizen is " + (r ? "running" : "not running"));
        }
        status();
    }

    void log(String m) {
        listener.onLog(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date()) + " [relay] " + m);
    }

    // ------------------------------------------------------------------ protocol

    interface Body { void run(Socket s, DataInputStream in, OutputStream out) throws Exception; }
    interface Flag { void set(boolean up); }

    private void reconnect(String ch, Body body, Flag up) {
        long delay = 1000;
        while (running.get()) {
            Socket s = connect(ch);
            if (s != null) {
                delay = 1000;
                up.set(true);
                status();
                try {
                    open.add(s);
                    body.run(s, new DataInputStream(s.getInputStream()), s.getOutputStream());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    if (running.get()) log(ch + ": " + e.getMessage());
                } finally {
                    open.remove(s);
                    closeQuietly(s);
                    up.set(false);
                    status();
                }
            }
            try { Thread.sleep(delay); } catch (InterruptedException e) { return; }
            delay = Math.min(delay * 2, 15000);
        }
    }

    /** Connect, authenticate and pick a channel. Null if refused or unreachable. */
    Socket connect(String ch) {
        Socket s = new Socket();
        try {
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(host, port), 6000);
            s.setSoTimeout(6000);
            OutputStream out = s.getOutputStream();
            out.write((MAGIC + "\nTOKEN " + token + "\nCHAN " + ch + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            String reply = readLine(s.getInputStream());
            if (!"OK".equals(reply)) { closeQuietly(s); return null; }
            s.setSoTimeout(0);
            return s;
        } catch (IOException e) {
            closeQuietly(s);
            return null;
        }
    }

    static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        while (sb.length() < 300) {
            int b = in.read();
            if (b < 0) return null;
            if (b == '\n') return sb.toString().replace("\r", "");
            sb.append((char) b);
        }
        return null;
    }

    static void writeFrame(OutputStream out, char type, byte[] payload) throws IOException {
        byte[] h = new byte[5];
        h[0] = (byte) type;
        int n = payload.length;
        h[1] = (byte) (n >>> 24); h[2] = (byte) (n >>> 16); h[3] = (byte) (n >>> 8); h[4] = (byte) n;
        synchronized (out) {
            out.write(h);
            if (n > 0) out.write(payload);
            out.flush();
        }
    }

    /** Returns {type, payload} or null at end of stream. */
    static Object[] readFrame(DataInputStream in) throws IOException {
        int type;
        try { type = in.readUnsignedByte(); } catch (EOFException e) { return null; }
        int len = in.readInt();
        if (len < 0 || len > MAX_FRAME) throw new IOException("bad frame length " + len);
        byte[] p = new byte[len];
        in.readFully(p);
        return new Object[]{(char) type, p};
    }

    // ------------------------------------------------------------------ state

    private void stateLoop(Socket s, DataInputStream in, OutputStream out) throws Exception {
        s.setSoTimeout(8000);       // heartbeat every 2 s from the game PC; 8 s of silence means the link is dead
        for (;;) {
            Object[] f;
            try { f = readFrame(in); }
            catch (java.net.SocketTimeoutException e) { throw new IOException("no heartbeat from the game PC for 8 s"); }
            if (f == null) return;
            if ((char) f[0] != 'S' || ((byte[]) f[1]).length != 1) continue;
            setGame(((byte[]) f[1])[0] == 1);
        }
    }

    // ------------------------------------------------------------------ log

    private void logLoop(Socket s, DataInputStream in, OutputStream out) throws Exception {
        File ticksFile = new File(stateDir, "mirror-log.ticks");
        long ticks = 0;
        try { ticks = Long.parseLong(readText(ticksFile).trim()); } catch (Exception ignored) { }
        File logFile = gameLog();
        logFile.getParentFile().mkdirs();
        try (RandomAccessFile raf = new RandomAccessFile(logFile, "rw")) {
            raf.seek(raf.length());
            byte[] r = new byte[16];
            putLong(r, 0, raf.length());
            putLong(r, 8, ticks);
            writeFrame(out, 'R', r);
            for (;;) {
                Object[] f = readFrame(in);
                if (f == null) return;
                char t = (char) f[0];
                byte[] p = (byte[]) f[1];
                if (t == 'X') {
                    raf.setLength(0);
                    raf.seek(0);
                    writeText(ticksFile, Long.toString(getLong(p, 0)));
                    log("new game session: mirror Game.log reset");
                } else if (t == 'D') {
                    raf.write(p);
                }
            }
        }
    }

    // ------------------------------------------------------------------ USER.cfg / actionmaps.xml (Spooner PC side)

    /**
     * Same rules as SpoonerRelay's FileSync.cs, Spooner-PC side: the game PC sends its copy first and it
     * always wins; nothing is sent from here until that has arrived. After that, changes made here
     * (Spooner's SWITCH ON TELEMETRY / ADD KEYBOARD KEYS) are offered to the game PC, which checks them.
     */
    private void fileSync(DataInputStream in, OutputStream out, File path, String label) throws Exception {
        final String[] agreed = {null};          // hash both sides agree on ("-" = no file)
        final AtomicBoolean synced = new AtomicBoolean(false);
        final Object gate = new Object();
        final AtomicBoolean done = new AtomicBoolean(false);

        Thread sender = new Thread(() -> {
            try {
                while (!done.get()) {
                    Thread.sleep(1000);                       // light polling; the file only changes when Spooner edits it
                    if (!synced.get()) continue;
                    byte[] data = path.isFile() ? readBytes(path) : null;
                    if (data == null || data.length > MAX_FILE) continue;   // deletions here are not passed on
                    String h = hash(data);
                    synchronized (gate) {
                        if (h.equals(agreed[0])) continue;
                        writeFrame(out, 'F', data);
                        agreed[0] = h;
                    }
                    log("sent " + label + " to the game PC (" + data.length + " bytes)");
                }
            } catch (InterruptedException ignored) {
            } catch (IOException e) {
                if (!done.get()) log(label + " send: " + e.getMessage());
            }
        }, "relay-" + label + "-send");
        sender.setDaemon(true);
        sender.start();

        try {
            for (;;) {
                Object[] f = readFrame(in);
                if (f == null) return;
                char t = (char) f[0];
                if (t != 'F' && t != 'N') continue;
                byte[] data = t == 'F' ? (byte[]) f[1] : null;
                if (data != null && data.length > MAX_FILE) continue;
                String h = hash(data);
                synchronized (gate) {
                    byte[] local = path.isFile() ? readBytes(path) : null;
                    if (!h.equals(agreed[0]) && !hash(local).equals(h)) {
                        if (local != null) backup(path);
                        if (data == null) {
                            path.delete();
                            log("removed mirror " + label + " (the game PC has none)");
                        } else {
                            path.getParentFile().mkdirs();
                            File tmp = new File(path.getPath() + ".relay-tmp");
                            writeBytes(tmp, data);
                            if (!tmp.renameTo(path)) { path.delete(); if (!tmp.renameTo(path)) throw new IOException("could not replace " + path); }
                            log("applied " + label + " from the game PC (" + data.length + " bytes)");
                        }
                    }
                    agreed[0] = h;
                }
                synced.set(true);
            }
        } finally {
            done.set(true);
            sender.interrupt();
        }
    }

    // ------------------------------------------------------------------ keys

    /** Queue one key event for the game PC. scan = set-1 scan code, 0x100 = extended. */
    public void keyEvent(boolean down, int scan) {
        keyQueue.offer(new byte[]{(byte) (down ? 1 : 0), (byte) (scan & 0xFF), (byte) (scan >> 8)});
    }

    public boolean keysConnected() { return keysUp; }

    private void keysLoop(Socket s, DataInputStream in, OutputStream out) throws Exception {
        keyQueue.clear();                                  // drop anything queued while the link was down
        // watch for the game PC closing the link (e.g. key forwarding switched off there)
        AtomicBoolean closed = new AtomicBoolean(false);
        Thread watch = new Thread(() -> { try { while (in.read() >= 0) { } } catch (IOException ignored) { } closed.set(true); }, "relay-keys-watch");
        watch.setDaemon(true);
        watch.start();
        while (!closed.get()) {
            byte[] k = keyQueue.poll(500, TimeUnit.MILLISECONDS);
            if (k == null) continue;
            writeFrame(out, 'K', k);
            if (k[0] == 1) { keysSent.incrementAndGet(); status(); }
        }
        throw new IOException("the game PC closed the key link (is \"Press keys sent from the Spooner PC\" on?)");
    }

    // ------------------------------------------------------------------ gRPC tunnel

    private void grpcListener() {
        try {
            grpcServer = new ServerSocket();
            grpcServer.setReuseAddress(true);
            grpcServer.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), localGrpcPort));
        } catch (IOException e) {
            log("cannot listen on 127.0.0.1:" + localGrpcPort + ": " + e.getMessage());
            return;
        }
        while (running.get()) {
            Socket local;
            try { local = grpcServer.accept(); } catch (IOException e) { return; }
            Thread t = new Thread(() -> tunnel(local), "relay-grpc-conn");
            t.setDaemon(true);
            t.start();
        }
    }

    private void tunnel(Socket local) {
        Socket up = connect("grpc");
        if (up == null) { closeQuietly(local); return; }
        open.add(local); open.add(up);
        grpcConns.incrementAndGet();
        status();
        try {
            local.setTcpNoDelay(true);
            Thread a = pump(local, up), b = pump(up, local);
            a.join();
            b.join();
        } catch (Exception ignored) {
        } finally {
            open.remove(local); open.remove(up);
            closeQuietly(local);
            closeQuietly(up);
            grpcConns.decrementAndGet();
            status();
        }
    }

    private static Thread pump(Socket from, Socket to) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[65536];
            try {
                InputStream in = from.getInputStream();
                OutputStream out = to.getOutputStream();
                for (int n; (n = in.read(buf)) > 0; ) { out.write(buf, 0, n); out.flush(); }
            } catch (IOException ignored) {
            } finally {
                closeQuietly(from);
                closeQuietly(to);
            }
        }, "relay-pump");
        t.setDaemon(true);
        t.start();
        return t;
    }

    // ------------------------------------------------------------------ "Test connection"

    /** True if the game PC answers and the token matches. */
    public static boolean test(String host, int port, String token) {
        RelayClient c = new RelayClient(host, port, token, new File("."), new File("."), 0, new Listener() {
            public void onStatus(String t) { }
            public void onGameRunning(boolean r) { }
            public void onLog(String l) { }
        });
        Socket s = c.connect("ping");
        if (s == null) return false;
        closeQuietly(s);
        return true;
    }

    // ------------------------------------------------------------------ helpers

    static void closeQuietly(Socket s) { try { if (s != null) s.close(); } catch (IOException ignored) { } }

    static void putLong(byte[] b, int off, long v) { for (int i = 7; i >= 0; i--) { b[off + i] = (byte) v; v >>>= 8; } }

    static long getLong(byte[] b, int off) { long v = 0; for (int i = 0; i < 8; i++) v = (v << 8) | (b[off + i] & 0xFF); return v; }

    static String hash(byte[] d) {
        if (d == null) return "-";
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(d);
            StringBuilder sb = new StringBuilder();
            for (byte x : h) sb.append(String.format("%02X", x));
            return sb.toString();
        } catch (Exception e) { return Arrays.toString(d); }
    }

    static byte[] readBytes(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            return b.toByteArray();
        }
    }

    static void writeBytes(File f, byte[] d) throws IOException { try (OutputStream o = new FileOutputStream(f)) { o.write(d); } }

    static String readText(File f) throws IOException { return new String(readBytes(f), StandardCharsets.UTF_8); }

    static void writeText(File f, String s) throws IOException { writeBytes(f, s.getBytes(StandardCharsets.UTF_8)); }

    /** USER.cfg.relay-bak-<date>, last 5 kept - same as the PC relay. */
    static void backup(File path) {
        try {
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            writeBytes(new File(path.getParentFile(), path.getName() + ".relay-bak-" + stamp), readBytes(path));
            File[] baks = path.getParentFile().listFiles((d, n) -> n.startsWith(path.getName() + ".relay-bak-"));
            if (baks != null && baks.length > 5) {
                Arrays.sort(baks, (x, y) -> y.getName().compareTo(x.getName()));
                for (int i = 5; i < baks.length; i++) baks[i].delete();
            }
        } catch (IOException ignored) { }
    }
}
