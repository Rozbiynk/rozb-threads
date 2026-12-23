package pw.rozb.mc.threads.debugreport;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Отбор активных работников для снимка медленного тика. */
final class WorkerStacks {
	private WorkerStacks() {}

	static boolean isIdleTopFrame(StackTraceElement frame) {
		if (frame == null) return false;
		String cls = frame.getClassName();
		String m = frame.getMethodName();
		if (cls.equals("java.lang.Object")) return m.equals("wait") || m.equals("wait0");
		if (cls.equals("jdk.internal.misc.Unsafe") || cls.equals("sun.misc.Unsafe")
				|| cls.equals("java.util.concurrent.locks.LockSupport")) {
			return m.equals("park") || m.equals("parkNanos") || m.equals("parkUntil");
		}
		if (cls.equals("java.lang.Thread")) {
			return m.equals("sleep") || m.equals("sleep0") || m.equals("sleepNanos") || m.equals("sleepNanos0");
		}
		return false;
	}

	/**
	 * Рабочие потоки областей ({@code rozb-threads-*}), которые сейчас что-то считают: не спят в парковке и не ждут
	 * задач. Не больше {@code max}.
	 */
	static List<Map.Entry<Thread, StackTraceElement[]>> busyWorkers(int max) {
		List<Map.Entry<Thread, StackTraceElement[]>> out = new ArrayList<>();
		for (Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
			Thread t = e.getKey();
			StackTraceElement[] st = e.getValue();
			if (t == Thread.currentThread() || !t.getName().startsWith("rozb-threads-") || t.getState() != Thread.State.RUNNABLE || st.length == 0) continue;
			if (isIdleTopFrame(st[0])) continue;
			out.add(e);
			if (out.size() >= max) break;
		}
		return out;
	}
}
