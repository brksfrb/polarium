package com.arcticlauncher.polarium.log;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.AppenderRef;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.filter.Filterable;

/**
 * The Log4j side of the Async Logger. Works on Log4j 2.0-beta9 through 2.24+: the wrapper appender is a
 * {@link Proxy} of whatever {@code Appender} interface is loaded (so methods added in later versions need no
 * code here), and the only Log4j API used is what exists in all of them; the rest is reflection.
 *
 * <p>Ordering guarantee: every delegate write happens while holding {@code lock}, from one FIFO queue.
 * A synchronous event (ERROR, FATAL, any Throwable) takes the lock, writes every event queued before it
 * (on its own thread), then itself, and only then returns. The background thread takes the same lock per
 * event, so nothing can overtake anything, and when an error call returns, the error and all earlier
 * lines are in the appenders.
 *
 * <p>Never blocks the caller: INFO/WARN/DEBUG/TRACE only copy the event and offer it to the queue; if the queue is
 * full the line is dropped (and counted), never written on the caller thread. Only synchronous events (ERROR,
 * FATAL, Throwable) wait for the lock, i.e. for an appender that is busy right now.
 *
 * <p>Known limits: the one global lock is held across foreign appenders, so an appender that needs a monitor
 * which a logging thread holds while it logs could deadlock (the same hazard as any synchronous appender, but
 * here it spans all appenders). Appenders added to a logger after install stay synchronous, and a full
 * configuration reload replaces the wrapped appenders (synchronous again). Async events lose the
 * ignoreExceptions=false failover (exceptions are counted, not rethrown to a caller that has long returned).
 */
final class AsyncLogCore {
	static final String QUEUE_PROPERTY = "polarium.asyncLogger.queueSize";
	static final int DEFAULT_CAPACITY = 4096;
	/** Level.intLevel(): lower is more severe. The numbers differ by version (2.0-beta9: 1..6, later 100..600), so ask the Levels. */
	private static final int ERROR_INT = Level.ERROR.intLevel();
	private static final int MAX_NESTING = 8;

	/** LogEvent.toImmutable() exists from Log4j 2.8; older events are not reused, so they need no copy. */
	private static final Method TO_IMMUTABLE = findToImmutable();
	private static final Method IS_FILTERED = findIsFiltered();
	/** LogEvent.getThrownProxy() is missing on 2.0-beta9 (calling it directly would throw there). */
	private static final Method GET_THROWN_PROXY = findMethod(LogEvent.class, "getThrownProxy");

	private AsyncLogCore() {
	}

	static int configuredCapacity() {
		try {
			int n = Integer.getInteger(QUEUE_PROPERTY, DEFAULT_CAPACITY);
			return n >= 16 ? n : DEFAULT_CAPACITY;
		} catch (Throwable t) {
			return DEFAULT_CAPACITY;
		}
	}

	private static Method findToImmutable() {
		try {
			return LogEvent.class.getMethod("toImmutable");
		} catch (Throwable t) {
			return null;
		}
	}

	private static Method findMethod(Class<?> type, String name) {
		try {
			return type.getMethod(name);
		} catch (Throwable t) {
			return null;
		}
	}

	private static Method findIsFiltered() {
		try {
			return Filterable.class.getMethod("isFiltered", LogEvent.class);
		} catch (Throwable t) {
			return null;
		}
	}

	/** True if the object is one of our wrapper appenders. */
	static boolean isOurs(Object appender) {
		return appender != null && Proxy.isProxyClass(appender.getClass()) && Proxy.getInvocationHandler(appender) instanceof Wrapper;
	}

	/** True for Log4j's AsyncAppender, other async wrappers (any class named *Async*), and ours. */
	static boolean isAsyncAppender(Object appender) {
		return isOurs(appender) || nameHasAsync(appender);
	}

