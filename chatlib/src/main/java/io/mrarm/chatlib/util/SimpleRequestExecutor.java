package io.mrarm.chatlib.util;

import io.mrarm.chatlib.ResponseCallback;
import io.mrarm.chatlib.ResponseErrorCallback;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public class SimpleRequestExecutor {

    private final ExecutorService executor;
    public SimpleRequestExecutor(){executor=Executors.newSingleThreadExecutor();}
    public SimpleRequestExecutor(String name){executor=Executors.newSingleThreadExecutor(r->new Thread(r,name));}

    public void shutdown() { executor.shutdown(); }

    public void queue(final Runnable task) {
        executor.submit(task);
    }

    public void queue(final SettableFuture future, final ExceptionRunnable task,
                      final ResponseErrorCallback errorCallback) {
        executor.submit(() -> {
            try {
                task.run();
            } catch (Exception ex) {
                ex.printStackTrace();
                future.setExecutionException(ex);
                if (errorCallback != null)
                    errorCallback.onError(ex);
            }
        });
    }

    public <T> Future<T> queue(final Callable<T> task, final ResponseCallback<T> callback,
                                  final ResponseErrorCallback errorCallback) {
        return executor.submit(() -> {
            T ret;
            try {
                ret = task.call();
            } catch (Exception ex) {
                ex.printStackTrace();
                if (errorCallback != null)
                    errorCallback.onError(ex);
                throw ex;
            }
            if (callback != null)
                callback.onResponse(ret);
            return ret;
        });
    }

    public static <T> InstantFuture<T> run(final Callable<T> task, final ResponseCallback<T> callback,
                                           final ResponseErrorCallback errorCallback) {
        T ret;
        try {
            ret = task.call();
        } catch (Exception ex) {
            ex.printStackTrace();
            if (errorCallback != null)
                errorCallback.onError(ex);
            return new InstantFuture<T>(null, ex);
        }
        if (callback != null)
            callback.onResponse(ret);
        return new InstantFuture<>(ret);
    }

    public interface ExceptionRunnable {

        void run() throws Exception;

    }

}
