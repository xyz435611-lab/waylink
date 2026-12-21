package chatapp;

import dev.onvoid.webrtc.*;
import dev.onvoid.webrtc.media.FourCC;
import dev.onvoid.webrtc.media.MediaDevices;
import dev.onvoid.webrtc.media.MediaStreamTrack;
import dev.onvoid.webrtc.media.audio.AudioOptions;
import dev.onvoid.webrtc.media.audio.AudioTrack;
import dev.onvoid.webrtc.media.audio.AudioTrackSource;
import dev.onvoid.webrtc.media.video.*;
import javafx.application.Platform;
import javafx.scene.image.PixelBuffer;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Peer-to-peer WebRTC voice & video engine backed by native Google libwebrtc (webrtc-java).
 * Uses Google's public STUN servers for ICE NAT traversal with zero TURN dependency.
 */
public final class WebRtcCallEngine {

    public static final List<String> GOOGLE_STUN_SERVERS = List.of(
        "stun:stun.l.google.com:19302",
        "stun:stun1.l.google.com:19302",
        "stun:stun2.l.google.com:19302",
        "stun:stun3.l.google.com:19302",
        "stun:stun4.l.google.com:19302"
    );

    private static PeerConnectionFactory sharedFactory;

    private static synchronized PeerConnectionFactory getFactory() {
        if (sharedFactory == null) {
            sharedFactory = new PeerConnectionFactory();
        }
        return sharedFactory;
    }

    public static synchronized void shutdownFactory() {
        if (sharedFactory != null) {
            try { sharedFactory.dispose(); } catch (Throwable ignored) {}
            sharedFactory = null;
        }
    }

    public interface CallListener {
        void onSignal(String signalType, String payload);
        void onStatusChanged(String statusText, boolean connected);
        void onLocalVideoImage(WritableImage image);
        void onRemoteVideoImage(WritableImage image);
        void onCallError(String message);
    }

    private final boolean videoEnabled;
    private final CallListener listener;
    private final Queue<RTCIceCandidate> pendingRemoteCandidates = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile boolean remoteDescriptionSet = false;

    private RTCPeerConnection peerConnection;
    private AudioTrackSource localAudioSource;
    private AudioTrack localAudioTrack;
    private RTCRtpSender audioSender;

    private VideoDeviceSource localVideoSource;
    private VideoTrack localVideoTrack;
    private RTCRtpSender videoSender;
    private FxVideoRenderer localVideoRenderer;

    private VideoTrack remoteVideoTrack;
    private FxVideoRenderer remoteVideoRenderer;

    public WebRtcCallEngine(boolean videoEnabled, CallListener listener) {
        this.videoEnabled = videoEnabled;
        this.listener = listener;
    }

    public synchronized void startPeerConnection(boolean createOfferNow) {
        if (closed.get() || peerConnection != null) return;
        try {
            PeerConnectionFactory factory = getFactory();

            RTCConfiguration config = new RTCConfiguration();
            RTCIceServer stunServer = new RTCIceServer();
            stunServer.urls.addAll(GOOGLE_STUN_SERVERS);
            config.iceServers.add(stunServer);

            peerConnection = factory.createPeerConnection(config, new PeerConnectionObserver() {
                @Override
                public void onIceCandidate(RTCIceCandidate candidate) {
                    if (closed.get() || candidate == null || candidate.sdp == null) return;
                    String packed = (candidate.sdpMid == null ? "" : candidate.sdpMid)
                        + "\n" + candidate.sdpMLineIndex
                        + "\n" + candidate.sdp;
                    listener.onSignal("ICE", packed);
                }

                @Override
                public void onConnectionChange(RTCPeerConnectionState state) {
                    if (closed.get() || state == null) return;
                    switch (state) {
                        case CONNECTING -> listener.onStatusChanged("Connecting via Google STUN...", false);
                        case CONNECTED -> listener.onStatusChanged("Connected (P2P)", true);
                        case DISCONNECTED -> listener.onStatusChanged("Reconnecting...", false);
                        case FAILED -> listener.onCallError("Peer-to-peer connection failed (strict NAT/firewall).");
                        case CLOSED -> listener.onStatusChanged("Call ended", false);
                        default -> {}
                    }
                }

                @Override
                public void onTrack(RTCRtpTransceiver transceiver) {
                    if (closed.get() || transceiver == null || transceiver.getReceiver() == null) return;
                    MediaStreamTrack track = transceiver.getReceiver().getTrack();
                    if (track instanceof VideoTrack videoTrack) {
                        attachRemoteVideoTrack(videoTrack);
                    }
                }
            });

            attachLocalAudio(factory);
            if (videoEnabled) {
                attachLocalVideo(factory);
            }

            if (createOfferNow) {
                createAndSendOffer();
            }
        } catch (Throwable ex) {
            listener.onCallError("WebRTC setup failed: " + ex.getMessage());
        }
    }

