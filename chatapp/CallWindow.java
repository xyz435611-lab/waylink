package chatapp;

import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.net.URL;
import java.util.UUID;

/**
 * Studio-grade Voice & Video Call window powered by WebRtcCallEngine (libwebrtc + Google STUN).
 * Supports outgoing ringing, incoming accept/decline, live remote video, local camera PiP,
 * and mic/camera/speaker/hang-up controls.
 */
public final class CallWindow {

    private final Stage stage = new Stage();
    private final Models.Contact peer;
    private final String myEmail;
    private final String callId;
    private final boolean videoCall;
    private final boolean incoming;
    private final long startedAtMs = System.currentTimeMillis();
    private final WaylinkSocketClient socket;
    private final Runnable onClosed;

    private final ImageView remoteVideoView = new ImageView();
    private final ImageView localVideoView = new ImageView();
    private final StackPane localPipWrap = new StackPane();
    private final VBox peerOverlay = new VBox(10);
    private final Label statusLbl = new Label();
    private final Label timerLbl = new Label("00:00");
    private final HBox controlsBar = new HBox(16);

    private WebRtcCallEngine engine;
    private Timeline callTimer;
    private PauseTransition ringTimeout;
    private int elapsedSeconds = 0;
    private boolean accepted = false;
    private boolean everConnected = false;
    private String callOutcome = null;
    private boolean micMuted = false;
    private boolean cameraOff = false;
    private boolean speakerMuted = false;
    private boolean closed = false;

    public static CallWindow openOutgoing(Stage owner, Models.Contact peer, String myEmail,
                                          boolean videoCall, WaylinkSocketClient socket, Runnable onClosed) {
        String callId = UUID.randomUUID().toString();
        CallWindow w = new CallWindow(owner, peer, myEmail, callId, videoCall, false, socket, onClosed);
        w.show();
        socket.sendRtcSignal(myEmail, peer.id, callId, "INVITE", videoCall ? "VIDEO" : "VOICE");
        return w;
    }

    public static CallWindow openIncoming(Stage owner, Models.Contact peer, String myEmail, String callId,
                                          boolean videoCall, WaylinkSocketClient socket, Runnable onClosed) {
        CallWindow w = new CallWindow(owner, peer, myEmail, callId, videoCall, true, socket, onClosed);
        w.show();
        return w;
    }

