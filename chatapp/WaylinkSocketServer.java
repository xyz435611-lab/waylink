package chatapp;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class WaylinkSocketServer extends WebSocketServer {

    public static final int PORT = 8887;
    private static WaylinkSocketServer instance;

    private final Map<String, WebSocket> onlineByEmail = new ConcurrentHashMap<>();
    private final Map<WebSocket, String> emailBySocket = new ConcurrentHashMap<>();

    public WaylinkSocketServer(int port) {
        super(new InetSocketAddress("127.0.0.1", port));
        setReuseAddr(true);
    }

    public static synchronized void startIfNotRunning() {
        if (instance != null) return;
        if (!isPortAvailable(PORT)) {
            System.out.println("[waylink-ws] WebSocket server already running on port " + PORT);
            return;
        }
        try {
            instance = new WaylinkSocketServer(PORT);
            instance.setDaemon(true);
            instance.start();
            System.out.println("[waylink-ws] Embedded WebSocket server started on ws://127.0.0.1:" + PORT);
        } catch (Exception e) {
            System.err.println("[waylink-ws] Could not start WebSocket server: " + e.getMessage());
        }
    }

    private static boolean isPortAvailable(int port) {
        try (ServerSocket ss = new ServerSocket(port)) {
            return ss.getLocalPort() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        String email = emailBySocket.remove(conn);
        if (email != null) {
            onlineByEmail.remove(email, conn);
            broadcastOnlineList();
        }
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        if (message == null) return;
        String[] parts = message.split("\\|", 8);
        String cmd = parts[0];

        if ("AUTH".equals(cmd) && parts.length >= 2) {
            String email = parts[1].trim().toLowerCase();
            onlineByEmail.put(email, conn);
            emailBySocket.put(conn, email);
            broadcastOnlineList();
        } else if ("GET_ONLINE".equals(cmd)) {
            String payload = "ONLINE_LIST|" + String.join(",", onlineByEmail.keySet());
            if (conn.isOpen()) conn.send(payload);
        } else if ("MSG".equals(cmd) && parts.length >= 5) {
            String toEmail = parts[2].trim().toLowerCase();
            WebSocket target = onlineByEmail.get(toEmail);
            if (target != null && target.isOpen()) {
                target.send(message);
            }
        } else if ("TYPING".equals(cmd) && parts.length >= 4) {
            String toEmail = parts[2].trim().toLowerCase();
            WebSocket target = onlineByEmail.get(toEmail);
            if (target != null && target.isOpen()) {
                target.send(message);
            }
        } else if ("MEDIA".equals(cmd) && parts.length >= 8) {
            String toEmail = parts[2].trim().toLowerCase();
            WebSocket target = onlineByEmail.get(toEmail);
            if (target != null && target.isOpen()) {
                target.send(message);
            }
        } else if ("PROFILE_UPDATE".equals(cmd) && parts.length >= 7) {
            for (WebSocket ws : onlineByEmail.values()) {
                if (ws != conn && ws.isOpen()) {
                    ws.send(message);
                }
            }
        }
    }

    private void broadcastOnlineList() {
        String joined = String.join(",", onlineByEmail.keySet());
        String payload = "ONLINE_LIST|" + joined;
        for (WebSocket ws : onlineByEmail.values()) {
            if (ws.isOpen()) {
                ws.send(payload);
            }
        }
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
    }

    @Override
    public void onStart() {
        System.out.println("[waylink-ws] Server listening on port " + PORT);
    }
}
