package dev.horizonlab.bridge.remote;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * This JVM's end of the connection to Horizon: synchronous calls that nest both ways
 * (horizon-jvm-remote's peer.rs is the other end and explains why). The thread waiting for an
 * answer handles Horizon's calls and events meanwhile, so mod code running inside Horizon's
 * {@code tick} may call {@code blockState} back, and Horizon may call in again from there.
 *
 * <p>One connection is one conversation: reads and calls belong to the thread inside
 * {@link #serve} (the conversation thread). Any thread may send an event (a log line).
 */
public final class Peer {
    /** Answers Horizon's calls and takes its events. */
    public interface Handler {
        Object[] call(Peer peer, String method, Object[] args) throws Exception;

        default void event(Peer peer, String method, Object[] args) {}
    }

    /** Horizon's handler failed (its message), or the connection closed mid-call. */
    public static final class RemoteException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public RemoteException(String message) {
            super(message);
        }
    }

    private final DataInputStream in;
    private final OutputStream out;
    private final Object writeLock = new Object();
    private volatile Thread conversation;
    private Handler handler;
    private int nextId = 1;
    private boolean closed;

    public Peer(InputStream in, OutputStream out) {
        this.in = Wire.input(in);
        this.out = new BufferedOutputStream(out, 64 << 10);
    }

    private void send(byte[] frame, boolean flush) throws IOException {
        synchronized (writeLock) {
            out.write(frame);
            if (flush) out.flush();
        }
    }

    /** Sends the hello and returns Horizon's welcome (protocol, the runtime's arguments). */
    public Object[] hello(Object... values) throws IOException {
        send(Wire.hello(values), true);
        Wire.Frame f = Wire.read(in);
        if (f == null || f.kind != Wire.REPLY || f.id != 0) throw new IOException("Horizon didn't welcome this runtime");
        return f.values;
    }

    /**
     * Calls {@code method} in Horizon and waits for its answer. Only from the conversation
     * thread (inside {@link #serve}, or a handler it runs).
     */
    public Object[] call(String method, Object... args) {
        if (Thread.currentThread() != conversation) {
            throw new IllegalStateException("calls into Horizon go from the conversation thread, not " + Thread.currentThread().getName());
        }
        asking.lock();
        try {
            return ask(method, args);
        } finally {
            asking.unlock();
        }
    }

    /** One question at a time: the conversation's, or one on the side ({@link #aside}). */
    private final java.util.concurrent.locks.ReentrantLock asking = new java.util.concurrent.locks.ReentrantLock();
    /** Horizon's calls being handled here, one inside another: while there is one, Horizon waits and answers questions. */
    private volatile int handling;
    /** Counts Horizon's calls; the one that couldn't answer a question on the side isn't asked it again. */
    private volatile long calls;
    private volatile long refused = -1;

    /**
     * A question from another thread than the conversation's, asked while Horizon waits for an answer from here and the
     * conversation's thread isn't asking itself (it waits for a mod's own threads, say). Null when it can't be asked now,
     * or this call of Horizon's has no answer to it: the asker then does without.
     */
    public Object[] aside(String method, Object... args) {
        if (closed || handling == 0 || refused == calls) return null;
        try {
            // Not for long: what the conversation asks meanwhile may need the asker.
            if (!asking.tryLock(20, java.util.concurrent.TimeUnit.MILLISECONDS)) return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        try {
            return closed || handling == 0 ? null : ask(method, args);
        } catch (RemoteException e) {
            refused = calls;
            return null;
        } finally {
            asking.unlock();
        }
    }

    private static volatile long some = 1;

    /** Uses about as much stack as a question and its answer take. */
    private static long room(int deep, long a, long b, long c) {
        return deep == 0 ? a ^ b ^ c : room(deep - 1, b + deep, c, a) + (a & c);
    }

    private Object[] ask(String method, Object[] args) {
        if (closed) throw new RemoteException("Horizon closed the connection");
        // A mod gone round in circles runs out of stack somewhere: here, before the question, and not in the middle of
        // its answer, which would leave the rest of it for the next one.
        room(120, some, some, some);
        int id = nextId;
        nextId = nextId == Integer.MAX_VALUE ? 1 : nextId + 1;
        try {
            send(Wire.call(id, method, args), true);
            while (true) {
                Wire.Frame f = Wire.read(in);
                if (f == null || f.kind == Wire.BYE) {
                    closed = true;
                    throw new RemoteException("Horizon closed the connection");
                }
                if (f.kind == Wire.REPLY || f.kind == Wire.ERROR) {
                    if (f.id != id) throw new IOException("an answer to call " + f.id + " while waiting for " + id);
                    if (f.kind == Wire.ERROR) throw new RemoteException(f.text);
                    return f.values;
                }
                dispatch(f);
            }
        } catch (IOException e) {
            closed = true;
            throw new RemoteException("connection to Horizon: " + e);
        }
    }

    /**
     * Sends a one-way event; from any thread. From the conversation thread it goes out with
     * the next call or answer (they are always flushed); from any other thread at once.
     */
    public void event(String method, Object... args) {
        try {
            send(Wire.event(method, args), Thread.currentThread() != conversation);
        } catch (IOException e) {
            // Horizon is gone: the serve loop ends on its own.
        }
    }

    /** Whether this thread is the one Horizon's calls run on. */
    boolean here() {
        return Thread.currentThread() == conversation;
    }

    private void handled() {
        asking.lock();
        handling++;
        calls++;
        asking.unlock();
    }

    private void dispatch(Wire.Frame f) throws IOException {
        if (f.kind == Wire.CALL) {
            byte[] answer;
            handled();
            try {
                Object[] values = handler.call(this, f.text, f.values);
                answer = Wire.reply(f.id, values == null ? new Object[0] : values);
            } catch (Throwable t) {
                Throwable root = t;
                if (root instanceof java.lang.reflect.InvocationTargetException && root.getCause() != null) root = root.getCause();
                answer = Wire.error(f.id, String.valueOf(root));
            }
            // A question on the side is answered before the call it was asked in ends.
            asking.lock();
            try {
                handling--;
                send(answer, true);
            } finally {
                asking.unlock();
            }
        } else if (f.kind == Wire.EVENT) {
            handler.event(this, f.text, f.values);
        } else {
            throw new IOException("unexpected frame kind " + f.kind);
        }
    }

    /**
     * Runs {@code work} on a new thread of {@code group} (a loader that tells sides apart by
     * thread group: Forge's server work), which is the conversation's while it runs: its calls
     * into Horizon go as this thread's would, this thread waiting for it. From another thread
     * than the conversation's, the work runs there all the same, without the conversation.
     */
    public void lend(ThreadGroup group, String name, Runnable work) {
        Thread caller = Thread.currentThread();
        boolean ours = caller == conversation;
        Throwable[] failed = new Throwable[1];
        Thread worker = new Thread(group, () -> {
            try {
                work.run();
            } catch (Throwable t) {
                failed[0] = t;
            }
        }, name);
        if (ours) conversation = worker;
        try {
            worker.start();
            worker.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (ours) conversation = caller;
        }
        if (failed[0] instanceof RuntimeException r) throw r;
        if (failed[0] instanceof Error e) throw e;
    }

    /** Handles Horizon's calls and events on this thread until it says goodbye. */
    public void serve(Handler handler) throws IOException {
        this.handler = handler;
        conversation = Thread.currentThread();
        while (!closed) {
            Wire.Frame f = Wire.read(in);
            if (f == null || f.kind == Wire.BYE) {
                closed = true;
                break;
            }
            dispatch(f);
        }
    }

    public boolean closed() {
        return closed;
    }
}
