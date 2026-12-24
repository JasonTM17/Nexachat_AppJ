package com.nexachat.feature.groupcall.service;


import com.nexachat.feature.groupcall.model.GroupCallLog;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import androidx.annotation.Nullable;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.Moshi;
import com.squareup.moshi.Types;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Per-activity, session-bound channel. Only forwards room messages to the
 * conversation chosen by Android. No client-supplied URLs or headers.
 * Port and session state are confined to the main thread.
 *
 * <p>The join is acknowledged as {@code JOINED} only after a 2xx reply that
 * carries a non-empty {@code sessionId}. Failed or malformed joins stay
 * retryable instead of poisoning the channel; {@code leave} is sent only while
 * a valid room session is held. A cleanup {@code leave} carrying a stale session
 * when no matching joined session is held is acknowledged as a benign no-op
 * without contacting the server or closing the channel.
 *
 * <p>Lease recovery: a session-bound {@code active} probe (bodyless
 * {@code GET {room}/active}) is allowed only while a joined room session is
 * held and never sends leave. Duplicate joins are rejected with 409 only while
 * a join is in flight ({@code JOINING}) or while {@code JOINED} without a
 * preceding active probe. A valid probe arms exactly one recovery {@code join}
 * that replaces the stale local session without sending leave; the join reply
 * overwrites {@code roomSession}. A failed recovery join clears the session and
 * returns to {@code FAILED} (retryable, no stale leave sent); a subsequent
 * script cleanup leave with the replaced session is ignored without closing.
 *
 * <p>Effective video: the channel starts with the native default passed to the
 * constructor. Each accepted join may carry an explicit boolean {@code video}
 * (the script's effective media after camera fallback); when that changes the
 * effective flag, the optional listener is notified so native UI (ongoing
 * notification) can follow the room.
 */
public final class GroupCallChannel {
    public interface Port {
        void setMessageHandler(MessageHandler handler);
        void postMessage(String data);
        void close();
    }

    public interface MessageHandler {
        void onMessage(@Nullable String data);
    }

    /** Receives the room's effective video flag when an accepted join changes it. */
    public interface VideoListener {
        void onVideoChanged(boolean video);
    }

    public enum JoinState { IDLE, JOINING, JOINED, FAILED }

    public static final int STATUS_INVALID_RESPONSE = 502;
    private static final int MAX_MESSAGE_CHARS = 150_000;
    private static final int MAX_ACTIVE_RESPONSE_CHARS = 16_384;
    private static final MediaType JSON = MediaType.get("application/json");
    private static final Moshi MOSHI = new Moshi.Builder().build();
    private static final JsonAdapter<Map<String, Object>> MAP =
            MOSHI.adapter(Types.newParameterizedType(Map.class, String.class, Object.class));
    private static final JsonAdapter<Object> ANY = MOSHI.adapter(Object.class);
    private static final VideoListener NO_OP_VIDEO_LISTENER = video -> { };

    private final OkHttpClient http;
    private final HttpUrl room;
    private final SessionBoundRequest session;
    private final VideoListener videoListener;
    private final Executor main;
    private Port port;
    @Nullable private String roomSession;
    private JoinState joinState = JoinState.IDLE;
    private boolean rejoinArmed;
    private boolean closed;
    private boolean effectiveVideo;

    public GroupCallChannel(OkHttpClient http, UUID conversationId, long epoch, boolean video) {
        this(http, conversationId, epoch, video, (VideoListener) null);
    }

    public GroupCallChannel(OkHttpClient http, UUID conversationId, long epoch, boolean video,
                     @Nullable VideoListener listener) {
        this(http, conversationId, epoch, video,
                HttpUrl.get(AppConfig.API_BASE_URL), mainThreadExecutor(), listener);
    }

    public GroupCallChannel(OkHttpClient http, UUID conversationId, long epoch, boolean video,
                     HttpUrl baseUrl, Executor main) {
        this(http, conversationId, epoch, video, baseUrl, main, null);
    }

    public GroupCallChannel(OkHttpClient http, UUID conversationId, long epoch, boolean video,
                     HttpUrl baseUrl, Executor main, @Nullable VideoListener listener) {
        this.http = http;
        this.session = new SessionBoundRequest(epoch);
        this.effectiveVideo = video;
        this.videoListener = listener == null ? NO_OP_VIDEO_LISTENER : listener;
        this.main = main;
        this.room = baseUrl.newBuilder()
                .addPathSegments("api/v1/conversations")
                .addPathSegment(conversationId.toString())
                .addPathSegment("group-call").build();
    }

    private static Executor mainThreadExecutor() {
        Handler handler = new Handler(Looper.getMainLooper());
        return handler::post;
    }

    public void connect(WebMessagePort port, Runnable ready, Runnable close) {
        connect(new WebViewPort(port), ready, close);
    }

    public void connect(Port target, Runnable ready, Runnable close) {
        this.port = target;
        target.setMessageHandler(data -> {
            if (closed) return;
            if ("ready".equals(data)) {
                ready.run();
                return;
            }
            if ("close".equals(data)) {
                close.run();
                return;
            }
            if (data == null || data.length() > MAX_MESSAGE_CHARS) {
                GroupCallLog.w("protocol error: message size");
                close.run();
                return;
            }
            try {
                Map<String, Object> message = MAP.fromJson(data);
                if (message == null) throw new IllegalArgumentException("empty message");
                receive(message);
            } catch (IOException | RuntimeException failure) {
                GroupCallLog.w("protocol error: " + failure.getClass().getSimpleName());
                close.run();
            }
        });
    }

    public JoinState joinState() {
        return joinState;
    }

    /** Current effective video flag: native default until a join overrides it. */
    public boolean effectiveVideo() {
        return effectiveVideo;
    }

    @Nullable
    public String roomSession() {
        return roomSession;
    }

    private void updateEffectiveVideo(boolean nextVideo) {
        if (nextVideo == effectiveVideo) return;
        effectiveVideo = nextVideo;
        try {
            videoListener.onVideoChanged(effectiveVideo);
        } catch (RuntimeException failure) {
            // A listener failure must never tear down the room channel.
            GroupCallLog.w("video listener failed");
        }
    }

    private void receive(Map<String, Object> message) {
        int id = requireInt(message.get("id"), "id");
        String op = requireString(message.get("operation"), "operation");
        if ("active".equals(op)) {
            String session = roomSession;
            if (joinState != JoinState.JOINED || session == null) {
                throw new IllegalArgumentException("invalid room");
            }
            Object rawActiveBody = message.get("body");
            if (rawActiveBody != null) {
                if (!(rawActiveBody instanceof Map<?, ?> claimed)) {
                    throw new IllegalArgumentException("body");
                }
                Object claimedSession = claimed.get("sessionId");
                if (claimedSession != null && !session.equals(claimedSession)) {
                    throw new IllegalArgumentException("invalid room");
                }
            }
            rejoinArmed = true;
            GroupCallLog.d("active request");
            sendActive(id);
            return;
        }
        Object rawBody = message.get("body");
        if (!(rawBody instanceof Map<?, ?> incoming)) {
            throw new IllegalArgumentException("body");
        }
        switch (op) {
            case "join" -> {
                Object requestedVideo = incoming.get("video");
                if (requestedVideo != null && !(requestedVideo instanceof Boolean)) {
                    throw new IllegalArgumentException("video");
                }
                // Missing/null keeps the current effective flag (initially the
                // native constructor default); explicit boolean wins.
                boolean joinVideo = requestedVideo instanceof Boolean value ? value : effectiveVideo;
                if (joinState == JoinState.JOINING
                        || (joinState == JoinState.JOINED && !rejoinArmed)) {
                    GroupCallLog.d("join duplicate op rejected state=" + joinState);
                    postReply(id, 409, null);
                    return;
                }
                if (joinState == JoinState.JOINED) {
                    // Recovery after an active probe: replace the stale local session
                    // without sending leave; a server join is idempotent per room.
                    roomSession = null;
                }
                rejoinArmed = false;
                joinState = JoinState.JOINING;
                updateEffectiveVideo(joinVideo);
                GroupCallLog.d("join request video=" + joinVideo);
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("video", joinVideo);
                send(id, op, body);
            }
            case "poll", "signal" -> {
                String session = roomSession;
                if (joinState != JoinState.JOINED || session == null
                        || !session.equals(incoming.get("sessionId"))) {
                    throw new IllegalArgumentException("invalid room");
                }
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("sessionId", session);
                if ("poll".equals(op)) {
                    body.put("after", requireLong(incoming.get("after"), "after"));
                } else {
                    String to = requireString(incoming.get("to"), "to");
                    String payload = requireString(incoming.get("payload"), "payload");
                    String validTo;
                    try {
                        validTo = UUID.fromString(to).toString();
                    } catch (IllegalArgumentException invalid) {
                        throw new IllegalArgumentException("to");
                    }
                    body.put("to", validTo);
                    body.put("payload", payload);
                }
                send(id, op, body);
            }
            case "leave" -> {
                String session = roomSession;
                if (joinState != JoinState.JOINED || session == null) {
                    // Script cleanup leave after a failed join/recovery (or with no
                    // room held) must not close the activity as a protocol error.
                    GroupCallLog.d("leave ignored state=" + joinState);
                    postReply(id, 204, null);
                    return;
                }
                if (!session.equals(incoming.get("sessionId"))) {
                    throw new IllegalArgumentException("invalid room");
                }
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("sessionId", session);
                // Clear locally before dispatch so close() cannot send a second leave.
                roomSession = null;
                joinState = JoinState.IDLE;
                rejoinArmed = false;
                GroupCallLog.d("leave request");
                send(id, op, body);
            }
            default -> throw new IllegalArgumentException("invalid operation");
        }
    }

    private void send(int id, String op, Map<String, Object> body) {
        final String json;
        try {
            json = MAP.toJson(body);
        } catch (RuntimeException failure) {
            reply(id, op, 0, null);
            return;
        }
        Request request = new Request.Builder().url(room.newBuilder().addPathSegment(op).build())
                .tag(SessionBoundRequest.class, session)
                .post(RequestBody.create(json, JSON)).build();
        http.newCall(request).enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                GroupCallLog.d("network failure op=" + op);
                main.execute(() -> reply(id, op, 0, null));
            }

            @Override public void onResponse(Call call, Response response) {
                int code = response.code();
                String raw = "";
                try (response) {
                    if (response.isSuccessful() && response.body() != null) {
                        raw = response.body().string();
                    }
                } catch (IOException error) {
                    raw = "";
                }
                Object parsed = null;
                boolean parsedOk = true;
                if (!raw.isEmpty()) {
                    try {
                        parsed = ANY.fromJson(raw);
                    } catch (IOException | RuntimeException failure) {
                        parsedOk = false;
                    }
                }
                final Object result = parsed;
                final int status = parsedOk ? code : 0;
                main.execute(() -> reply(id, op, status, result));
            }
        });
    }

    private void sendActive(int id) {
        Request request = new Request.Builder()
                .url(room.newBuilder().addPathSegment("active").build())
                .tag(SessionBoundRequest.class, session)
                .get()
                .build();
        http.newCall(request).enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                GroupCallLog.d("network failure op=active");
                main.execute(() -> reply(id, "active", 0, null));
            }

            @Override public void onResponse(Call call, Response response) {
                int code = response.code();
                boolean ok = response.isSuccessful();
                String raw = "";
                boolean oversized = false;
                try (response) {
                    ResponseBody body = response.body();
                    if (body != null) {
                        long declared = body.contentLength();
                        if (ok && declared > MAX_ACTIVE_RESPONSE_CHARS) {
                            oversized = true;
                        } else {
                            raw = body.string();
                            if (ok && raw.length() > MAX_ACTIVE_RESPONSE_CHARS) oversized = true;
                        }
                    }
                } catch (IOException error) {
                    raw = "";
                }
                int status = code;
                Object result = null;
                if (ok) {
                    Map<String, Object> active = oversized ? null : activeResult(raw);
                    if (active == null) {
                        status = STATUS_INVALID_RESPONSE;
                    } else {
                        result = active;
                    }
                } else if (!raw.isEmpty()) {
                    try {
                        result = ANY.fromJson(raw);
                    } catch (IOException | RuntimeException failure) {
                        result = null;
                    }
                }
                final int replyStatus = status;
                final Object replyResult = result;
                main.execute(() -> reply(id, "active", replyStatus, replyResult));
            }
        });
    }

    /** Validates and normalizes the active snapshot to {@code {active, participants, video}}. */
    @Nullable
    private static Map<String, Object> activeResult(@Nullable String raw) {
        if (raw == null || raw.isBlank()) return null;
        Object parsed;
        try {
            parsed = ANY.fromJson(raw);
        } catch (IOException | RuntimeException failure) {
            return null;
        }
        if (!(parsed instanceof Map<?, ?> map)) return null;
        Object active = map.get("active");
        Object participants = map.get("participants");
        Object video = map.get("video");
        if (!(active instanceof Boolean) || !(video instanceof Boolean)) return null;
        if (!(participants instanceof Number number)) return null;
        double count = number.doubleValue();
        if (count != Math.rint(count) || count < 0 || count > Integer.MAX_VALUE) return null;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("active", active);
        result.put("participants", number.intValue());
        result.put("video", video);
        return result;
    }

    private void reply(int id, String op, int status, @Nullable Object result) {
        if ("join".equals(op)) {
            String session = status >= 200 && status < 300 ? sessionId(result) : null;
            if (session == null) {
                joinState = JoinState.FAILED;
                roomSession = null;
                if (status >= 200 && status < 300) status = STATUS_INVALID_RESPONSE;
                result = null;
                GroupCallLog.w("join failed status=" + status);
            } else {
                joinState = JoinState.JOINED;
                roomSession = session;
                GroupCallLog.d("join ok status=" + status);
                if (closed) {
                    leave();
                    return;
                }
            }
        } else {
            GroupCallLog.d("reply op=" + op + " status=" + status);
        }
        if (closed) return;
        postReply(id, status, result);
    }

    private void postReply(int id, int status, @Nullable Object result) {
        Port target = port;
        if (closed || target == null) return;
        try {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("id", id);
            event.put("status", status);
            event.put("result", result);
            target.postMessage(MAP.toJson(event));
        } catch (RuntimeException failure) {
            close();
        }
    }

    private void leave() {
        String session = roomSession;
        rejoinArmed = false;
        if (joinState != JoinState.JOINED || session == null) return;
        roomSession = null;
        joinState = JoinState.IDLE;
        GroupCallLog.d("leave session");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sessionId", session);
        send(-1, "leave", body);
    }

    public void close() {
        if (closed) return;
        closed = true;
        leave();
        Port target = port;
        port = null;
        if (target != null) {
            try {
                target.close();
            } catch (RuntimeException ignored) {
                // The WebView may already be detached.
            }
        }
    }

    @Nullable
    private static String sessionId(@Nullable Object result) {
        if (!(result instanceof Map<?, ?> map)) return null;
        Object value = map.get("sessionId");
        if (!(value instanceof String session) || session.isBlank()) return null;
        return session;
    }

    private static int requireInt(@Nullable Object value, String field) {
        if (!(value instanceof Number number)) throw new IllegalArgumentException(field);
        double raw = number.doubleValue();
        if (raw != Math.rint(raw)) throw new IllegalArgumentException(field);
        return number.intValue();
    }

    private static long requireLong(@Nullable Object value, String field) {
        if (!(value instanceof Number number)) throw new IllegalArgumentException(field);
        double raw = number.doubleValue();
        if (raw != Math.rint(raw)) throw new IllegalArgumentException(field);
        return number.longValue();
    }

    private static String requireString(@Nullable Object value, String field) {
        if (!(value instanceof String text) || text.isEmpty()) {
            throw new IllegalArgumentException(field);
        }
        return text;
    }

    /** Adapts the WebView message port to the pure-Java channel surface. */
    private static final class WebViewPort implements Port {
        private final WebMessagePort port;

        public WebViewPort(WebMessagePort port) {
            this.port = port;
        }

        @Override public void setMessageHandler(MessageHandler handler) {
            port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                @Override public void onMessage(WebMessagePort channel, WebMessage message) {
                    handler.onMessage(message == null ? null : message.getData());
                }
            });
        }

        @Override public void postMessage(String data) {
            port.postMessage(new WebMessage(data));
        }

        @Override public void close() {
            port.close();
        }
    }
}
