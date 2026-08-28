package io.qaiu.preview.convert;

import io.vertx.core.Future;
import io.vertx.core.Promise;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Supplier;

/**
 * gotenberg 里跑的是 LibreOffice 进程池，打太多只会集体变慢甚至 OOM。
 * 这里做非阻塞排队：超过 permits 的请求挂 Promise，等前面的释放。
 */
public class ConcurrencyGate {

    private final int permits;
    private final int maxQueue;
    private int running;
    private final Deque<Promise<Void>> waiters = new ArrayDeque<>();

    public ConcurrencyGate(int permits, int maxQueue) {
        this.permits = permits;
        this.maxQueue = maxQueue;
    }

    public <T> Future<T> submit(Supplier<Future<T>> task) {
        return acquire().compose(v -> {
            Future<T> f;
            try {
                f = task.get();
            } catch (Throwable t) {
                release();
                return Future.failedFuture(t);
            }
            return f.onComplete(ar -> release());
        });
    }

    private synchronized Future<Void> acquire() {
        if (running < permits) {
            running++;
            return Future.succeededFuture();
        }
        if (waiters.size() >= maxQueue)
            return Future.failedFuture(new OverloadedException());
        Promise<Void> p = Promise.promise();
        waiters.add(p);
        return p.future();
    }

    private void release() {
        Promise<Void> next;
        synchronized (this) {
            next = waiters.poll();
            if (next == null) { running--; return; }
        }
        next.complete();   // 名额直接转交，running 不变
    }

    public synchronized int queueDepth() { return waiters.size(); }
    public synchronized int inFlight() { return running; }

    public static class OverloadedException extends RuntimeException {
        public OverloadedException() { super("converter queue full"); }
    }
}