    private CallWindow(Stage owner, Models.Contact peer, String myEmail, String callId,
                       boolean videoCall, boolean incoming, WaylinkSocketClient socket, Runnable onClosed) {
        this.peer = peer;
        this.myEmail = myEmail;
        this.callId = callId;
        this.videoCall = videoCall;
        this.incoming = incoming;
        this.socket = socket;
        this.onClosed = onClosed;

        stage.setTitle((videoCall ? "Video Call — " : "Voice Call — ") + peer.getFullName());
        Icons.applyStageIcon(stage);
        if (owner != null) stage.initOwner(owner);
        stage.setMinWidth(460);
        stage.setMinHeight(420);

        BorderPane root = new BorderPane();
        root.setStyle("-fx-background-color: #0E1015;");

        // Top Header Bar
        Label peerHeader = new Label(peer.getFullName());
        peerHeader.setStyle("-fx-font-size: 16px; -fx-font-weight: bold; -fx-text-fill: #F5F5F7;");

        Label modeBadge = new Label(videoCall ? "Video Call" : "Voice Call");
        modeBadge.setStyle("-fx-font-size: 11.5px; -fx-text-fill: #8E92A4;");

        VBox headerText = new VBox(2, peerHeader, modeBadge);
        Region headerSpacer = new Region();
        HBox.setHgrow(headerSpacer, Priority.ALWAYS);

        timerLbl.setStyle("-fx-font-size: 13px; -fx-font-weight: bold; -fx-text-fill: #27E85A;");
        timerLbl.setVisible(false);

        HBox topBar = new HBox(12, Icons.avatar(peer.getInitials(), peer.avatarColor, peer.avatarPath, 36, peer.online),
            headerText, headerSpacer, timerLbl);
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.setPadding(new Insets(12, 16, 12, 16));
        topBar.setStyle("-fx-background-color: #181920; -fx-border-color: transparent transparent #262833 transparent; -fx-border-width: 0 0 1 0;");
        root.setTop(topBar);

        // Center Video / Voice Canvas
        StackPane mediaCanvas = new StackPane();
        mediaCanvas.setStyle("-fx-background-color: #0E1015;");

        remoteVideoView.setPreserveRatio(true);
        remoteVideoView.setSmooth(true);
        remoteVideoView.fitWidthProperty().bind(mediaCanvas.widthProperty());
        remoteVideoView.fitHeightProperty().bind(mediaCanvas.heightProperty());
        remoteVideoView.setVisible(false);

        StackPane bigAvatar = Icons.avatar(peer.getInitials(), peer.avatarColor, peer.avatarPath, 96, false);
        Label bigName = new Label(peer.getFullName());
        bigName.setStyle("-fx-font-size: 22px; -fx-font-weight: bold; -fx-text-fill: #F5F5F7;");
        statusLbl.setText(incoming ? ("Incoming " + (videoCall ? "video" : "voice") + " call...") : (peer.online ? "Ringing..." : "Calling..."));
        statusLbl.setStyle("-fx-font-size: 14px; -fx-text-fill: #27E85A;");

        peerOverlay.getChildren().setAll(bigAvatar, bigName, statusLbl);
        peerOverlay.setAlignment(Pos.CENTER);

        // Local Camera Picture-in-Picture (bottom-right)
        localVideoView.setPreserveRatio(true);
        localVideoView.setSmooth(true);
        localVideoView.setFitWidth(176);
        localVideoView.setFitHeight(110);
        Rectangle pipClip = new Rectangle(176, 110);
        pipClip.setArcWidth(14);
        pipClip.setArcHeight(14);
        localVideoView.setClip(pipClip);

        localPipWrap.getChildren().setAll(localVideoView);
        localPipWrap.setMaxSize(176, 110);
        localPipWrap.setStyle("-fx-background-color: #181920; -fx-background-radius: 8; -fx-border-color: #262833; -fx-border-radius: 8;");
        localPipWrap.setVisible(false);
        StackPane.setAlignment(localPipWrap, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(localPipWrap, new Insets(14));

        mediaCanvas.getChildren().addAll(remoteVideoView, peerOverlay, localPipWrap);
        root.setCenter(mediaCanvas);

        // Bottom Controls Bar
        controlsBar.setAlignment(Pos.CENTER);
        controlsBar.setPadding(new Insets(16));
        controlsBar.setStyle("-fx-background-color: #181920; -fx-border-color: #262833 transparent transparent transparent; -fx-border-width: 1 0 0 0;");
        root.setBottom(controlsBar);

        if (incoming) {
            buildIncomingControls();
        } else {
            buildActiveCallControls();
            startRingTimeout();
        }

        stage.setOnCloseRequest(e -> {
            e.consume();
            endCall(true);
        });

        Scene scene = new Scene(root, videoCall ? 760 : 480, videoCall ? 540 : 460);
        URL css = getClass().getResource("styles.css");
        if (css != null) scene.getStylesheets().add(css.toExternalForm());
        stage.setScene(scene);
    }

    private void show() {
        stage.show();
        stage.toFront();
    }

    public String getCallId() {
        return callId;
    }

    public String getPeerEmail() {
        return peer.id;
    }

    private void buildIncomingControls() {
        Button acceptBtn = circleControl(Icons.svg(videoCall ? Icons.VIDEO_CALL : Icons.CALL, 22, Color.WHITE),
            "#16A34A", "Accept Call");
        acceptBtn.setOnAction(e -> acceptIncomingCall());

        Button declineBtn = circleControl(Icons.svg(Icons.CALL_END, 22, Color.WHITE),
            "#FF453A", "Decline Call");
        declineBtn.setOnAction(e -> {
            callOutcome = "DECLINED";
            socket.sendRtcSignal(myEmail, peer.id, callId, "REJECT", "DECLINED");
            endCall(false);
        });

        controlsBar.getChildren().setAll(acceptBtn, declineBtn);
        startRingTimeout();
    }

    private void buildActiveCallControls() {
        Button micBtn = circleControl(Icons.svg(Icons.MIC, 20, Color.WHITE), "#262833", "Mute Microphone");
        micBtn.setOnAction(e -> {
            micMuted = !micMuted;
            if (engine != null) engine.setMicMuted(micMuted);
            micBtn.setGraphic(Icons.svg(micMuted ? Icons.MIC_OFF : Icons.MIC, 20, Color.WHITE));
            micBtn.setStyle(circleStyle(micMuted ? "#FF453A" : "#262833"));
            micBtn.setTooltip(new Tooltip(micMuted ? "Unmute Microphone" : "Mute Microphone"));
        });

        Button speakerBtn = circleControl(Icons.svg(Icons.VOLUME_ON, 20, Color.WHITE), "#262833", "Mute Speaker");
        speakerBtn.setOnAction(e -> {
            speakerMuted = !speakerMuted;
            if (engine != null) engine.setSpeakerMuted(speakerMuted);
            speakerBtn.setGraphic(Icons.svg(speakerMuted ? Icons.VOLUME_OFF : Icons.VOLUME_ON, 20, Color.WHITE));
            speakerBtn.setStyle(circleStyle(speakerMuted ? "#FF453A" : "#262833"));
            speakerBtn.setTooltip(new Tooltip(speakerMuted ? "Unmute Speaker" : "Mute Speaker"));
        });

        Button hangupBtn = circleControl(Icons.svg(Icons.CALL_END, 22, Color.WHITE), "#FF453A", "End Call");
        hangupBtn.setOnAction(e -> endCall(true));

        controlsBar.getChildren().clear();
        controlsBar.getChildren().add(micBtn);

        if (videoCall) {
            Button camBtn = circleControl(Icons.svg(Icons.VIDEO_CALL, 20, Color.WHITE), "#262833", "Turn Camera Off");
            camBtn.setOnAction(e -> {
                cameraOff = !cameraOff;
                if (engine != null) engine.setCameraEnabled(!cameraOff);
                localPipWrap.setVisible(!cameraOff && engine != null && engine.hasLocalCamera());
                camBtn.setGraphic(Icons.svg(cameraOff ? Icons.VIDEO_OFF : Icons.VIDEO_CALL, 20, Color.WHITE));
                camBtn.setStyle(circleStyle(cameraOff ? "#FF453A" : "#262833"));
                camBtn.setTooltip(new Tooltip(cameraOff ? "Turn Camera On" : "Turn Camera Off"));
            });
            controlsBar.getChildren().add(camBtn);
        }

        controlsBar.getChildren().addAll(speakerBtn, hangupBtn);
    }

    private void acceptIncomingCall() {
        if (closed || accepted) return;
        accepted = true;
        cancelRingTimeout();
        buildActiveCallControls();
        statusLbl.setText("Connecting...");

        initEngine();
        new Thread(() -> {
            engine.startPeerConnection(false);
            socket.sendRtcSignal(myEmail, peer.id, callId, "ACCEPT", videoCall ? "VIDEO" : "VOICE");
        }, "waylink-rtc-accept").start();
    }

    public void handleSignal(String signalType, String payload) {
        if (closed) return;
        switch (signalType) {
            case "RINGING" -> {
                if (!accepted) {
                    statusLbl.setText("Ringing...");
                }
            }
            case "ACCEPT" -> {
                if (accepted) return;
                accepted = true;
                cancelRingTimeout();
                statusLbl.setText("Connecting...");
                initEngine();
                new Thread(() -> engine.startPeerConnection(true), "waylink-rtc-offer").start();
            }
            case "REJECT" -> {
                cancelRingTimeout();
                String code = payload == null ? "" : payload.trim().toUpperCase();
                callOutcome = "DECLINED".equals(code) ? "DECLINED" : "MISSED";
                String reason = switch (code) {
                    case "OFFLINE" -> peer.getFullName() + " is offline";
                    case "BUSY" -> peer.getFullName() + " is on another call";
                    case "UNAVAILABLE" -> "Unable to reach user";
                    default -> "Call declined";
                };
                showFinalAndClose(reason);
            }
            case "OFFER" -> {
                if (engine == null) initEngine();
                new Thread(() -> engine.handleRemoteOffer(payload), "waylink-rtc-handle-offer").start();
            }
            case "ANSWER" -> {
                if (engine != null) {
                    new Thread(() -> engine.handleRemoteAnswer(payload), "waylink-rtc-handle-answer").start();
                }
            }
            case "ICE" -> {
                if (engine != null) {
                    engine.handleRemoteIceCandidate(payload);
                }
            }
            case "END" -> {
                cancelRingTimeout();
                showFinalAndClose("Call ended");
            }
            default -> {}
        }
    }

    private void initEngine() {
        if (engine != null) return;
        engine = new WebRtcCallEngine(videoCall, new WebRtcCallEngine.CallListener() {
            @Override
            public void onSignal(String signalType, String payload) {
                if (!closed) {
                    socket.sendRtcSignal(myEmail, peer.id, callId, signalType, payload);
                }
            }

            @Override
            public void onStatusChanged(String statusText, boolean connected) {
                Platform.runLater(() -> {
                    if (closed) return;
                    statusLbl.setText(statusText);
                    if (connected) {
                        everConnected = true;
                        callOutcome = "ANSWERED";
                        startCallTimer();
                    }
                });
            }

            @Override
            public void onLocalVideoImage(WritableImage image) {
                if (closed || cameraOff) return;
                localVideoView.setImage(image);
                localPipWrap.setVisible(true);
            }

            @Override
            public void onRemoteVideoImage(WritableImage image) {
                if (closed) return;
                remoteVideoView.setImage(image);
                remoteVideoView.setVisible(true);
                peerOverlay.setVisible(false);
            }

            @Override
            public void onCallError(String message) {
                Platform.runLater(() -> {
                    if (closed) return;
                    statusLbl.setStyle("-fx-font-size: 13px; -fx-text-fill: #FF453A;");
                    statusLbl.setText(message);
                });
            }
        });
    }

    private void startRingTimeout() {
        cancelRingTimeout();
        ringTimeout = new PauseTransition(Duration.seconds(45));
        ringTimeout.setOnFinished(e -> {
            if (!accepted && !closed) {
                callOutcome = "MISSED";
                socket.sendRtcSignal(myEmail, peer.id, callId, "END", "TIMEOUT");
                showFinalAndClose("No answer");
            }
        });
        ringTimeout.play();
    }

    private void cancelRingTimeout() {
        if (ringTimeout != null) {
            ringTimeout.stop();
            ringTimeout = null;
        }
    }

    private void startCallTimer() {
        if (callTimer != null) return;
        timerLbl.setVisible(true);
        callTimer = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
            elapsedSeconds++;
            int mins = elapsedSeconds / 60;
            int secs = elapsedSeconds % 60;
            String formatted = String.format("%02d:%02d", mins, secs);
            timerLbl.setText(formatted);
            if (!remoteVideoView.isVisible()) {
                statusLbl.setText(formatted);
            }
        }));
        callTimer.setCycleCount(Timeline.INDEFINITE);
        callTimer.play();
    }

    private void showFinalAndClose(String finalMessage) {
        statusLbl.setText(finalMessage);
        peerOverlay.setVisible(true);
        remoteVideoView.setVisible(false);
        PauseTransition delay = new PauseTransition(Duration.seconds(1.4));
        delay.setOnFinished(e -> endCall(false));
        delay.play();
    }

    public void endCall(boolean notifyPeer) {
        if (closed) return;
        closed = true;
        cancelRingTimeout();
        if (callTimer != null) {
            callTimer.stop();
            callTimer = null;
        }
        if (notifyPeer && socket != null && socket.isOpen()) {
            socket.sendRtcSignal(myEmail, peer.id, callId, accepted ? "END" : "REJECT", "ENDED");
        }
        String finalOutcome = callOutcome;
        if (finalOutcome == null) {
            if (everConnected || accepted) finalOutcome = "ANSWERED";
            else finalOutcome = incoming ? "MISSED" : "CANCELLED";
        }
        CloudSession.logCall(
            callId, peer.id, !incoming, videoCall ? "VIDEO" : "VOICE",
            finalOutcome, startedAtMs, elapsedSeconds
        );
        WebRtcCallEngine toClose = this.engine;
        this.engine = null;
        if (toClose != null) {
            Thread cleanup = new Thread(toClose::close, "waylink-rtc-close");
            cleanup.setDaemon(true);
            cleanup.start();
        }
        Platform.runLater(() -> {
            stage.close();
            if (onClosed != null) onClosed.run();
        });
    }

    private static Button circleControl(javafx.scene.Node graphic, String bgHex, String tooltipText) {
        Button btn = new Button();
        btn.setGraphic(graphic);
        btn.setTooltip(new Tooltip(tooltipText));
        btn.setMinSize(48, 48);
        btn.setPrefSize(48, 48);
        btn.setMaxSize(48, 48);
        btn.setStyle(circleStyle(bgHex));
        return btn;
    }

    private static String circleStyle(String bgHex) {
        return "-fx-background-color: " + bgHex + "; -fx-background-radius: 24; -fx-cursor: hand; -fx-padding: 0;";
    }
}
