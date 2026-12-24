package com.nexachat.call.core;

/** Keeps the call and shared error queues tied to each authenticated STOMP open. */
public final class CallQueueSubscriptions {
    public interface Transport {
        void subscribe(String destination);
        void unsubscribe(String destination);
    }

    public static final String CALLS_DESTINATION = "/user/queue/calls";

    private final Transport transport;
    private boolean started;
    private boolean open;

    public CallQueueSubscriptions(Transport transport) {
        this.transport = transport;
    }

    public synchronized void start(boolean currentlyOpen) {
        started = true;
        if (currentlyOpen) onOpen();
    }

    public synchronized void onOpen() {
        if (!started || open) return;
        open = true;
        transport.subscribe(CALLS_DESTINATION);
    }

    public synchronized void onClosed() {
        open = false;
    }

    public synchronized void stop() {
        if (!started) return;
        started = false;
        open = false;
        transport.unsubscribe(CALLS_DESTINATION);
    }
}
