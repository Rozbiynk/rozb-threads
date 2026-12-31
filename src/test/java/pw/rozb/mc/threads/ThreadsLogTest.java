package pw.rozb.mc.threads;

import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThreadsLogTest {

	/** Логер-заглушка: запоминает имена вызовов, isDebugEnabled берётся из поля. */
	private static final class FakeLog implements InvocationHandler {
		final List<String> calls = new ArrayList<>();
		boolean debugEnabled;

		@Override
		public Object invoke(Object proxy, Method m, Object[] args) {
			switch (m.getName()) {
				case "isDebugEnabled": return debugEnabled;
				case "toString": return "FakeLog";
				case "hashCode": return System.identityHashCode(proxy);
				case "equals": return proxy == args[0];
				default:
					calls.add(m.getName());
					return null;
			}
		}
	}

	private static FakeLog newLog(boolean debugEnabled) {
		FakeLog h = new FakeLog();
		h.debugEnabled = debugEnabled;
		return h;
	}

	private static Logger proxy(FakeLog h) {
		return (Logger) Proxy.newProxyInstance(Logger.class.getClassLoader(), new Class<?>[]{Logger.class}, h);
	}

	private static void callAllOverloads(Logger log) {
		ThreadsLog.detail(log, "m");
		ThreadsLog.detail(log, "m", "a");
		ThreadsLog.detail(log, "m", "a", "b");
		ThreadsLog.detail(log, "m", "a", "b", "c");
	}

	@Test
	void quietRoutesToDebug() {
		try {
			System.clearProperty(ThreadsProps.VERBOSE_LOGS);
			ThreadsLog.configure(false);
			assertFalse(ThreadsLog.verbose());

			FakeLog h = newLog(false);
			callAllOverloads(proxy(h));
			assertEquals(List.of("debug", "debug", "debug", "debug"), h.calls);
		} finally {
			System.clearProperty(ThreadsProps.VERBOSE_LOGS);
			ThreadsLog.configure(false);
		}
	}

	@Test
	void verboseRoutesToInfo() {
		try {
			System.clearProperty(ThreadsProps.VERBOSE_LOGS);
			ThreadsLog.configure(true);
			assertTrue(ThreadsLog.verbose());

			FakeLog h = newLog(false);
			callAllOverloads(proxy(h));
			assertEquals(List.of("info", "info", "info", "info"), h.calls);
		} finally {
			System.clearProperty(ThreadsProps.VERBOSE_LOGS);
			ThreadsLog.configure(false);
		}
	}

	@Test
	void systemPropertyWinsOverConfig() {
		try {
			System.setProperty(ThreadsProps.VERBOSE_LOGS, "true");
			ThreadsLog.configure(false);
			assertTrue(ThreadsLog.verbose());

			FakeLog h = newLog(false);
			callAllOverloads(proxy(h));
			assertEquals(List.of("info", "info", "info", "info"), h.calls);
		} finally {
			System.clearProperty(ThreadsProps.VERBOSE_LOGS);
			ThreadsLog.configure(false);
		}
	}

	@Test
	void detailEnabledFollowsVerboseOrDebug() {
		try {
			System.clearProperty(ThreadsProps.VERBOSE_LOGS);
			ThreadsLog.configure(false);
			assertFalse(ThreadsLog.detailEnabled(proxy(newLog(false))));
			assertTrue(ThreadsLog.detailEnabled(proxy(newLog(true))));

			ThreadsLog.configure(true);
			assertTrue(ThreadsLog.detailEnabled(proxy(newLog(false))));
		} finally {
			System.clearProperty(ThreadsProps.VERBOSE_LOGS);
			ThreadsLog.configure(false);
		}
	}
}