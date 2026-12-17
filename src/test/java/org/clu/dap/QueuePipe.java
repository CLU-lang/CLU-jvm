package org.clu.dap;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * A pipe that any number of threads may write to. A {@code PipedInputStream} gives up once
 * the thread that wrote last has ended, but the debug server writes from its reader thread
 * and from the thread of the program, which ends first.
 */
final class QueuePipe {

    private static final byte[] END = new byte[0];

    private final BlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();

    final OutputStream out = new OutputStream() {
        @Override
        public void write(int b) {
            queue.add(new byte[] { (byte) b });
        }

        @Override
        public void write(byte[] b, int off, int len) {
            if (len > 0) {
                queue.add(Arrays.copyOfRange(b, off, off + len));
            }
        }

        @Override
        public void close() {
            queue.add(END);
        }
    };

    final InputStream in = new InputStream() {
        private byte[] current = new byte[0];
        private int pos;
        private boolean ended;

        private boolean fill() {
            while (!ended && pos >= current.length) {
                try {
                    current = queue.take();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                pos = 0;
                if (current == END) {
                    ended = true;
                }
            }
            return !ended;
        }

        @Override
        public int read() {
            return fill() ? current[pos++] & 0xFF : -1;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (len == 0) {
                return 0;
            }
            if (!fill()) {
                return -1;
            }
            int n = Math.min(len, current.length - pos);
            System.arraycopy(current, pos, b, off, n);
            pos += n;
            return n;
        }
    };
}
