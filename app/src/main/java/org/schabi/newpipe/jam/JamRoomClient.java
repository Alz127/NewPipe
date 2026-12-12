package org.schabi.newpipe.jam;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Small HTTP client for the JamServer room protocol. All callbacks execute on the UI thread;
 * network calls execute on one serial worker so commands stay ordered.
 */
public final class JamRoomClient {
    public interface Listener {
        void onSnapshot(JSONObject snapshot);
        void onError(String message);
    }

    private final String endpoint;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean closed;
    private volatile String code;
    private volatile String token;
    private volatile boolean host;
    private JSONArray lastQueue = new JSONArray();
    private JSONObject lastState;
    private int revision = -1;

    public JamRoomClient(final String serverUrl, final Listener listener) {
        this.endpoint = serverUrl.replaceAll("/+$", "");
        this.listener = listener;
    }

    public String getCode() {
        return code;
    }

    public boolean isHost() {
        return host;
    }

    public JSONObject getLastState() {
        return lastState;
    }

    private JSONObject request(final String path, final JSONObject payload) throws Exception {
        final HttpURLConnection connection = (HttpURLConnection)
                new URL(endpoint + path).openConnection();
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(12000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept", "application/json");
        if (token != null) {
            connection.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (payload != null) {
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream stream = connection.getOutputStream()) {
                stream.write(payload.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        final int status = connection.getResponseCode();
        final InputStream body = status < 400 ? connection.getInputStream()
                : connection.getErrorStream();
        final StringBuilder buffer = new StringBuilder();
        if (body != null) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    body, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null && buffer.length() < 1000000) {
                    buffer.append(line);
                }
            }
        }
        connection.disconnect();
        final JSONObject json = new JSONObject(buffer.length() == 0 ? "{}" : buffer.toString());
        if (status >= 400) {
            throw new IllegalStateException(json.optString("error", "HTTP " + status));
        }
        return json;
    }

    private void emit(final JSONObject reply) {
        if (closed) {
            return;
        }
        if (reply.has("token")) {
            token = reply.optString("token");
        }
        if (reply.has("code")) {
            code = reply.optString("code");
        }
        host = reply.optBoolean("host", host);
        revision = reply.optInt("revision", revision);
        if (reply.has("queue")) {
            lastQueue = reply.optJSONArray("queue");
        }
        try {
            reply.put("queue", lastQueue);
        } catch (final Exception ignored) {
            // Snapshot was already parsed successfully.
        }
        lastState = reply;
        main.post(() -> {
            if (!closed) {
                listener.onSnapshot(reply);
            }
        });
    }

    private void report(final Exception exception) {
        main.post(() -> {
            if (!closed) {
                listener.onError(exception.getMessage() == null
                        ? "Jam connection failed" : exception.getMessage());
            }
        });
    }

    private void poll() {
        if (closed || code == null) {
            return;
        }
        worker.execute(() -> {
            try {
                final JSONObject state = request("/rooms/" + code + "?revision=" + revision,
                        null);
                emit(state);
            } catch (final Exception error) {
                report(error);
            } finally {
                main.postDelayed(() -> {
                    if (!closed) {
                        poll();
                    }
                }, 1200);
            }
        });
    }

    public void host() {
        worker.execute(() -> {
            try {
                emit(request("/rooms", new JSONObject()));
                main.post(this::poll);
            } catch (final Exception error) {
                report(error);
            }
        });
    }

    public void join(final String roomCode) {
        worker.execute(() -> {
            try {
                code = roomCode;
                final JSONObject body = new JSONObject().put("controller", true);
                emit(request("/rooms/" + code + "/join", body));
                main.post(this::poll);
            } catch (final Exception error) {
                report(error);
            }
        });
    }

    public void command(final String action, final JSONObject parameters) {
        if (closed) {
            return;
        }
        worker.execute(() -> {
            if (code == null || token == null) {
                return;
            }
            try {
                final JSONObject body = parameters == null
                        ? new JSONObject() : new JSONObject(parameters.toString());
                body.put("op", action);
                body.put("requestId", UUID.randomUUID().toString());
                final JSONObject reply = request("/rooms/" + code + "/commands", body);
                emit(reply);
            } catch (final Exception error) {
                report(error);
            }
        });
    }

    public String trackIdAt(final int index) {
        final JSONObject entry = lastQueue.optJSONObject(index);
        return entry == null ? null : entry.optString("id", null);
    }

    public void transport(final String operation) {
        final JSONObject state = lastState;
        if (state == null) {
            return;
        }
        try {
            final String current = trackIdAt(state.optInt("index", -1));
            if (current == null) {
                return;
            }
            command(operation, new JSONObject().put("current", current));
        } catch (final Exception error) {
            report(error);
        }
    }

    public void select(final int index) {
        final String target = trackIdAt(index);
        final JSONObject state = lastState;
        if (target == null || state == null) {
            return;
        }
        try {
            command("select", new JSONObject().put("current",
                    trackIdAt(state.optInt("index", -1))).put("target", target));
        } catch (final Exception error) {
            report(error);
        }
    }

    public void move(final int source, final int target) {
        final JSONObject state = lastState;
        if (state == null) {
            return;
        }
        final String itemId = trackIdAt(source);
        if (itemId == null) {
            return;
        }
        try {
            // The target index refers to the queue AFTER removal of source.
            final int beforeIndex = target >= source ? target + 1 : target;
            final String before = trackIdAt(beforeIndex);
            command("move", new JSONObject()
                    .put("current", trackIdAt(state.optInt("index", -1)))
                    .put("target", itemId)
                    .put("before", before == null ? JSONObject.NULL : before));
        } catch (final Exception error) {
            report(error);
        }
    }

    public void playNext(final int index) {
        final JSONObject state = lastState;
        final String target = trackIdAt(index);
        if (state == null || target == null) {
            return;
        }
        try {
            command("playNext", new JSONObject().put("current",
                    trackIdAt(state.optInt("index", -1))).put("target", target));
        } catch (final Exception error) {
            report(error);
        }
    }

    public void shuffle(final boolean enabled) {
        try {
            command("shuffle", new JSONObject().put("enabled", enabled));
        } catch (final Exception error) {
            report(error);
        }
    }

    public void publishQueue(final PlayQueue queue) {
        if (queue == null || queue.isEmpty()) {
            return;
        }
        final JSONArray tracks = new JSONArray();
        for (final PlayQueueItem item : queue.getStreams()) {
            if (item.getDuration() <= 0) {
                continue;
            }
            try {
                final String type = item.getStreamType().name();
                if (!type.equals("VIDEO_STREAM") && !type.equals("AUDIO_STREAM")
                        && !type.equals("POST_LIVE_STREAM")
                        && !type.equals("POST_LIVE_AUDIO_STREAM")) {
                    continue;
                }
                tracks.put(new JSONObject()
                        .put("url", item.getUrl())
                        .put("title", item.getTitle())
                        .put("artist", item.getUploader())
                        .put("duration", item.getDuration())
                        .put("service", item.getServiceId())
                        .put("type", type));
            } catch (final Exception error) {
                report(error);
            }
        }
        if (tracks.length() == 0) {
            return;
        }
        try {
            command("add", new JSONObject().put("tracks", tracks));
        } catch (final Exception error) {
            report(error);
        }
    }

    public void close() {
        closed = true;
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
    }
}
