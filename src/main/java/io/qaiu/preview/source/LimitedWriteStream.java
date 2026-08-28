package io.qaiu.preview.source;

import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.streams.WriteStream;

/**
 * 包装底层 WriteStream 并累计字节数，超过 limit 立即失败。
 * 只信 Content-Length 是不够的 —— 对方可以不给，或者给假的。
 */
public class LimitedWriteStream implements WriteStream<Buffer> {

    private final WriteStream<Buffer> delegate;
    private final long limit;
    private long written;
    private Handler<Throwable> exceptionHandler;

    public LimitedWriteStream(WriteStream<Buffer> delegate, long limit) {
        this.delegate = delegate;
        this.limit = limit;
    }

    public long written() { return written; }

    @Override
    public Future<Void> write(Buffer data) {
        written += data.length();
        if (written > limit) {
            TooLargeException e = new TooLargeException(limit);
            if (exceptionHandler != null) exceptionHandler.handle(e);
            return Future.failedFuture(e);
        }
        return delegate.write(data);
    }

    @Override
    public void write(Buffer data, Handler<io.vertx.core.AsyncResult<Void>> handler) {
        write(data).onComplete(handler);
    }

    @Override
    public Future<Void> end() { return delegate.end(); }

    @Override
    public void end(Handler<io.vertx.core.AsyncResult<Void>> handler) { delegate.end().onComplete(handler); }

    @Override
    public WriteStream<Buffer> exceptionHandler(Handler<Throwable> handler) {
        this.exceptionHandler = handler;
        delegate.exceptionHandler(handler);
        return this;
    }

    @Override
    public WriteStream<Buffer> setWriteQueueMaxSize(int maxSize) {
        delegate.setWriteQueueMaxSize(maxSize);
        return this;
    }

    @Override
    public boolean writeQueueFull() { return delegate.writeQueueFull(); }

    @Override
    public WriteStream<Buffer> drainHandler(Handler<Void> handler) {
        delegate.drainHandler(handler);
        return this;
    }

    public static class TooLargeException extends RuntimeException {
        public TooLargeException(long limit) { super("source exceeds " + limit + " bytes"); }
    }
}
