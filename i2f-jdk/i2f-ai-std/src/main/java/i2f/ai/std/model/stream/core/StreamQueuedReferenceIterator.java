package i2f.ai.std.model.stream.core;

import i2f.reference.Reference;

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * @author Ice2Faith
 * @date 2026/12/15 16:57
 * @desc
 */
public class StreamQueuedReferenceIterator<T> implements Iterator<T> {
    protected LinkedBlockingDeque<Reference<T>> deque = new LinkedBlockingDeque<>();
    protected AtomicBoolean finished = new AtomicBoolean(false);
    protected Reference<T> curr;
    protected volatile Throwable error;

    public void enqueue(Reference<T> chunk) {
        deque.offer(chunk);
        if (chunk.isFinish()) {
            finished.set(true);
        }
    }

    /**
     * 主动标记流结束，保证消费端一定能够退出
     */
    public void finish() {
        if (finished.compareAndSet(false, true)) {
            deque.offer(Reference.finish());
        }
    }

    /**
     * 记录生产端异常，消费端取完已入队数据后会抛出该异常
     */
    public void error(Throwable error) {
        this.error = error;
    }

    protected void checkError() {
        Throwable e = error;
        if (e != null) {
            throw new IllegalStateException("stream failed: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean hasNext() {
        if (curr != null) {
            return true;
        }
        while (true) {
            try {
                Reference<T> next = deque.poll(100, TimeUnit.MILLISECONDS);
                if (next != null) {
                    if (next.isFinish()) {
                        checkError();
                        return false;
                    }
                    curr = next;
                    return true;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e.getMessage(), e);
            }
            if (finished.get() && deque.isEmpty()) {
                checkError();
                return false;
            }
        }
    }

    @Override
    public T next() {
        if (curr == null && !hasNext()) {
            throw new NoSuchElementException();
        }
        if (curr == null) {
            throw new NoSuchElementException();
        }
        T ret = curr.get();
        curr = null;
        return ret;
    }


}