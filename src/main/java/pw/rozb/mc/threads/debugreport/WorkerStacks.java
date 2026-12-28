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

	static boolean isExcluded(String threadName) {
		return "rozb-threads-status".equals(threadName);
	}

	static boolean isIo(String threadName) {
		return threadName != null && (threadName.equals("rozb-threads-autosave-io")
			|| threadName.equals("rozb-threads-invrestore-io")
			|| threadName.endsWith("-io"));
	}

	static String label(String threadName) {
		if (threadName != null) {
			if (threadName.startsWith("rozb-threads-area-")) return "рабочий поток областей занят дольше порога: ";
			if (threadName.startsWith("rozb-threads-tracker-")) return "рабочий поток трекера занят дольше порога: ";
			if (isIo(threadName)) return "фоновый поток I/O занят дольше порога: ";
		}
		return "рабочий поток мода занят дольше порога: ";
	}

	/**
	 * Рабочие потоки ({@code rozb-threads-*}), которые сейчас что-то считают: не спят в парковке и не ждут задач.
	 * Не больше {@code max}.
	 */
	static List<Map.Entry<Thread, StackTraceElement[]>> busyWorkers(int max) {
		return busyWorkers(max, 0);
	}

	/**
	 * Отбирает до {@code maxCompute} занятых вычислительных потоков ({@code area}, {@code tracker}, прочие) и отдельно
	 * до {@code maxIo} занятых фоновых I/O-потоков ({@code *-io}), чтобы дисковые потоки не вытесняли рабочие потоки
	 * областей из снимка. Служебный {@code rozb-threads-status} исключается.
	 */
	static List<Map.Entry<Thread, StackTraceElement[]>> busyWorkers(int maxCompute, int maxIo) {
		List<Map.Entry<Thread, StackTraceElement[]>> compute = new ArrayList<>();
		List<Map.Entry<Thread, StackTraceElement[]>> io = new ArrayList<>();
		Thread self = Thread.currentThread();
		for (Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
			Thread t = e.getKey();
			String name = t.getName();
			StackTraceElement[] st = e.getValue();
			if (t == self || !name.startsWith("rozb-threads-") || isExcluded(name)
					|| t.getState() != Thread.State.RUNNABLE || st.length == 0) continue;
			if (isIdleTopFrame(st[0])) continue;
			if (isIo(name)) {
				if (io.size() < maxIo) io.add(e);
			} else if (compute.size() < maxCompute) {
				compute.add(e);
			}
			if (compute.size() >= maxCompute && io.size() >= maxIo) break;
		}
		compute.addAll(io);
		return compute;
	}
}
