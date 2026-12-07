package com.lulabs.consolu.term;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;

/**
 * Lu Labs (Consolu): a bounded in-memory byte pipe (one writer side, one reader side, any threads). Unlike
 * java.io.PipedInputStream it doesn't depend on the writer thread staying alive. close() = EOF for the reader after
 * the buffered bytes; writes after close throw.
 */
public final class BytePipe {

    private final byte[] mBuf;
    private int mHead, mSize;
    private boolean mClosed;

    public BytePipe(int capacity) {
        mBuf = new byte[Math.max(16, capacity)];
    }

    public final InputStream in = new InputStream() {
        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            synchronized (BytePipe.this) {
                while (mSize == 0) {
                    if (mClosed) return -1;
                    try {
                        BytePipe.this.wait();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException();
                    }
                }
                int n = Math.min(len, mSize);
                for (int i = 0; i < n; i++) {
                    b[off + i] = mBuf[(mHead + i) % mBuf.length];
                }
                mHead = (mHead + n) % mBuf.length;
                mSize -= n;
                BytePipe.this.notifyAll();
                return n;
            }
        }

        @Override
        public int available() {
            synchronized (BytePipe.this) {
                return mSize;
            }
        }

        @Override
        public void close() {
            BytePipe.this.close();
        }
    };

    public final OutputStream out = new OutputStream() {
        @Override
        public void write(int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            synchronized (BytePipe.this) {
                while (len > 0) {
                    if (mClosed) throw new IOException("pipe closed");
                    while (mSize == mBuf.length) {
                        if (mClosed) throw new IOException("pipe closed");
                        try {
                            BytePipe.this.wait();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new InterruptedIOException();
                        }
                    }
                    int free = mBuf.length - mSize;
                    int n = Math.min(free, len);
                    for (int i = 0; i < n; i++) {
                        mBuf[(mHead + mSize + i) % mBuf.length] = b[off + i];
                    }
                    mSize += n;
                    off += n;
                    len -= n;
                    BytePipe.this.notifyAll();
                }
            }
        }

        @Override
        public void close() {
            BytePipe.this.close();
        }
    };

    public synchronized void close() {
        mClosed = true;
        notifyAll();
    }

    public synchronized boolean isClosed() {
        return mClosed;
    }
}
