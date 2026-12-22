package server;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import server.ServerProtocol.Frame;
import server.ServerProtocol.RateLimiter;
import server.ServerProtocol.RequestException;

import java.net.InetSocketAddress;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static server.ServerProtocol.*;

/**
 * Waylink Cloud WebSocket Server entry point and command router.
 * Delegates persistence, protocol parsing, real-time relay, and RPCs to dedicated modules.
 */
public final class WaylinkCloudServer extends WebSocketServer {

    private final ServerDatabase db = new ServerDatabase();
    private final RealtimeChatHandler chat = new RealtimeChatHandler(db);
    private final RpcHandler rpc = new RpcHandler(db, chat);
    private final RateLimiter frameLimiter = new RateLimiter();
    private final Map<WebSocket, SerialSocketQueue> mediaQueues = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor workExecutor = new ThreadPoolExecutor(
        4, 12, 60L, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(128),
        r -> {
            Thread t = new Thread(r, "waylink-worker");
            t.setDaemon(true);
            return t;
        }
    );

    public WaylinkCloudServer(int port) {
        super(new InetSocketAddress("0.0.0.0", port));
        setReuseAddr(true);
    }

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8887"));
        WaylinkCloudServer server = new WaylinkCloudServer(port);
        try {
            server.db.initialize();
        } catch (Exception error) {
            System.err.println("[waylink-cloud] FATAL startup failure: " + error.getMessage());
            System.exit(1);
            return;
        }
        server.start();
        ScheduledExecutorService cleanupScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "waylink-secret-cleanup");
            t.setDaemon(true);
            return t;
        });
        cleanupScheduler.scheduleAtFixedRate(server.chat::purgeExpiredData, 15, 30, TimeUnit.SECONDS);
        System.out.println("[waylink-cloud] Listening on 0.0.0.0:" + port);
    }

    @Override
    public void onOpen(WebSocket socket, ClientHandshake handshake) {
        recordClientIp(socket, handshake);
    }

    @Override
    public void onClose(WebSocket socket, int code, String reason, boolean remote) {
        mediaQueues.remove(socket);
        chat.unbindSocket(socket, true);
        clearClientIp(socket);
    }

    @Override
    public void onMessage(WebSocket socket, String rawMessage) {
        if (socket == null || rawMessage == null) return;
        if (rawMessage.length() > MAX_WS_FRAME_CHARS) {
            socket.close(1009, "Message too large");
            return;
        }
        if (!frameLimiter.allow("ws:" + extractIp(socket), 600, 10_000L)) return;

        Frame frame = Frame.parse(rawMessage);
        if (!allowsLargeFrame(frame) && rawMessage.length() > MAX_TEXT_FRAME_CHARS) {
            if ("REQ".equals(frame.command()) && frame.size() >= 2) {
                sendError(socket, frame.raw(1), "Request payload too large");
            }
            return;
        }

        try {
            String cmd = frame.command();
            if ("MEDIA_INIT".equals(cmd) || "MEDIA_CHUNK".equals(cmd) || "MEDIA_FINISH".equals(cmd)) {
                mediaQueues.computeIfAbsent(socket, k -> new SerialSocketQueue())
                    .submit(() -> processFrame(socket, frame));
            } else {
                workExecutor.execute(() -> processFrame(socket, frame));
            }
        } catch (RejectedExecutionException busy) {
            if ("REQ".equals(frame.command()) && frame.size() >= 2) {
                sendError(socket, frame.raw(1), "Server busy. Please try again shortly.");
            }
        }
    }

    private void processFrame(WebSocket socket, Frame frame) {
        try {
            switch (frame.command()) {
                case "AUTH"                -> chat.handleAuth(socket, frame);
                case "GET_ONLINE"          -> chat.sendPresenceTo(socket);
                case "MSG"                 -> chat.handleDirectMessage(socket, frame);
                case "MSG_STATUS"          -> chat.handleMessageStatus(socket, frame);
                case "PRIVATE_MSG"         -> chat.handlePrivateMessage(socket, frame);
                case "PRIVATE_SEEN"        -> chat.handlePrivateSeen(socket, frame);
                case "SECRET_STATE"        -> chat.handleSecretState(socket, frame);
                case "GROUP_MSG"           -> chat.handleGroupMessage(socket, frame);
                case "MEDIA_INIT"          -> chat.handleMediaInit(socket, frame);
                case "MEDIA_CHUNK"         -> chat.handleMediaChunk(socket, frame);
                case "MEDIA_FINISH"        -> chat.handleMediaFinish(socket, frame);
                case "MEDIA_ACK"           -> chat.handleMediaAck(socket, frame);
                case "FETCH_PENDING_MEDIA" -> chat.deliverPendingMediaTo(socket);
                case "TYPING"              -> chat.handleTyping(socket, frame);
                case "PIN_MSG"             -> chat.handlePin(socket, frame);
                case "RTC_SIGNAL"          -> chat.handleRtcSignal(socket, frame);
                case "REQ"                 -> { if (frame.size() >= 3) rpc.dispatch(socket, frame); }
                default                    -> { /* Ignore unsupported or untrusted frame commands */ }
            }
        } catch (RequestException invalid) {
            if ("REQ".equals(frame.command()) && frame.size() >= 2) {
                sendError(socket, frame.raw(1), invalid.getMessage());
            }
        } catch (Exception error) {
            logSocketError(socket, error);
        }
    }

    @Override
    public void onError(WebSocket socket, Exception error) {
        logSocketError(socket, error);
    }

    @Override
    public void onStart() {
        System.out.println("[waylink-cloud] WebSocket server started.");
    }

    /** Preserves exact TCP/WebSocket arrival order per socket for chunked MEDIA_INIT -> MEDIA_CHUNK -> MEDIA_FINISH frames. */
    private final class SerialSocketQueue {
        private final Deque<Runnable> queue = new ArrayDeque<>();
        private boolean running = false;

        synchronized void submit(Runnable task) {
            if (queue.size() >= 96) throw new RejectedExecutionException("Media queue full");
            queue.addLast(task);
            if (!running) {
                running = true;
                scheduleNext();
            }
        }

        private void scheduleNext() {
            workExecutor.execute(() -> {
                while (true) {
                    Runnable next;
                    synchronized (this) {
                        next = queue.pollFirst();
                        if (next == null) {
                            running = false;
                            return;
                        }
                    }
                    try {
                        next.run();
                    } catch (Throwable ignored) {}
                }
            });
        }
    }
}
