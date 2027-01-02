package io.mrarm.chatlib.irc;

import io.mrarm.chatlib.dto.MessageInfo;
import io.mrarm.chatlib.dto.MessageInfo.DeliveryState;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Bounded, per-connection correlation of local rows and server echoes.
 * Without labeled-response, only exact target/type/text matches are safe.
 */
public final class OutgoingMessageTracker {
    private static final int MAX_PENDING = 256;
    private static final long TIMEOUT_SECONDS = 60;
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "IRC outgoing timeout");
        t.setDaemon(true);
        return t;
    });
    static { TIMER.setRemoveOnCancelPolicy(true); }

    private final ServerConnectionData connection;
    private final ArrayDeque<Entry> pending = new ArrayDeque<>();

    OutgoingMessageTracker(ServerConnectionData connection) { this.connection = connection; }

    private static final class Entry {
        final String channel;
        final String target;
        final MessageInfo message;
        ScheduledFuture<?> timeout;
        Entry(String channel, String target, MessageInfo message) {
            this.channel = channel; this.target = target; this.message = message;
        }
    }

    synchronized void addLocal(ChannelData channel, String target, MessageInfo message,
                               DeliveryState state, String error) {
        MessageInfo local = message.withDelivery(state, UUID.randomUUID().toString(), error);
        channel.addMessage(local);
        if (local.getStorageId() == null || state == DeliveryState.FAILED) return;
        while (pending.size() >= MAX_PENDING) finishUnconfirmed(pending.removeFirst());
        Entry entry = new Entry(channel.getName(), target, local);
        pending.addLast(entry);
        entry.timeout = TIMER.schedule(() -> expire(entry), TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    synchronized boolean confirm(ChannelData channel, String target, MessageInfo echo) {
        Iterator<Entry> iterator = pending.iterator();
        while (iterator.hasNext()) {
            Entry entry = iterator.next();
            if (entry.message.getDeliveryState() != DeliveryState.PENDING ||
                    !entry.channel.equalsIgnoreCase(channel.getName()) ||
                    !entry.target.equalsIgnoreCase(target) ||
                    entry.message.getType() != echo.getType() ||
                    !Objects.equals(entry.message.getMessage(), echo.getMessage()) ||
                    !Objects.equals(entry.message.getReplyToIrcMessageId(), echo.getReplyToIrcMessageId()))
                continue;
            iterator.remove();
            cancel(entry);
            io.mrarm.chatlib.dto.MessageSenderInfo a=entry.message.getSender(),b=echo.getSender();
            if(b.getObservedAccount()==null&&a.getObservedAccount()!=null
                    &&java.util.Objects.equals(a.getUser(),b.getUser())&&a.getHost()!=null
                    &&a.getHost().equalsIgnoreCase(b.getHost()))b=a;
            replace(entry,echo.withDelivery(DeliveryState.CONFIRMED,entry.message.getOutgoingId(),null,b));
            return true;
        }
        return false;
    }

    public synchronized void noteNumeric(String command, List<String> params) {
        if (!("716".equals(command) || "404".equals(command)) || params.size() < 2 ||
                !params.get(0).equalsIgnoreCase(connection.getUserNick())) return;
        String target = params.get(1);
        Entry first = null;
        int matches = 0;
        boolean lacksEcho = false;
        for (Entry entry : pending) {
            if (!entry.target.equalsIgnoreCase(target)) continue;
            if (first == null) first = entry;
            matches++;
            lacksEcho |= entry.message.getDeliveryState() == DeliveryState.UNCONFIRMED;
        }
        // Without echo-message, earlier successful writes have no acknowledgement.
        // Do not attribute a target-only rejection to the wrong row.
        if (first == null || (lacksEcho && matches > 1)) return;
        pending.remove(first);
        cancel(first);
        replace(first, first.message.withDelivery(DeliveryState.FAILED,
                first.message.getOutgoingId(), command));
    }

    private synchronized void expire(Entry entry) {
        if (pending.remove(entry)) finishUnconfirmed(entry);
    }

    public synchronized void disconnected() {
        while (!pending.isEmpty()) finishUnconfirmed(pending.removeFirst());
    }

    private void finishUnconfirmed(Entry entry) {
        cancel(entry);
        if (entry.message.getDeliveryState() == DeliveryState.PENDING)
            replace(entry, entry.message.withDelivery(DeliveryState.UNCONFIRMED,
                    entry.message.getOutgoingId(), null));
    }

    private void cancel(Entry entry) {
        if (entry.timeout != null) entry.timeout.cancel(false);
    }

    private void replace(Entry entry, MessageInfo message) {
        try {
            connection.getMessageStorageApi().updateOutgoingMessage(entry.channel, entry.message, message).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException e) {
            System.err.println("Could not update outgoing IRC message: " + e.getClass().getSimpleName());
        }
    }
}