    private void attachLocalAudio(PeerConnectionFactory factory) {
        AudioOptions options = new AudioOptions();
        options.echoCancellation = true;
        options.autoGainControl = true;
        options.noiseSuppression = true;
        options.highpassFilter = true;

        localAudioSource = factory.createAudioSource(options);
        localAudioTrack = factory.createAudioTrack("waylink-audio", localAudioSource);
        audioSender = peerConnection.addTrack(localAudioTrack, List.of("waylink-stream"));
    }

    private void attachLocalVideo(PeerConnectionFactory factory) {
        List<VideoDevice> devices = MediaDevices.getVideoCaptureDevices();
        if (devices == null || devices.isEmpty()) {
            listener.onStatusChanged("No camera found — voice only", false);
            return;
        }
        VideoDevice camera = devices.get(0);
        VideoCaptureCapability bestCap = chooseBestCapability(MediaDevices.getVideoCaptureCapabilities(camera));

        localVideoSource = new VideoDeviceSource();
        localVideoSource.setVideoCaptureDevice(camera);
        if (bestCap != null) {
            localVideoSource.setVideoCaptureCapability(bestCap);
        }
        localVideoSource.start();

        localVideoTrack = factory.createVideoTrack("waylink-video", localVideoSource);
        localVideoRenderer = new FxVideoRenderer(listener::onLocalVideoImage, closed);
        localVideoTrack.addSink(localVideoRenderer);
        videoSender = peerConnection.addTrack(localVideoTrack, List.of("waylink-stream"));
    }

    private VideoCaptureCapability chooseBestCapability(List<VideoCaptureCapability> caps) {
        if (caps == null || caps.isEmpty()) return null;
        VideoCaptureCapability best = caps.get(0);
        int bestScore = Integer.MAX_VALUE;
        for (VideoCaptureCapability cap : caps) {
            int score = Math.abs(cap.width - 640) + Math.abs(cap.height - 480) + Math.abs(cap.frameRate - 30) * 10;
            if (score < bestScore) {
                bestScore = score;
                best = cap;
            }
        }
        return best;
    }

    private synchronized void attachRemoteVideoTrack(VideoTrack track) {
        if (closed.get()) return;
        if (remoteVideoTrack != null && remoteVideoRenderer != null) {
            try { remoteVideoTrack.removeSink(remoteVideoRenderer); } catch (Throwable ignored) {}
        }
        remoteVideoTrack = track;
        remoteVideoRenderer = new FxVideoRenderer(listener::onRemoteVideoImage, closed);
        remoteVideoTrack.addSink(remoteVideoRenderer);
    }

    private void createAndSendOffer() {
        RTCOfferOptions opts = new RTCOfferOptions();
        peerConnection.createOffer(opts, new CreateSessionDescriptionObserver() {
            @Override
            public void onSuccess(RTCSessionDescription offer) {
                if (closed.get() || peerConnection == null) return;
                peerConnection.setLocalDescription(offer, new SetSessionDescriptionObserver() {
                    @Override
                    public void onSuccess() {
                        listener.onSignal("OFFER", offer.sdp);
                    }

                    @Override
                    public void onFailure(String error) {
                        listener.onCallError("Failed to set local offer: " + error);
                    }
                });
            }

            @Override
            public void onFailure(String error) {
                listener.onCallError("Failed to create offer: " + error);
            }
        });
    }