	private static boolean nameHasAsync(Object o) {
		if (o == null) {
			return false;
		}
		String name = o.getClass().getName();
		return name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT).contains("async");
	}

	/** Async loggers (LMAX Disruptor selector / AsyncLoggerContext) already take logging off the caller thread. */
	static boolean isAsyncContext(Object ctx) {
		if (nameHasAsync(ctx)) {
			return true;
		}
		for (String key : new String[] {"Log4jContextSelector", "log4j2.contextSelector", "log4j.contextSelector"}) {
			String v = System.getProperty(key);
			if (v != null && v.toLowerCase(Locale.ROOT).contains("async")) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Wraps the appenders of the root logger and of non-additive loggers with their own appenders.
	 *
	 * @return a handle to close (drain + restore), or null when nothing was (or should be) wrapped
	 */
	static Handle install(Object ctxObject, int capacity, boolean registerHook) {
		LoggerContext ctx;
		if (ctxObject == null) {
			Object active = LogManager.getContext(false);
			if (!(active instanceof LoggerContext)) {
				return null; // not Log4j core (e.g. a bridge): leave logging alone
			}
			ctx = (LoggerContext) active;
		} else if (ctxObject instanceof LoggerContext) {
			ctx = (LoggerContext) ctxObject;
		} else {
			return null;
		}
		if (isAsyncContext(ctx)) {
			return null;
		}
		Configuration config = ctx.getConfiguration();
		LoggerConfig root = config.getLoggerConfig(LogManager.ROOT_LOGGER_NAME);
		if (root == null || nameHasAsync(root) || hasAsyncAppender(root)) {
			return null; // async already in place (or ours: installing twice must not double wrap)
		}
		List<LoggerConfig> targets = new ArrayList<LoggerConfig>();
		targets.add(root);
		Map<String, LoggerConfig> loggers = config.getLoggers();
		if (loggers != null) {
			for (LoggerConfig lc : loggers.values()) {
				if (lc != root && !lc.isAdditive() && !nameHasAsync(lc) && !hasAsyncAppender(lc) && !lc.getAppenders().isEmpty()) {
					targets.add(lc);
				}
			}
		}
		if (root.getAppenders().isEmpty()) {
			targets.remove(root);
		}
		if (targets.isEmpty()) {
			return null;
		}
		Handle handle = new Handle(capacity);
		try {
			for (LoggerConfig lc : targets) {
				handle.wrap(lc);
			}
		} catch (Throwable t) {
			handle.close(); // restores what was swapped so far
			return null;
		}
		if (handle.swaps.isEmpty()) {
			handle.close();
			return null;
		}
		handle.start(registerHook);
		return handle;
	}

	private static boolean hasAsyncAppender(LoggerConfig lc) {
		for (Appender a : lc.getAppenders().values()) {
			if (isAsyncAppender(a)) {
				return true;
			}
		}
		return false;
	}

	/** Anything that must not be lost on a crash goes straight to the appenders: ERROR, FATAL, any Throwable. */
	static boolean isSynchronous(LogEvent event) {
		Level level = event.getLevel();
		return level == null || level.intLevel() <= ERROR_INT || event.getThrown() != null || hasThrownProxy(event);
	}

	private static boolean hasThrownProxy(LogEvent event) {
		if (GET_THROWN_PROXY == null) {
			return false;
		}
		try {
			return GET_THROWN_PROXY.invoke(event) != null;
		} catch (Throwable t) {
			return false;
		}
	}

	/** Copies what could change after the call returns (reused events, lazy message / thread / location). */
	static LogEvent snapshot(LogEvent event) throws Exception {
		LogEvent copy = event;
		if (TO_IMMUTABLE != null) {
			try {
				copy = (LogEvent) TO_IMMUTABLE.invoke(event);
			} catch (InvocationTargetException e) {
				throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
			}
		}
		copy.getThreadName();
		copy.getMessage().getFormattedMessage();
		if (copy.isIncludeLocation()) {
			copy.getSource();
		}
		return copy;
	}

	private static final class Entry {
		final Wrapper target;
		final LogEvent event;

		Entry(Wrapper target, LogEvent event) {
			this.target = target;
			this.event = event;
		}
	}

	private static final class Swap {
		final LoggerConfig config;
		final String name;
		final Appender original;
		final Appender wrapper;
		final Level level;
		final Filter filter;

		Swap(LoggerConfig config, String name, Appender original, Appender wrapper, Level level, Filter filter) {
			this.config = config;
			this.name = name;
			this.original = original;
			this.wrapper = wrapper;
			this.level = level;
			this.filter = filter;
		}
	}

	/** One installation: queue, writer thread, wrapped appenders. */
	static final class Handle implements AutoCloseable {
		private final ArrayBlockingQueue<Entry> queue;
		private final ReentrantLock lock = new ReentrantLock();
		private final Map<Object, Wrapper> wrappers = new IdentityHashMap<Object, Wrapper>();
		final List<Swap> swaps = new ArrayList<Swap>();
		private final AtomicLong dropped = new AtomicLong();
		private final AtomicLong failed = new AtomicLong();
		private volatile boolean running = true;
		private volatile boolean closed;
		private volatile boolean parked;
		private Thread writer;
		private Thread hook;
		/** How long close() and appender stop wait for a stuck writer / appender before giving up on the drain. */
		volatile long closeWaitNanos = TimeUnit.SECONDS.toNanos(2);
		// Guarded by lock: the appender being written right now and the nesting depth (re-entrancy).
		private Wrapper current;
		private int depth;

		Handle(int capacity) {
			this.queue = new ArrayBlockingQueue<Entry>(capacity);
		}

		void wrap(LoggerConfig lc) {
			List<AppenderRef> refs = lc.getAppenderRefs();
			for (Map.Entry<String, Appender> e : new ArrayList<Map.Entry<String, Appender>>(lc.getAppenders().entrySet())) {
				Appender original = e.getValue();
				Level level = null;
				Filter filter = null;
				if (refs != null) {
					for (AppenderRef ref : refs) {
						if (e.getKey().equals(ref.getRef())) {
							level = ref.getLevel();
							filter = ref.getFilter();
						}
					}
				}
				Wrapper w = wrappers.get(original);
				if (w == null) {
					w = new Wrapper(this, original);
					wrappers.put(original, w);
				}
				lc.removeAppender(e.getKey());
				lc.addAppender(w.proxy, level, filter);
				swaps.add(new Swap(lc, e.getKey(), original, w.proxy, level, filter));
			}
		}

		void start(boolean registerHook) {
			Thread t = new Thread(new Runnable() {
				@Override
				public void run() {
					writerLoop();
				}
			}, "Polarium-AsyncLogger");
			t.setDaemon(true);
			t.setPriority(Thread.MIN_PRIORITY);
			writer = t;
			t.start();
			if (registerHook) {
				Thread h = new Thread(new Runnable() {
					@Override
					public void run() {
						close();
					}
				}, "Polarium-AsyncLogger-Shutdown");
				try {
					Runtime.getRuntime().addShutdownHook(h);
					hook = h;
				} catch (IllegalStateException alreadyShuttingDown) {
					close();
				}
			}
		}

		// ---- the hot path ---------------------------------------------------------------------------------------

		void submit(Wrapper target, LogEvent event) throws Throwable {
			Thread w = writer;
			if (closed || w == null || !w.isAlive()) {
				writeSync(target, event); // not running: synchronous, but still ordered behind whatever is being drained
				return;
			}
			if (isSynchronous(event)) {
				writeSync(target, event);
				return;
			}
			LogEvent copy;
			try {
				copy = snapshot(event);
			} catch (Throwable t) {
				writeSync(target, event); // cannot copy safely: write it now rather than risk a changed event
				return;
			}
			Entry entry = new Entry(target, copy);
			if (queue.offer(entry)) {
				if (parked) {
					LockSupport.unpark(w);
				}
				return;
			}
			queueFull(entry);
		}

		/** Queue full under log spam: never wait for room and never write on the caller thread. The line is dropped and counted. */
		private void queueFull(Entry entry) {
			dropped.incrementAndGet();
			if (parked) {
				LockSupport.unpark(writer);
			}
		}

		/** Earlier queued events first, then this one, all before returning. */
		private void writeSync(Wrapper target, LogEvent event) throws Throwable {
			if (lock.isHeldByCurrentThread()) {
				nested(target, event);
				return;
			}
			lock.lock();
			try {
				drainLocked();
				deliverLocked(target, event);
			} finally {
				lock.unlock();
			}
		}

		/** Logging from inside an appender (we hold the lock): like Log4j, drop recursion into the same appender. */
		private void nested(Wrapper target, LogEvent event) throws Throwable {
			if (target == current || depth >= MAX_NESTING) {
				dropped.incrementAndGet();
				return;
			}
			deliverLocked(target, event);
		}

		private void deliverLocked(Wrapper target, LogEvent event) throws Throwable {
			Wrapper previous = current;
			current = target;
			depth++;
			try {
				target.deliver(event);
			} finally {
				depth--;
				current = previous;
			}
		}

		/** Caller holds the lock. Writes everything queued, in order; one bad appender never loses the rest. */
		private void drainLocked() {
			Entry e;
			while ((e = queue.poll()) != null) {
				try {
					deliverLocked(e.target, e.event);
				} catch (Throwable t) {
					failed.incrementAndGet();
				}
			}
		}

		/** Writes everything queued so far. For appender stop and shutdown; gives up if an appender is stuck. */
		boolean flush() {
			try {
				if (!lock.tryLock(closeWaitNanos, TimeUnit.NANOSECONDS)) {
					return false; // an appender is stuck: never hang the JVM exit / config stop on it
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
			try {
				drainLocked();
			} finally {
				lock.unlock();
			}
			return true;
		}

		/** The number of threads waiting for the lock (a synchronous event behind a busy appender). */
		boolean hasWaitingWriters() {
			return lock.hasQueuedThreads();
		}

		private void writerLoop() {
			while (running) {
				boolean did = false;
				for (;;) {
					lock.lock();
					try {
						Entry e = queue.poll();
						if (e == null) {
							break;
						}
						did = true;
						try {
							deliverLocked(e.target, e.event);
						} catch (Throwable t) {
							failed.incrementAndGet();
						}
					} finally {
						lock.unlock();
					}
					// An appender may leave the interrupt flag set; it would make every parkNanos return at once.
					Thread.interrupted();
				}
				if (!did) {
					parked = true;
					if (queue.isEmpty() && running) {
						LockSupport.parkNanos(this, 100000000L); // woken early by the next event
					}
					parked = false;
					Thread.interrupted(); // a stray interrupt only ends one park; clear it so the next one waits again
				}
			}
		}

		// ---- lifecycle ------------------------------------------------------------------------------------------

		long dropped() {
			return dropped.get();
		}

		long failed() {
			return failed.get();
		}

		int queued() {
			return queue.size();
		}

		boolean isClosed() {
			return closed;
		}

		/** Drains everything to the real appenders, stops the thread, puts the original appenders back. Idempotent. */
		@Override
		public void close() {
			synchronized (this) {
				if (closed) {
					return;
				}
				closed = true;
			}
			running = false;
			Thread w = writer;
			if (w != null && w != Thread.currentThread()) {
				LockSupport.unpark(w);
				try {
					TimeUnit.NANOSECONDS.timedJoin(w, closeWaitNanos);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			flush();
			for (Swap s : swaps) {
				try {
					Appender now = s.config.getAppenders().get(s.name);
					if (now == s.wrapper) { // not replaced by a reconfiguration meanwhile
						s.config.removeAppender(s.name);
						s.config.addAppender(s.original, s.level, s.filter);
					}
				} catch (Throwable ignored) {
					// the wrapper keeps working synchronously (closed) if it could not be taken out
				}
			}
			Thread h = hook;
			if (h != null && h != Thread.currentThread()) {
				try {
					Runtime.getRuntime().removeShutdownHook(h);
				} catch (Throwable ignored) {
					// already shutting down
				}
			}
			if (dropped.get() > 0) {
				System.err.println("[Polarium] Async Logger dropped " + dropped.get() + " low-priority log lines under extreme load.");
			}
		}
	}

	/** The appender put in the logger config in place of the original: sends events to the queue or straight through. */
	static final class Wrapper implements InvocationHandler {
		final Handle handle;
		final Appender delegate;
		final Appender proxy;

		Wrapper(Handle handle, Appender delegate) {
			this.handle = handle;
			this.delegate = delegate;
			this.proxy = (Appender) Proxy.newProxyInstance(Appender.class.getClassLoader(), new Class<?>[] {Appender.class}, this);
		}

		/** The real append, as Log4j would have called it. */
		void deliver(LogEvent event) {
			delegate.append(event);
		}

		/** Appender-level filters normally run in Log4j's AppenderControl, which only knows Filterable appenders. */
		private boolean filtered(LogEvent event) {
			if (IS_FILTERED != null && delegate instanceof Filterable) {
				try {
					return Boolean.TRUE.equals(IS_FILTERED.invoke(delegate, event));
				} catch (Throwable t) {
					return false;
				}
			}
			return false;
		}

		@Override
		public Object invoke(Object p, Method method, Object[] args) throws Throwable {
			String name = method.getName();
			int argc = args == null ? 0 : args.length;
			if (argc == 1 && name.equals("append") && args[0] instanceof LogEvent) {
				LogEvent event = (LogEvent) args[0];
				if (!filtered(event)) {
					handle.submit(this, event);
				}
				return null;
			}
			if (argc == 0 && (name.equals("start") || name.equals("initialize"))) {
				return null; // the delegate is owned and started by the configuration
			}
			if (name.equals("stop")) {
				handle.flush(); // events written before the appenders go away; the delegate is stopped by the config
				return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
			}
			if (method.getDeclaringClass() == Object.class) {
				if (name.equals("equals")) {
					return p == args[0];
				}
				if (name.equals("hashCode")) {
					return System.identityHashCode(p);
				}
				return "Polarium AsyncLogger[" + delegate.getName() + " -> " + delegate + "]";
			}
			try {
				return method.invoke(delegate, args);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		}
	}
}
