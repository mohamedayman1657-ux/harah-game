package com.harah.game;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** بيسمع إعلانات الأوض على الواي فاي. */
public class RoomScanner {
    private volatile boolean running;
    private DatagramSocket socket;
    private final Map<String, String[]> rooms = new ConcurrentHashMap<>(); // ip -> {name, mode, time}

    public synchronized void start() {
        if (running) return;
        running = true;
        new Thread(() -> {
            try {
                socket = new DatagramSocket(null);
                socket.setReuseAddress(true);
                socket.setBroadcast(true);
                socket.bind(new InetSocketAddress(LanServer.BEACON_PORT));
                byte[] buf = new byte[512];
                while (running) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    socket.receive(p);
                    String s = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                    String[] parts = s.split("\\|");
                    if (parts.length >= 4 && "HARAH1".equals(parts[0])) {
                        rooms.put(p.getAddress().getHostAddress(), new String[]{parts[1], parts[2], String.valueOf(System.currentTimeMillis())});
                    }
                }
            } catch (Exception ignored) {
            } finally {
                running = false;
            }
        }, "harah-scan").start();
    }

    public synchronized void stop() {
        running = false;
        if (socket != null) socket.close();
    }

    public String json() {
        if (!running) start();
        long now = System.currentTimeMillis();
        StringBuilder b = new StringBuilder("[");
        for (Map.Entry<String, String[]> e : rooms.entrySet()) {
            String[] v = e.getValue();
            if (now - Long.parseLong(v[2]) > 3500) continue;
            if (b.length() > 1) b.append(',');
            b.append("{\"ip\":").append(q(e.getKey())).append(",\"name\":").append(q(v[0])).append(",\"mode\":").append(q(v[1])).append('}');
        }
        return b.append(']').toString();
    }

    private static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(' ');
            else b.append(c);
        }
        return b.append('"').toString();
    }
}
