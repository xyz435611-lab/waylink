package server;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import server.ServerProtocol.Frame;
import server.ServerProtocol.RateLimiter;
import server.ServerProtocol.RequestException;

import java.net.InetSocketAddress;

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
        System.out.println("[waylink-cloud] Listening on 0.0.0.0:" + port);
    }

    @Override
    public void onOpen(WebSocket socket, ClientHandshake handshake) {}

    @Override
    public void onClose(WebSocket socket, int code, String reason, boolean remote) {
        chat.unbindSocket(socket, true);
    }

    @Override
    public void onMessage(WebSocket socket, String rawMessage) {
        if (socket == null || rawMessage == null) return;
        if (rawMessage.length() > MAX_WS_FRAME_CHARS) {
            socket.close(1009, "Message too large");
            return;
        }
        if (!frameLimiter.allow("ws:" + extractIp(socket), 150, 10_000L)) return;

        Frame frame = Frame.parse(rawMessage);
        if (!allowsLargeFrame(frame) && rawMessage.length() > MAX_TEXT_FRAME_CHARS) {
            if ("REQ".equals(frame.command()) && frame.size() >= 2) {
                sendError(socket, frame.raw(1), "Request payload too large");
            }
            return;
        }

        try {
            switch (frame.command()) {
                case "AUTH"         -> chat.handleAuth(socket, frame);
                case "GET_ONLINE"   -> chat.sendPresenceTo(socket);
                case "MSG"          -> chat.handleDirectMessage(socket, frame);
                case "MSG_STATUS"   -> chat.handleMessageStatus(socket, frame);
                case "PRIVATE_MSG"  -> chat.handlePrivateMessage(socket, frame);
                case "PRIVATE_SEEN" -> chat.handlePrivateSeen(socket, frame);
                case "GROUP_MSG"    -> chat.handleGroupMessage(socket, frame);
                case "MEDIA"        -> chat.handleMedia(socket, frame);
                case "TYPING"       -> chat.handleTyping(socket, frame);
                case "PIN_MSG"      -> chat.handlePin(socket, frame);
                case "RTC_SIGNAL"   -> chat.handleRtcSignal(socket, frame);
                case "REQ"          -> { if (frame.size() >= 3) rpc.dispatch(socket, frame); }
                default             -> { /* Ignore unsupported or untrusted frame commands */ }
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
}
