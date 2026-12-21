package com.arcticlauncher.polarium.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.AppenderRef;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.NullConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Async Logger against a real Log4j core context (the Log4j on the test classpath; see the log4jCompat tasks for others). */
class BackgroundLogTest {
	private LoggerContext ctx;
	private LoggerConfig root;
	private Recorder recorder;
	private AsyncLogCore.Handle handle;
	private Logger log;

	/** Records "LEVEL:message@thread" in arrival order; can be slowed down or made to run code per event. */
	static class Recorder extends AbstractAppender {
		final List<String> lines = Collections.synchronizedList(new ArrayList<String>());
		volatile CountDownLatch gate;
		/** Counted down when an append reaches the gate, i.e. the thread is now stuck inside the appender. */
		final CountDownLatch entered = new CountDownLatch(1);
		volatile Runnable onAppend;
		volatile LogEvent last;

		@SuppressWarnings("deprecation")
		Recorder(String name) {
			super(name, null, null);
		}

		@Override
		public void append(LogEvent event) {
			CountDownLatch g = gate;
			if (g != null) {
				entered.countDown();
				try {
					g.await(10, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			last = event;
			lines.add(event.getLevel() + ":" + event.getMessage().getFormattedMessage() + "@" + Thread.currentThread().getName());
			Runnable r = onAppend;
			if (r != null) {
				r.run();
			}
		}

		List<String> messages() {
			List<String> out = new ArrayList<String>();
			synchronized (lines) {
				for (String l : lines) {
					out.add(l.substring(0, l.indexOf('@')));
				}
			}
			return out;
		}
	}

	/** AppenderRef.createAppenderRef takes a Level on newer Log4j and a String on 2.0-beta9. */
	private static AppenderRef appenderRef(String name, Level level) {
		try {
			try {
				return (AppenderRef) AppenderRef.class.getMethod("createAppenderRef", String.class, Level.class, org.apache.logging.log4j.core.Filter.class)
						.invoke(null, name, level, null);
			} catch (NoSuchMethodException e) {
				return (AppenderRef) AppenderRef.class.getMethod("createAppenderRef", String.class, String.class, org.apache.logging.log4j.core.Filter.class)
						.invoke(null, name, level.name(), null);
			}
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	/** Configuration.addLogger is missing on 2.0-beta9 (there the live getLoggers() map takes it); it is read-only on later ones. */
	@SuppressWarnings("unchecked")
	private void addLogger(String name, LoggerConfig lc) throws Exception {
		try {
			ctx.getConfiguration().getClass().getMethod("addLogger", String.class, LoggerConfig.class).invoke(ctx.getConfiguration(), name, lc);
		} catch (NoSuchMethodException e) {
			ctx.getConfiguration().getLoggers().put(name, lc);
		}
	}

	@BeforeEach
	void setUp() {
		System.clearProperty(AsyncLogger.PROPERTY);
		System.clearProperty("Log4jContextSelector");
		ctx = new LoggerContext("polarium-test-" + System.nanoTime());
		ctx.start(new NullConfiguration());
		root = ctx.getConfiguration().getLoggerConfig("");
		root.setLevel(Level.ALL);
		for (String name : new ArrayList<String>(root.getAppenders().keySet())) {
			root.removeAppender(name); // the default console
		}
		recorder = new Recorder("Recorder");
		recorder.start();
		root.addAppender(recorder, null, null);
		ctx.updateLoggers();
		log = ctx.getLogger("polarium.test");
	}

	@AfterEach
	void tearDown() {
		if (handle != null) {
			handle.close();
		}
		AsyncLogger.shutdown();
		System.clearProperty(AsyncLogger.PROPERTY);
		ctx.stop();
	}

	private AsyncLogCore.Handle install(int capacity) {
		handle = AsyncLogCore.install(ctx, capacity, false);
		assertNotNull(handle);
		return handle;
	}

	private static void await(Recorder r, int count) throws InterruptedException {
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (r.lines.size() < count && System.nanoTime() < end) {
			Thread.sleep(2);
		}
		assertEquals(count, r.lines.size());
	}

	@Test
	void infoAndWarnAreDeliveredOnTheBackgroundThread() throws Exception {
		install(1024);
		assertFalse(root.getAppenders().get("Recorder") == recorder, "the root appender is wrapped");
		log.info("one");
		log.warn("two");
		await(recorder, 2);
		assertEquals(List.of("INFO:one", "WARN:two"), recorder.messages());
		for (String line : recorder.lines) {
			assertTrue(line.endsWith("@Polarium-AsyncLogger"), line);
		}
	}

	@Test
	void backgroundThreadIsADaemonWithLowPriorityAndAName() throws Exception {
		install(64);
		Thread found = null;
		for (Thread t : Thread.getAllStackTraces().keySet()) {
			if (t.getName().equals("Polarium-AsyncLogger")) {
				found = t;
			}
		}
		assertNotNull(found);
		assertTrue(found.isDaemon());
		assertEquals(Thread.MIN_PRIORITY, found.getPriority());
	}

	@Test
	void errorFatalAndThrowablesAreWrittenBeforeTheCallReturnsAfterEarlierLines() {
		install(1024);
		// Hold the writer so INFO lines are certainly still queued when the sync event arrives.
		CountDownLatch gate = new CountDownLatch(1);
		recorder.gate = gate;
		log.info("a");
		log.info("b");
		recorder.gate = null;
		gate.countDown();
		log.error("c-error");
		assertEquals(List.of("INFO:a", "INFO:b", "ERROR:c-error"), recorder.messages());

		log.info("d");
		log.fatal("e-fatal");
		assertEquals(List.of("INFO:a", "INFO:b", "ERROR:c-error", "INFO:d", "FATAL:e-fatal"), recorder.messages());

		log.info("f");
		log.warn("g-with-trace", new IllegalStateException("boom"));
		assertEquals(7, recorder.lines.size());
		assertEquals("INFO:f", recorder.messages().get(5));
		assertEquals("WARN:g-with-trace", recorder.messages().get(6));
		// ...and on the calling thread, not the writer.
		assertTrue(recorder.lines.get(6).endsWith("@" + Thread.currentThread().getName()));
		assertTrue(recorder.lines.get(4).endsWith("@" + Thread.currentThread().getName()));
	}

	@Test
	void queuedInfoLinesAreFlushedByALaterErrorEvenWhileTheWriterIsBusy() throws Exception {
		install(1024);
		CountDownLatch gate = new CountDownLatch(1);
		recorder.gate = gate;
		for (int i = 0; i < 50; i++) {
			log.info("line " + i);
		}
		// Writer is stuck inside the first append; release it just after the error call starts waiting on the lock.
		Thread releaser = new Thread(() -> {
			// Release the writer only once the ERROR call is really queued on the lock behind it.
			while (!handle.hasWaitingWriters()) {
				Thread.onSpinWait();
			}
			gate.countDown();
		});
		releaser.start();
		log.error("boom");
		List<String> got = recorder.messages();
		assertEquals(51, got.size());
		for (int i = 0; i < 50; i++) {
			assertEquals("INFO:line " + i, got.get(i));
		}
		assertEquals("ERROR:boom", got.get(50));
		releaser.join();
	}

	@Test
	void closeDrainsEverythingAndRestoresTheOriginalAppenders() throws Exception {
		install(8192);
		CountDownLatch gate = new CountDownLatch(1);
		recorder.gate = gate;
		for (int i = 0; i < 1000; i++) {
			log.info("m" + i);
		}
		gate.countDown();
		handle.close();
		assertEquals(1000, recorder.lines.size());
		assertEquals("INFO:m0", recorder.messages().get(0));
		assertEquals("INFO:m999", recorder.messages().get(999));
		assertSame(recorder, root.getAppenders().get("Recorder"));
		assertFalse(AsyncLogCore.isOurs(root.getAppenders().get("Recorder")));
		log.info("after");
		assertEquals(1001, recorder.lines.size(), "plain synchronous logging again");
		handle.close(); // idempotent
	}

	@Test
	void shutdownThroughTheFacadeFlushesAndUnwraps() {
		assertTrue(AsyncLogger.installOn(ctx));
		assertTrue(AsyncLogger.isInstalled());
		for (int i = 0; i < 200; i++) {
			log.info("x" + i);
		}
		AsyncLogger.shutdown();
		assertFalse(AsyncLogger.isInstalled());
		assertEquals(200, recorder.lines.size());
		assertSame(recorder, root.getAppenders().get("Recorder"));
	}

	@Test
	void installingTwiceDoesNotDoubleWrap() throws Exception {
		install(256);
		Appender wrapped = root.getAppenders().get("Recorder");
		assertTrue(AsyncLogCore.isOurs(wrapped));
		assertNull(AsyncLogCore.install(ctx, 256, false));
		assertSame(wrapped, root.getAppenders().get("Recorder"));
		log.info("once");
		handle.close(); // drains: nothing may have been written twice
		assertEquals(1, recorder.lines.size());
	}

	@Test
	void facadeInstallIsIdempotent() {
		assertTrue(AsyncLogger.installOn(ctx));
		assertFalse(AsyncLogger.installOn(ctx));
		Appender a = root.getAppenders().get("Recorder");
		assertFalse(AsyncLogger.installOn(ctx));
		assertSame(a, root.getAppenders().get("Recorder"));
	}

	@Test
	void propertyOffLeavesAppendersUntouched() {
		System.setProperty(AsyncLogger.PROPERTY, "false");
		assertFalse(AsyncLogger.isEnabled());
		assertFalse(AsyncLogger.install());
		assertFalse(AsyncLogger.isInstalled());
		assertSame(recorder, root.getAppenders().get("Recorder"));
		log.info("direct");
		assertEquals(List.of("INFO:direct"), recorder.messages());
		assertTrue(recorder.lines.get(0).endsWith("@" + Thread.currentThread().getName()));
	}

	@Test
	void propertyDefaultsToOn() {
		assertTrue(AsyncLogger.isEnabled());
		System.setProperty(AsyncLogger.PROPERTY, "true");
		assertTrue(AsyncLogger.isEnabled());
	}

	/** Stand-in for Log4j's AsyncAppender and for other mods' wrappers: any class named *Async*. */
	static class FakeAsyncAppender extends AbstractAppender {
		@SuppressWarnings("deprecation")
		FakeAsyncAppender() {
			super("Queue", null, null);
		}

		@Override
		public void append(LogEvent event) {
		}
	}

	@Test
	void existingAsyncAppenderOnRootPreventsWrapping() {
		FakeAsyncAppender async = new FakeAsyncAppender();
		async.start();
		root.addAppender(async, null, null);
		assertNull(AsyncLogCore.install(ctx, 128, false));
		assertSame(recorder, root.getAppenders().get("Recorder"));
		assertSame(async, root.getAppenders().get("Queue"));
	}

	@Test
	void asyncContextSelectorPreventsWrapping() {
		System.setProperty("Log4jContextSelector", "org.apache.logging.log4j.core.async.AsyncLoggerContextSelector");
		try {
			assertNull(AsyncLogCore.install(ctx, 128, false));
			assertSame(recorder, root.getAppenders().get("Recorder"));
		} finally {
			System.clearProperty("Log4jContextSelector");
		}
	}

	@Test
	void asyncLoggerConfigPreventsWrapping() {
		assertTrue(AsyncLogCore.isAsyncAppender(new FakeAsyncAppender()));
		assertFalse(AsyncLogCore.isAsyncAppender(recorder));
		assertFalse(AsyncLogCore.isAsyncAppender(null));
	}

	@Test
	void nonRootLoggersWithOwnAppendersAndNoAdditivityAreWrapped() throws Exception {
		Recorder own = new Recorder("Own");
		own.start();
		LoggerConfig lc = new LoggerConfig("polarium.own", Level.ALL, false);
		lc.addAppender(own, null, null);
		addLogger("polarium.own", lc);
		ctx.updateLoggers();
		// Additive loggers (no appenders of their own that matter) stay untouched.
		install(256);
		assertTrue(AsyncLogCore.isOurs(lc.getAppenders().get("Own")));
		ctx.getLogger("polarium.own").info("private");
		await(own, 1);
		assertEquals(0, recorder.lines.size(), "non-additive: not forwarded to root");
		ctx.getLogger("polarium.own").error("private-error");
		assertEquals(List.of("INFO:private", "ERROR:private-error"), own.messages());
		handle.close();
		assertSame(own, lc.getAppenders().get("Own"));
	}

	@Test
	void everyAppenderOnTheRootStillGetsEveryEvent() throws Exception {
		Recorder second = new Recorder("Second"); // like a late-added warning collector
		second.start();
		root.addAppender(second, null, null);
		install(256);
		log.info("i");
		log.error("e");
		log.warn("w");
		await(recorder, 3);
		await(second, 3);
		assertEquals(List.of("INFO:i", "ERROR:e", "WARN:w"), recorder.messages());
		assertEquals(List.of("INFO:i", "ERROR:e", "WARN:w"), second.messages());
	}

	@Test
	void appendersAddedLaterDirectlyToTheRootStillReceiveEvents() throws Exception {
		install(256);
		Recorder late = new Recorder("Late");
		late.start();
		root.addAppender(late, null, null);
		log.info("hello");
		log.error("bad");
		await(late, 2);
		await(recorder, 2);
	}

	@Test
	void appenderLevelRefsAreKeptAcrossWrapAndRestore() throws Exception {
		root.removeAppender("Recorder");
		root.addAppender(recorder, Level.WARN, null);
		root.getAppenderRefs().add(appenderRef("Recorder", Level.WARN)); // as a parsed config has
		install(256);
		log.info("hidden");
		log.warn("shown");
		await(recorder, 1);
		assertEquals(List.of("WARN:shown"), recorder.messages());
		handle.close();
		log.info("hidden2");
		log.warn("shown2");
		assertEquals(List.of("WARN:shown", "WARN:shown2"), recorder.messages());
	}

	/** Runs the body on its own thread; the caller waits for it to finish with the appender still stuck. */
	private static void assertFinishesWhileStuck(Runnable body) throws Exception {
		CountDownLatch done = new CountDownLatch(1);
		Thread t = new Thread(() -> {
			body.run();
			done.countDown();
		}, "producer");
		t.setDaemon(true);
		t.start();
		// Not a speed assertion: the appender is gated shut, so this only completes if the caller never waits for it.
		assertTrue(done.await(60, TimeUnit.SECONDS), "caller blocked behind a stuck appender");
		t.join();
	}

	@Test
	void queueFullNeverBlocksAndNeverDropsErrors() throws Exception {
		install(16);
		CountDownLatch gate = new CountDownLatch(1);
		recorder.gate = gate; // the writer is stuck in the first append; the queue fills
		log.info("first");
		assertTrue(recorder.entered.await(10, TimeUnit.SECONDS));
		assertFinishesWhileStuck(() -> {
			for (int i = 0; i < 5000; i++) {
				log.debug("spam " + i);
				log.trace("spam " + i);
				log.info("spam " + i);
			}
		});
		assertTrue(handle.dropped() > 0);
		// An ERROR waits for the lock like any sync write, so let the appender go first.
		gate.countDown();
		log.error("still-here");
		assertEquals("ERROR:still-here", recorder.messages().get(recorder.lines.size() - 1));
		handle.close();
	}

	@Test
	void fullQueueDropsInsteadOfWritingOnTheCallerThreadWhicheverThreadWinsTheLock() throws Exception {
		install(16);
		CountDownLatch gate = new CountDownLatch(1);
		recorder.gate = gate;
		// Deliberately no wait for the writer: whether it or the caller reaches the lock first must not matter.
		assertFinishesWhileStuck(() -> {
			for (int i = 0; i < 100; i++) {
				log.info("fill " + i);
			}
		});
		gate.countDown();
		handle.close();
		assertTrue(recorder.lines.size() >= 16, "delivered " + recorder.lines.size());
		assertEquals(100, recorder.lines.size() + handle.dropped(), "every line is either written or counted as dropped");
		assertTrue(recorder.lines.stream().noneMatch(l -> l.endsWith("@producer")), "the caller never wrote a queued line itself");
	}

	@Test
	void closeGivesUpOnAStuckAppenderInsteadOfHanging() throws Exception {
		install(64);
		handle.closeWaitNanos = TimeUnit.MILLISECONDS.toNanos(50);
		CountDownLatch gate = new CountDownLatch(1);
		recorder.gate = gate;
		log.info("stuck");
		assertTrue(recorder.entered.await(10, TimeUnit.SECONDS));
		log.info("queued");
		handle.close(); // writer holds the lock inside the gated append: close must return anyway
		assertTrue(handle.isClosed());
		assertSame(recorder, root.getAppenders().get("Recorder"));
		gate.countDown();
	}

	@Test
	void aLeftOverInterruptFlagDoesNotMakeTheWriterSpin() throws Exception {
		install(64);
		recorder.onAppend = () -> {
			if (Thread.currentThread().getName().equals("Polarium-AsyncLogger")) {
				Thread.currentThread().interrupt(); // a misbehaving appender
			}
		};
		log.info("one");
		await(recorder, 1);
		recorder.onAppend = null;
		Thread writer = null;
		for (Thread t : Thread.getAllStackTraces().keySet()) {
			if (t.getName().equals("Polarium-AsyncLogger") && t.isAlive()) {
				writer = t;
			}
		}
		assertNotNull(writer);
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (writer.isInterrupted() && System.nanoTime() < end) {
			Thread.sleep(2);
		}
		assertFalse(writer.isInterrupted(), "the writer clears a stray interrupt");
		log.info("two");
		await(recorder, 2);
	}

	@Test
	void linesLoggedThroughAStaleWrapperAfterCloseAreStillWrittenInOrder() throws Exception {
		install(64);
		Appender stale = root.getAppenders().get("Recorder");
		assertTrue(AsyncLogCore.isOurs(stale));
		log.info("seed");
		await(recorder, 1);
		handle.close();
		stale.append(recorder.last);
		assertEquals(List.of("INFO:seed", "INFO:seed"), recorder.messages());
	}

	@Test
	void loggingFromInsideAnAppenderDoesNotDeadlock() throws Exception {
		install(256);
		Logger inner = ctx.getLogger("polarium.inner");
		Recorder other = new Recorder("Other");
		other.start();
		recorder.onAppend = new Runnable() {
			int n;

			@Override
			public void run() {
				if (n++ < 20) { // would recurse forever if unguarded
					inner.info("nested " + n);
					inner.error("nested-error " + n);
				}
			}
		};
		assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
			log.info("outer");
			log.error("outer-error");
			handle.close();
		});
		assertTrue(recorder.messages().contains("INFO:outer"));
		assertTrue(recorder.messages().contains("ERROR:outer-error"));
		assertTrue(recorder.lines.size() < 500, "recursion is bounded: " + recorder.lines.size());
	}

	@Test
	void eventsAreCopiedBeforeQueueing() throws Exception {
		install(256);
		CountDownLatch gate = new CountDownLatch(1);
		recorder.gate = gate;
		StringBuilder mutable = new StringBuilder("before");
		Object arg = new Object() {
			@Override
			public String toString() {
				return mutable.toString();
			}
		};
		log.info("value={}", new Object[] {arg}); // the varargs overload exists on every version
		mutable.setLength(0);
		mutable.append("after");
		gate.countDown();
		await(recorder, 1);
		assertEquals("INFO:value=before", recorder.messages().get(0));
	}

	@Test
	void concurrentProducersKeepPerThreadOrderAndLoseNothing() throws Exception {
		install(1 << 16);
		int threads = 8;
		int per = 2000;
		Thread[] ts = new Thread[threads];
		for (int t = 0; t < threads; t++) {
			final int id = t;
			ts[t] = new Thread(() -> {
				for (int i = 0; i < per; i++) {
					if (i % 500 == 499) {
						log.error("t" + id + ":" + i);
					} else {
						log.info("t" + id + ":" + i);
					}
				}
			});
			ts[t].start();
		}
		for (Thread t : ts) {
			t.join();
		}
		handle.close();
		assertEquals(threads * per, recorder.lines.size());
		int[] last = new int[threads];
		java.util.Arrays.fill(last, -1);
		for (String m : recorder.messages()) {
			String body = m.substring(m.indexOf(':') + 1);
			int id = Integer.parseInt(body.substring(1, body.indexOf(':')));
			int n = Integer.parseInt(body.substring(body.indexOf(':') + 1));
			assertTrue(n > last[id], "per-thread order: " + m);
			last[id] = n;
		}
	}

	@Test
	void failingAppenderDoesNotKillTheWriter() throws Exception {
		install(256);
		recorder.onAppend = new Runnable() {
			int n;

			@Override
			public void run() {
				if (n++ == 0) {
					throw new IllegalStateException("appender failure");
				}
			}
		};
		log.info("first");
		log.info("second");
		await(recorder, 2);
		assertEquals(1, handle.failed());
	}

	@Test
	void failSafeWithoutLog4jCore() throws Exception {
		URL classes = AsyncLogger.class.getProtectionDomain().getCodeSource().getLocation();
		// Platform parent: JDK only, so Log4j classes cannot be found, like a setup without Log4j core.
		try (URLClassLoader loader = new URLClassLoader(new URL[] {classes}, ClassLoader.getPlatformClassLoader())) {
			Class<?> facade = Class.forName("com.arcticlauncher.polarium.log.AsyncLogger", true, loader);
			Method install = facade.getMethod("install");
			Method installOn = facade.getMethod("installOn", Object.class);
			Method shutdown = facade.getMethod("shutdown");
			System.setProperty(AsyncLogger.PROPERTY, "true");
			assertEquals(Boolean.FALSE, install.invoke(null));
			assertEquals(Boolean.FALSE, installOn.invoke(null, new Object()));
			assertEquals(Boolean.FALSE, facade.getMethod("isInstalled").invoke(null));
			shutdown.invoke(null);
			assertTrue(new File(classes.toURI()).exists());
		}
	}

	@Test
	void unexpectedContextObjectIsIgnored() {
		assertNull(AsyncLogCore.install(new Object(), 64, false));
		assertFalse(AsyncLogger.installOn("not a logger context"));
	}

	@Test
	void wrapperKeepsTheOriginalNameLayoutAndStartedState() {
		install(64);
		Appender w = root.getAppenders().get("Recorder");
		assertEquals("Recorder", w.getName());
		assertTrue(w.isStarted());
		assertEquals(recorder.getLayout(), w.getLayout());
		assertEquals(recorder.ignoreExceptions(), w.ignoreExceptions());
		assertTrue(w.toString().contains("Recorder"));
		w.stop(); // flushes, must not stop the real appender (the configuration owns that)
		assertTrue(recorder.isStarted());
	}

	@Test
	void nothingIsInstalledWhenThereAreNoAppenders() {
		root.removeAppender("Recorder");
		assertNull(AsyncLogCore.install(ctx, 64, false));
	}

	@Test
	void shutdownHookDrainsOnJvmExit() throws Exception {
		AsyncLogCore.Handle h = AsyncLogCore.install(ctx, 1024, true);
		assertNotNull(h);
		handle = h;
		CountDownLatch gate = new CountDownLatch(1);
		recorder.gate = gate;
		for (int i = 0; i < 20; i++) {
			log.info("late " + i);
		}
		gate.countDown();
		h.close(); // what the registered hook runs; also removes the hook
		assertEquals(20, recorder.lines.size());
	}
}
