package com.nexachat.feature.groupcall;

import android.os.Handler;
import android.os.Looper;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.network.SessionBoundRequest;
import java.io.IOException;
import java.util.UUID;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Per-activity, session-bound channel. Only forwards room messages to the
 * conversation chosen by Android. No client-supplied URLs or headers.
 * Port and session state are confined to the main thread.
 */
final class GroupCallChannel {
    private static final MediaType JSON = MediaType.get("application/json");
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient http;
    private final HttpUrl room;
    private final SessionBoundRequest session;
    private final boolean video;
    private WebMessagePort port;
    private String roomSession;
    private boolean joined;
    private boolean closed;

    GroupCallChannel(OkHttpClient http, UUID conversationId, long epoch, boolean video) {
        this.http = http;
        this.session = new SessionBoundRequest(epoch);
        this.video = video;
        this.room = HttpUrl.get(AppConfig.API_BASE_URL).newBuilder()
                .addPathSegments("api/v1/conversations")
                .addPathSegment(conversationId.toString())
                .addPathSegment("group-call").build();
    }

    void connect(WebMessagePort port, Runnable ready, Runnable close) {
        this.port = port;
        port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
            @Override public void onMessage(WebMessagePort channel, WebMessage message) {
                if (closed) return;
                String data = message.getData();
                if ("ready".equals(data)) {
                    ready.run();
                } else if ("close".equals(data)) {
                    close.run();
                } else {
                    try {
                        if (data == null || data.length() > 150_000) throw new JSONException("size");
                        receive(new JSONObject(data));
                    } catch (JSONException | IllegalArgumentException ex) {
                        close.run();
                    }
                }
            }
        });
    }

    private void receive(JSONObject message) throws JSONException {
        int id = message.getInt("id");
        String op = message.getString("operation");
        JSONObject incoming = message.getJSONObject("body");
        JSONObject body = new JSONObject();
        if ("join".equals(op)) {
            if (joined) throw new JSONException("already joined");
            joined = true;
            body.put("video", video);
        } else {
            if (roomSession == null || !roomSession.equals(incoming.getString("sessionId"))) {
                throw new JSONException("invalid room");
            }
            body.put("sessionId", roomSession);
            switch (op) {
                case "poll" -> body.put("after", incoming.getLong("after"));
                case "signal" -> {
                    body.put("to", UUID.fromString(incoming.getString("to")).toString());
                    body.put("payload", incoming.getString("payload"));
                }
                case "leave" -> roomSession = null;
                default -> throw new JSONException("invalid operation");
            }
        }
        send(id, op, body);
    }

    private void send(int id, String op, JSONObject body) {
        Request request = new Request.Builder().url(room.newBuilder().addPathSegment(op).build())
                .tag(SessionBoundRequest.class, session)
                .post(RequestBody.create(body.toString(), JSON)).build();
        http.newCall(request).enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                main.post(() -> reply(id, op, 0, null));
            }
            @Override public void onResponse(Call call, Response response) {
                try (response) {
                    String raw = response.isSuccessful() && response.body() != null
                            ? response.body().string() : "";
                    JSONObject result = raw.isEmpty() ? null : new JSONObject(raw);
                    main.post(() -> reply(id, op, response.code(), result));
                } catch (IOException | JSONException e) {
                    main.post(() -> reply(id, op, 0, null));
                }
            }
        });
    }

    private void reply(int id, String op, int status, JSONObject result) {
        try {
            if ("join".equals(op) && result != null) {
                roomSession = result.optString("sessionId", null);
                if (closed) leave();
            }
            if (closed) return;
            JSONObject event = new JSONObject().put("id", id).put("status", status)
                    .put("result", result);
            port.postMessage(new WebMessage(event.toString()));
        } catch (JSONException | IllegalStateException ex) {
            close();
        }
    }

    private void leave() {
        if (roomSession != null) {
            JSONObject body = new JSONObject();
            try {
                body.put("sessionId", roomSession);
                roomSession = null;
                send(-1, "leave", body);
            } catch (JSONException ignored) {
                // The room heartbeat also expires departed clients.
            }
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        leave();
        if (port != null) port.close();
        port = null;
    }
}
