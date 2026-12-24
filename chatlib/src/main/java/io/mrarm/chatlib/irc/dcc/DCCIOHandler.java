package io.mrarm.chatlib.irc.dcc;

import java.io.IOException;
import java.nio.channels.*;
import java.nio.channels.spi.AbstractSelectableChannel;

public class DCCIOHandler implements Runnable {

    private static final DCCIOHandler instanceSingleton = new DCCIOHandler();

    public static DCCIOHandler getInstance() {
        return instanceSingleton;
    }


    private Thread thread;
    private Selector selector;
    private final Object selectorLock = new Object();
    private boolean running = false;

    public DCCIOHandler() {
        try {
            selector = Selector.open();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public SelectionKey register(AbstractSelectableChannel channel, int ops, SelectHandler callback)
            throws ClosedChannelException {
        SelectionKey ret;
        synchronized (selectorLock) {
            selector.wakeup();
            ret = channel.register(selector, ops, callback);
        }
        startIfNeeded();
        return ret;
    }

    public void unregister(SelectionKey key) {
        synchronized (selectorLock) {
            key.cancel();
            selector.wakeup();
        }
    }

    @Override
    public void run() {
        while (true) {
            try {
                synchronized (selectorLock) {
                    // Process cancelled keys before deciding whether to block.
                    selector.selectNow();
                    if (selector.keys().isEmpty()) {
                        running = false;
                        break;
                    }
                }
                if (selector.selectedKeys().isEmpty()) selector.select();
            } catch (IOException e) {
                e.printStackTrace();
            }
            java.util.Iterator<SelectionKey> selected = selector.selectedKeys().iterator();
            while (selected.hasNext()) {
                SelectionKey k = selected.next();
                selected.remove();
                try {
                    ((SelectHandler) k.attachment()).onSelect(k);
                } catch (CancelledKeyException ignored) {
                } catch (IOException err) {
                    err.printStackTrace();
                }
            }
        }
    }



    void startIfNeeded() {
        synchronized (selectorLock) {
            if (running)
                return;
            running = true;
        }
        thread = new Thread(this);
        thread.start();
    }


    public interface SelectHandler {

        void onSelect(SelectionKey key) throws IOException;

    }

}
