package com.harah.game;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * سيرفر صغير بيشتغل على موبايل الهوست.
 * كل موبايل بيبعت حالته (JSON) والسيرفر بيوزّعها على الباقيين.
 * وكمان بيعلن عن الأوضة على الواي فاي كل ثانية عشان الباقيين يلاقوها.
 */
public class LanServer {
    public static final int PORT = 8765;
    public static final int BEACON_PORT = 8766;
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private ServerSocket serverSocket;
    private volatile boolean running;
    private final Map<Integer, Client> clients = new ConcurrentHashMap<>();
    private int nextId = 1;
    private String beacon;

    private static class Client {
        int id;
        Socket socket;
        OutputStream out;
        final BlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        volatile String last;
    }

    public synchronized boolean isRunning() { return running; }

    public synchronized void start(String name, String mode) throws IOException {
        if (running) return;
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress(PORT));
        running = true;
        String safeName = name.replace("|", " ");
        if (safeName.length() > 12) safeName = safeName.substring(0, 12);
        beacon = "HARAH1|" + safeName + "|" + ("ffa".equals(mode) || "br".equals(mode) ? mode : "tm") + "|" + PORT;
        new Thread(this::acceptLoop, "harah-accept").start();
        new Thread(this::beaconLoop, "harah-beacon").start();
    }

    public synchronized void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) { }
        for (Client c : clients.values()) closeQuietly(c);
        clients.clear();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = serverSocket.accept();
                s.setTcpNoDelay(true);
                new Thread(() -> handle(s), "harah-client").start();
            } catch (IOException e) {
                if (!running) return;
            }
        }
    }

    private void handle(Socket s) {
        Client c = null;
        try {
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String key = null, line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int i = line.indexOf(':');
                if (i > 0 && line.substring(0, i).trim().equalsIgnoreCase("Sec-WebSocket-Key")) key = line.substring(i + 1).trim();
            }
            if (key == null) { s.close(); return; }
            String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + WS_GUID).getBytes(StandardCharsets.UTF_8)));
            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                    + accept + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.flush();

            c = new Client();
            synchronized (this) { c.id = nextId++; }
            c.socket = s;
            c.out = out;
            final Client cc = c;
            new Thread(() -> sendLoop(cc), "harah-send").start();
            c.queue.offer(frame(1, "{\"you\":" + c.id + "}"));
            for (Client o : clients.values()) {
                String last = o.last;
                if (last != null) c.queue.offer(frame(1, "{\"id\":" + o.id + ",\"p\":" + last + "}"));
            }
            clients.put(c.id, c);

            while (running) {
                String msg = readFrame(in, c);
                if (msg == null) break;
                if (msg.isEmpty() || msg.length() > 16000 || !msg.startsWith("{") || !msg.endsWith("}")) continue;
                c.last = msg;
                byte[] f = frame(1, "{\"id\":" + c.id + ",\"p\":" + msg + "}");
                for (Client o : clients.values()) if (o != c) offer(o, f);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                clients.remove(c.id);
                closeQuietly(c);
                byte[] f = frame(1, "{\"id\":" + c.id + ",\"gone\":1}");
                for (Client o : clients.values()) offer(o, f);
            } else {
                try { s.close(); } catch (IOException ignored) { }
            }
        }
    }

    private static void offer(Client c, byte[] f) {
        if (c.queue.size() > 120) c.queue.clear(); // موبايل بطيء: نرمي القديم
        c.queue.offer(f);
    }

    private static void sendLoop(Client c) {
        try {
            while (!c.socket.isClosed()) {
                byte[] f = c.queue.poll(1, TimeUnit.SECONDS);
                if (f == null) continue;
                c.out.write(f);
                c.out.flush();
            }
        } catch (Exception ignored) {
        } finally {
            closeQuietly(c);
        }
    }

    private static void closeQuietly(Client c) {
        try { c.socket.close(); } catch (IOException ignored) { }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int ch;
        while ((ch = in.read()) != -1) {
            if (ch == '\n') break;
            if (ch != '\r') b.write(ch);
            if (b.size() > 8192) throw new IOException("header too long");
        }
        if (ch == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new IOException("eof");
            off += n;
        }
    }

    /** بيرجع النص، أو "" لفريم مش نص، أو null لما الاتصال يقفل. */
    private static String readFrame(InputStream in, Client c) throws IOException {
        int b0 = in.read();
        if (b0 < 0) return null;
        int b1 = in.read();
        if (b1 < 0) return null;
        int op = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        long len = b1 & 0x7F;
        if (len == 126) { len = (in.read() << 8) | in.read(); }
        else if (len == 127) { len = 0; for (int i = 0; i < 8; i++) len = (len << 8) | in.read(); }
        if (len < 0 || len > (1 << 20)) return null;
        byte[] mask = new byte[4];
        if (masked) readFully(in, mask);
        byte[] data = new byte[(int) len];
        readFully(in, data);
        if (masked) for (int i = 0; i < data.length; i++) data[i] ^= mask[i & 3];
        if (op == 8) return null;
        if (op == 9) { offer(c, frame(10, data)); return ""; }
        if (op != 1) return "";
        return new String(data, StandardCharsets.UTF_8);
    }

    static byte[] frame(int op, String text) { return frame(op, text.getBytes(StandardCharsets.UTF_8)); }

    static byte[] frame(int op, byte[] p) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(p.length + 10);
        b.write(0x80 | op);
        if (p.length < 126) b.write(p.length);
        else if (p.length < 65536) { b.write(126); b.write(p.length >> 8); b.write(p.length & 0xFF); }
        else { b.write(127); for (int i = 7; i >= 0; i--) b.write((int) ((long) p.length >> (8 * i)) & 0xFF); }
        b.write(p, 0, p.length);
        return b.toByteArray();
    }

    private void beaconLoop() {
        try (DatagramSocket ds = new DatagramSocket()) {
            ds.setBroadcast(true);
            byte[] msg = beacon.getBytes(StandardCharsets.UTF_8);
            while (running) {
                List<InetAddress> targets = new ArrayList<>();
                targets.add(InetAddress.getByName("255.255.255.255"));
                try {
                    for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                        if (!ni.isUp() || ni.isLoopback()) continue;
                        for (InterfaceAddress ia : ni.getInterfaceAddresses()) if (ia.getBroadcast() != null) targets.add(ia.getBroadcast());
                    }
                } catch (Exception ignored) { }
                for (InetAddress t : targets) {
                    try { ds.send(new DatagramPacket(msg, msg.length, t, BEACON_PORT)); } catch (Exception ignored) { }
                }
                Thread.sleep(1000);
            }
        } catch (Exception ignored) { }
    }

    /** IP الموبايل على الواي فاي أو الهوتسبوت. */
    public static String localIp() {
        String fallback = "";
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    String n = ni.getName();
                    if (n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan")) return ip;
                    if (a.isSiteLocalAddress() && fallback.isEmpty()) fallback = ip;
                }
            }
        } catch (Exception ignored) { }
        return fallback;
    }
}