    public synchronized void handleRemoteOffer(String sdp) {
        if (closed.get()) return;
        if (peerConnection == null) {
            startPeerConnection(false);
        }
        if (peerConnection == null) return;

        RTCSessionDescription offer = new RTCSessionDescription(RTCSdpType.OFFER, sdp);
        peerConnection.setRemoteDescription(offer, new SetSessionDescriptionObserver() {
            @Override
            public void onSuccess() {
                remoteDescriptionSet = true;
                flushPendingIceCandidates();
                if (closed.get() || peerConnection == null) return;
                peerConnection.createAnswer(new RTCAnswerOptions(), new CreateSessionDescriptionObserver() {
                    @Override
                    public void onSuccess(RTCSessionDescription answer) {
                        if (closed.get() || peerConnection == null) return;
                        peerConnection.setLocalDescription(answer, new SetSessionDescriptionObserver() {
                            @Override
                            public void onSuccess() {
                                listener.onSignal("ANSWER", answer.sdp);
                            }

                            @Override
                            public void onFailure(String error) {
                                listener.onCallError("Failed to set local answer: " + error);
                            }
                        });
                    }

                    @Override
                    public void onFailure(String error) {
                        listener.onCallError("Failed to create answer: " + error);
                    }
                });
            }

            @Override
            public void onFailure(String error) {
                listener.onCallError("Failed to apply remote offer: " + error);
            }
        });
    }

    public synchronized void handleRemoteAnswer(String sdp) {
        if (closed.get() || peerConnection == null) return;
        RTCSessionDescription answer = new RTCSessionDescription(RTCSdpType.ANSWER, sdp);
        peerConnection.setRemoteDescription(answer, new SetSessionDescriptionObserver() {
            @Override
            public void onSuccess() {
                remoteDescriptionSet = true;
                flushPendingIceCandidates();
            }

            @Override
            public void onFailure(String error) {
                listener.onCallError("Failed to apply remote answer: " + error);
            }
        });
    }

    public void handleRemoteIceCandidate(String packed) {
        if (closed.get() || packed == null) return;
        String[] lines = packed.split("\n", 3);
        if (lines.length < 3) return;
        int mLineIndex;
        try {
            mLineIndex = Integer.parseInt(lines[1].trim());
        } catch (NumberFormatException e) {
            return;
        }
        RTCIceCandidate candidate = new RTCIceCandidate(lines[0], mLineIndex, lines[2]);
        if (remoteDescriptionSet && peerConnection != null) {
            try { peerConnection.addIceCandidate(candidate); } catch (Throwable ignored) {}
        } else {
            pendingRemoteCandidates.offer(candidate);
        }
    }

    private void flushPendingIceCandidates() {
        RTCIceCandidate candidate;
        while ((candidate = pendingRemoteCandidates.poll()) != null) {
            if (closed.get() || peerConnection == null) break;
            try { peerConnection.addIceCandidate(candidate); } catch (Throwable ignored) {}
        }
    }

    public void setMicMuted(boolean muted) {
        if (localAudioTrack != null && !closed.get()) {
            try { localAudioTrack.setEnabled(!muted); } catch (Throwable ignored) {}
        }
    }

    public void setCameraEnabled(boolean enabled) {
        if (localVideoTrack != null && !closed.get()) {
            try { localVideoTrack.setEnabled(enabled); } catch (Throwable ignored) {}
        }
    }

    public void setSpeakerMuted(boolean muted) {
        if (peerConnection != null && !closed.get()) {
            try { peerConnection.setAudioPlayout(!muted); } catch (Throwable ignored) {}
        }
    }

    public boolean hasLocalCamera() {
        return localVideoTrack != null;
    }

