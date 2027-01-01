package in.localcam.share;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** A short-lived, foreground-only, single-viewer LAN preview. No persistence. */
final class LocalServer implements AutoCloseable {
    private final InetAddress address;
    private final int prefix;
    private final byte[] tokenBytes = new byte[16];
    private final String token;
    private final long expiresAt;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean viewing = new AtomicBoolean(false);
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(3, 3, 0,
        TimeUnit.SECONDS, new ArrayBlockingQueue<>(3));
    private final ScheduledExecutorService expiry = Executors.newSingleThreadScheduledExecutor();
    private final ServerSocket server;
    private final Thread acceptThread;
    private volatile byte[] latest;

    LocalServer(InetAddress address, int prefix, long durationMillis) throws IOException {
        if (!(address instanceof Inet4Address) || prefix < 16 || prefix > 32
                || (!isPrivate(address) && !address.isLoopbackAddress())) throw new IOException("Private Wi-Fi required");
        if (durationMillis <= 0 || durationMillis > 300_000) throw new IllegalArgumentException("Duration");
        this.address = address;
        this.prefix = prefix;
        expiresAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMillis);
        new SecureRandom().nextBytes(tokenBytes);
        StringBuilder b = new StringBuilder();
        for (byte v : tokenBytes) b.append(String.format(Locale.ROOT, "%02x", v & 255));
        token = b.toString();
        server = new ServerSocket();
        try {
            server.bind(new InetSocketAddress(address, 0), 8);
        } catch (IOException | RuntimeException e) {
            try { server.close(); } catch (IOException ignored) {}
            pool.shutdownNow();
            expiry.shutdownNow();
            throw e;
        }
        acceptThread = new Thread(this::accept, "localcam-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        expiry.schedule(this::close, durationMillis, TimeUnit.MILLISECONDS);
    }
    static boolean isPrivate(InetAddress address) {
        if (!(address instanceof Inet4Address)) return false;
        byte[] a = address.getAddress();
        int first = a[0] & 255, second = a[1] & 255;
        return first == 10 || (first == 172 && second >= 16 && second <= 31)
                || (first == 192 && second == 168);
    }
    static boolean sameSubnet(InetAddress a, InetAddress b, int bits) {
        if (!(a instanceof Inet4Address) || !(b instanceof Inet4Address) || bits < 0 || bits > 32) return false;
        byte[] x = a.getAddress(), y = b.getAddress();
        for (int i = 0; i < bits; i++)
            if (((x[i / 8] ^ y[i / 8]) & (128 >> (i % 8))) != 0) return false;
        return true;
    }
    String url() { return "http://" + address.getHostAddress() + ":" + server.getLocalPort() + "/" + token + "/"; }
    boolean viewerConnected() { return viewing.get() && !closed.get(); }
    boolean isActive() { return !closed.get() && System.nanoTime() < expiresAt; }
    void updateFrame(byte[] jpeg) {
        if (isActive() && jpeg != null && jpeg.length > 0 && jpeg.length <= 2_000_000) latest = jpeg;
    }
    private void accept() {
        while (isActive()) {
            Socket s;
            try { s = server.accept(); }
            catch (IOException e) { break; }
            if (!sameSubnet(address, s.getInetAddress(), prefix) || !isActive()) { closeQuietly(s); continue; }
            sockets.add(s);
            // Stop may race with an accepted socket. Never queue it if the session ended.
            if (!isActive()) { sockets.remove(s); closeQuietly(s); continue; }
            try { pool.execute(() -> serve(s)); }
            catch (RejectedExecutionException e) { sockets.remove(s); closeQuietly(s); }
        }
    }
    private static String readLine(InputStream in, int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int i = 0; i < max; i++) {
            int c = in.read();
            if (c == -1) return null;
            if (c == '\n') return b.toString(StandardCharsets.US_ASCII.name()).replace("\r", "");
            b.write(c);
        }
        throw new IOException("Line too long");
    }
    private boolean equalsPath(String path, String suffix) {
        return MessageDigest.isEqual(path.getBytes(StandardCharsets.UTF_8), ("/" + token + "/" + suffix).getBytes(StandardCharsets.UTF_8));
    }
    private static void write(OutputStream out, String v) throws IOException { out.write(v.getBytes(StandardCharsets.UTF_8)); }
    private static void respond(OutputStream out, String status, String mime, String body) throws IOException {
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        write(out, "HTTP/1.1 " + status + "\r\nContent-Type: " + mime + "\r\nContent-Length: " + data.length
            + "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n");
        out.write(data); out.flush();
    }
    private void serve(Socket socket) {
        boolean claimed = false;
        try (Socket s = socket) {
            s.setSoTimeout(2500);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = new BufferedOutputStream(s.getOutputStream());
            String line = readLine(in, 2048);
            if (line == null || !isActive()) return;
            String[] request = line.split(" ");
            if (request.length != 3 || !"GET".equals(request[0])) {
                respond(out, "405 Method Not Allowed", "text/plain", "GET only"); return;
            }
            int bytes = 0;
            for (int i = 0; i < 40; i++) {
                String h = readLine(in, 1024);
                if (h == null) return;
                bytes += h.length();
                if (bytes > 8192 || i == 39) return;
                if (h.isEmpty()) break;
            }
            if (equalsPath(request[1], "")) {
                respond(out, "200 OK", "text/html; charset=utf-8", VIEWER); return;
            }
            if (equalsPath(request[1], "status")) {
                respond(out, "200 OK", "text/plain", "active"); return;
            }
            if (!equalsPath(request[1], "stream")) {
                respond(out, "404 Not Found", "text/plain", "Invalid or expired session"); return;
            }
            if (!viewing.compareAndSet(false, true)) {
                respond(out, "409 Conflict", "text/plain", "A viewer is already connected"); return;
            }
            claimed = true;
            write(out, "HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=localcam\r\n"
                + "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n");
            out.flush();
            byte[] last = null;
            while (isActive()) {
                byte[] frame = latest;
                if (frame != null && frame != last) {
                    write(out, "--localcam\r\nContent-Type: image/jpeg\r\nContent-Length: " + frame.length + "\r\n\r\n");
                    out.write(frame); write(out, "\r\n"); out.flush(); last = frame;
                }
                Thread.sleep(80);
            }
        } catch (IOException ignored) {
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        finally { if (claimed) viewing.set(false); sockets.remove(socket); }
    }
    @Override public synchronized void close() {
        if (!closed.compareAndSet(false, true)) return;
        latest = null;
        try { server.close(); } catch (IOException ignored) {}
        // Wait for a blocked accept to unwind: the listener must really close
        // before Stop returns. Joining also prevents late socket registration.
        if (Thread.currentThread() != acceptThread) {
            try { acceptThread.join(1000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        for (Socket s : sockets) closeQuietly(s);
        sockets.clear();
        pool.shutdownNow();
        expiry.shutdownNow();
    }
    private static void closeQuietly(Socket s) { try { s.close(); } catch (IOException ignored) {} }
    private static final String VIEWER = """
        <!doctype html><html lang="en"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <meta name="referrer" content="no-referrer">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src 'self'; connect-src 'self'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
        <title>LocalCam Viewer</title><style>
        [hidden]{display:none!important}*{box-sizing:border-box}body{margin:0;background:#101827;color:#f8fafc;font:16px system-ui;padding:24px}
        main{max-width:520px;margin:auto}h1{font-size:25px;margin:0 0 8px}p{color:#cbd5e1;line-height:1.5}
        .screen{background:#030711;border:1px solid #334155;border-radius:18px;min-height:240px;display:grid;place-items:center;overflow:hidden}
        img{display:block;width:100%;max-height:65vh;object-fit:contain}
        button{background:#2563eb;color:white;font:600 16px system-ui;border:0;border-radius:12px;padding:14px 20px;margin:14px 0;width:100%}
        button.stop{background:#334155}.note{font-size:14px;color:#94a3b8}
        </style></head><body><main><h1>LocalCam</h1><p id="status">Ready for local preview.</p>
        <div class="screen"><img id="feed" alt="Live camera preview" hidden></div>
        <button id="start">Watch live preview</button><button id="stop" class="stop" hidden>Disconnect</button>
        <p class="note">Only watch with permission. No audio or recording. Use a trusted Wi-Fi network.</p>
        </main><script>
        const img=document.getElementById('feed'),status=document.getElementById('status'),start=document.getElementById('start'),stop=document.getElementById('stop');
        let watchdog=null,watching=false,attempt=0;
        function end(message){watching=false;attempt++;clearInterval(watchdog);watchdog=null;img.hidden=true;img.removeAttribute('src');start.hidden=false;stop.hidden=true;status.textContent=message;}
        async function heartbeat(id){
          const c=new AbortController(),timeout=setTimeout(()=>c.abort(),2200);
          try {const r=await fetch('status',{cache:'no-store',signal:c.signal});if(!r.ok)throw Error('ended');}
          catch(e){if(watching&&id===attempt)end('Session ended or phone disconnected.');}
          finally {clearTimeout(timeout);}
        }
        start.onclick=()=>{watching=true;const id=++attempt;status.textContent='Connecting…';img.hidden=false;start.hidden=true;stop.hidden=false;img.src='stream';watchdog=setInterval(()=>heartbeat(id),3000);};
        stop.onclick=()=>end('Disconnected.');
        img.onload=()=>{if(watching)status.textContent='Live local preview';};
        img.onerror=()=>{if(watching)end('Preview unavailable or session ended.');};
        document.addEventListener('visibilitychange',()=>{if(document.hidden)end('Disconnected while hidden.');});
        </script></body></html>
        """;
}
