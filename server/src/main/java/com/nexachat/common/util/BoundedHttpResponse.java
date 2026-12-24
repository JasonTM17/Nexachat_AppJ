package com.nexachat.common.util;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
/** Applies an absolute nano-clock deadline and a byte limit to a provider response. */
public final class BoundedHttpResponse {
    private BoundedHttpResponse() {
    }

    public static Response send(
            HttpClient client, HttpRequest request, long deadlineNanos, int maxResponseBytes)
            throws IOException, InterruptedException {
        return send(client, request, deadlineNanos, maxResponseBytes, null);
    }

    public static Response send(
            HttpClient client, HttpRequest request, long deadlineNanos, int maxResponseBytes, Runnable beforeSend)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        checkDeadline(deadlineNanos);
        if (beforeSend != null) {
            beforeSend.run();
        }
        var pending = client.<Body>sendAsync(request, response -> {
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return HttpResponse.BodySubscribers.mapping(
                        HttpResponse.BodySubscribers.ofInputStream(), stream -> new Body(new byte[0], stream));
            }
            return HttpResponse.BodySubscribers.mapping(
                    new LimitedBodySubscriber(maxResponseBytes), bytes -> new Body(bytes, null));
        });
        try {
            var response = pending.get(Math.max(0L, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
            // Closing the stream in the mapper can cancel the exchange before it publishes the error status.
            response.body().discardErrorStream();
            checkDeadline(deadlineNanos);
            return new Response(response.statusCode(), response.body().bytes());
        } catch (TimeoutException exception) {
            cancel(pending);
            throw deadlineExceeded();
        } catch (InterruptedException exception) {
            cancel(pending);
            throw exception;
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IOException("Provider response failed", cause);
        }
    }

    private static void cancel(CompletableFuture<HttpResponse<Body>> pending) {
        if (!pending.cancel(true)) {
            pending.thenAccept(response -> response.body().discardErrorStream());
        }
    }

    private static void checkDeadline(long deadlineNanos) throws HttpTimeoutException {
        if (deadlineNanos - System.nanoTime() <= 0) {
            throw deadlineExceeded();
        }
    }

    private static HttpTimeoutException deadlineExceeded() {
        return new HttpTimeoutException("Provider response exceeded its deadline");
    }

    public static final class BodyTooLargeException extends IOException {
    }

    public record Response(int statusCode, byte[] body) {
    }

    private record Body(byte[] bytes, InputStream errorStream) {
        private void discardErrorStream() {
            if (errorStream != null) {
                try {
                    errorStream.close();
                } catch (IOException ignored) {
                    // The recorded status remains valid if closing the unread body fails.
                }
            }
        }
    }

    private static final class LimitedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private int remaining;
        private Flow.Subscription subscription;

        private LimitedBodySubscriber(int maxBytes) {
            remaining = maxBytes;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return delegate.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                int bytes = buffer.remaining();
                if (bytes > remaining) {
                    delegate.onError(new BodyTooLargeException());
                    subscription.cancel();
                    return;
                }
                remaining -= bytes;
            }
            delegate.onNext(buffers);
        }

        @Override
        public void onError(Throwable error) {
            delegate.onError(error);
        }

        @Override
        public void onComplete() {
            delegate.onComplete();
        }
    }
}