    public synchronized void close() {
        if (!closed.compareAndSet(false, true)) return;
        pendingRemoteCandidates.clear();

        if (localVideoSource != null) {
            try { localVideoSource.stop(); } catch (Throwable ignored) {}
        }
        if (localVideoTrack != null && localVideoRenderer != null) {
            try { localVideoTrack.removeSink(localVideoRenderer); } catch (Throwable ignored) {}
        }
        if (remoteVideoTrack != null && remoteVideoRenderer != null) {
            try { remoteVideoTrack.removeSink(remoteVideoRenderer); } catch (Throwable ignored) {}
        }
        if (peerConnection != null) {
            if (audioSender != null) {
                try { peerConnection.removeTrack(audioSender); } catch (Throwable ignored) {}
            }
            if (videoSender != null) {
                try { peerConnection.removeTrack(videoSender); } catch (Throwable ignored) {}
            }
            try { peerConnection.close(); } catch (Throwable ignored) {}
            peerConnection = null;
        }
        audioSender = null;
        videoSender = null;
        if (localVideoTrack != null) {
            try { localVideoTrack.dispose(); } catch (Throwable ignored) {}
            localVideoTrack = null;
        }
        if (localVideoSource != null) {
            try { localVideoSource.dispose(); } catch (Throwable ignored) {}
            localVideoSource = null;
        }
        if (localAudioTrack != null) {
            try { localAudioTrack.dispose(); } catch (Throwable ignored) {}
            localAudioTrack = null;
        }
        if (localAudioSource != null) {
            try { localAudioSource.dispose(); } catch (Throwable ignored) {}
            localAudioSource = null;
        }
        remoteVideoTrack = null;
    }

    /**
     * Converts libwebrtc I420 video frames into JavaFX WritableImage via PixelBuffer
     * with frame-drop throttling so slow UI ticks never stall the native video thread.
     */
    private static final class FxVideoRenderer implements VideoTrackSink {
        private final Consumer<WritableImage> onImageReady;
        private final AtomicBoolean engineClosed;
        private final AtomicBoolean uiBusy = new AtomicBoolean(false);

        private byte[] stagingBytes;
        private int fxWidth = -1;
        private int fxHeight = -1;
        private ByteBuffer fxBuffer;
        private PixelBuffer<ByteBuffer> pixelBuffer;
        private WritableImage fxImage;

        FxVideoRenderer(Consumer<WritableImage> onImageReady, AtomicBoolean engineClosed) {
            this.onImageReady = onImageReady;
            this.engineClosed = engineClosed;
        }

        @Override
        public void onVideoFrame(VideoFrame frame) {
            if (engineClosed.get() || frame == null || frame.buffer == null) return;
            if (!uiBusy.compareAndSet(false, true)) return;

            I420Buffer i420 = null;
            try {
                i420 = frame.buffer.toI420();
                int width = i420.getWidth();
                int height = i420.getHeight();
                if (width <= 0 || height <= 0) {
                    uiBusy.set(false);
                    return;
                }
                int needed = width * height * 4;
                if (stagingBytes == null || stagingBytes.length != needed) {
                    stagingBytes = new byte[needed];
                }
                // On little-endian x86_64 Windows, libyuv FourCC.ARGB writes [B, G, R, A] bytes,
                // which maps directly to JavaFX PixelFormat.getByteBgraPreInstance().
                VideoBufferConverter.convertFromI420(i420, stagingBytes, FourCC.ARGB);

                final int frameW = width;
                final int frameH = height;
                final byte[] frameCopy = stagingBytes;
                Platform.runLater(() -> {
                    try {
                        if (engineClosed.get()) return;
                        if (fxImage == null || fxWidth != frameW || fxHeight != frameH) {
                            fxWidth = frameW;
                            fxHeight = frameH;
                            fxBuffer = ByteBuffer.allocateDirect(frameW * frameH * 4);
                            pixelBuffer = new PixelBuffer<>(frameW, frameH, fxBuffer, PixelFormat.getByteBgraPreInstance());
                            fxImage = new WritableImage(pixelBuffer);
                            onImageReady.accept(fxImage);
                        }
                        fxBuffer.clear();
                        fxBuffer.put(frameCopy, 0, frameW * frameH * 4);
                        fxBuffer.flip();
                        pixelBuffer.updateBuffer(pb -> null);
                    } finally {
                        uiBusy.set(false);
                    }
                });
            } catch (Throwable ex) {
                uiBusy.set(false);
            } finally {
                if (i420 != null) {
                    try { i420.release(); } catch (Throwable ignored) {}
                }
            }
        }
    }
}
