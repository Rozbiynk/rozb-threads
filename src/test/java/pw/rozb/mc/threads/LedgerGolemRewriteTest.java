package pw.rozb.mc.threads;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.InputStream;
import java.util.List;
import java.util.WeakHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LedgerGolemRewriteTest {
	/** Как влитые обработчики Ledger: статическая карта и её операции; плюс чужая карта, которую трогать нельзя. */
	public static class Sample {
		private static final WeakHashMap<Object, Object> ledger$entityTargetMap = new WeakHashMap<>();
		private static final WeakHashMap<Object, Object> other = new WeakHashMap<>();

		public static void place(Object k, Object v) {
			ledger$entityTargetMap.put(k, v);
		}

		public static Object insert(Object k) {
			return ledger$entityTargetMap.getOrDefault(k, null);
		}

		public static void stop(Object k) {
			ledger$entityTargetMap.remove(k);
		}

		public static void untouched(Object k) {
			other.put(k, k);
		}
	}

	/** Обращения, которые замена не берёт: другой метод карты и вызов через интерфейс {@code Map}. */
	public static class Partial {
		private static final WeakHashMap<Object, Object> ledger$entityTargetMap = new WeakHashMap<>();

		public static void place(Object k, Object v) {
			ledger$entityTargetMap.put(k, v);
		}

		public static Object compute(Object k) {
			return ledger$entityTargetMap.computeIfAbsent(k, x -> x);
		}

		public static int count() {
			java.util.Map<Object, Object> m = ledger$entityTargetMap;
			return m.size();
		}
	}

	private static ClassNode read() throws Exception {
		return read(Sample.class);
	}

	private static ClassNode read(Class<?> c) throws Exception {
		String res = c.getName().replace('.', '/') + ".class";
		try (InputStream in = c.getClassLoader().getResourceAsStream(res)) {
			ClassNode cn = new ClassNode();
			new ClassReader(in).accept(cn, 0);
			return cn;
		}
	}

	private static int staticCalls(ClassNode cn, String method) {
		int n = 0;
		for (MethodNode m : cn.methods) {
			if (!m.name.equals(method)) continue;
			for (AbstractInsnNode i : m.instructions) {
				if (i instanceof MethodInsnNode c && c.owner.equals("pw/rozb/mc/threads/area/LedgerGolemMap")) n++;
			}
		}
		return n;
	}

	@Test
	void rewritesOnlyLedgerMapCalls() throws Exception {
		ClassNode cn = read();
		ThreadsMixinPlugin.LedgerRewrite rw = ThreadsMixinPlugin.rewriteLedgerGolemMap(cn);
		assertEquals(3, rw.replaced());
		assertEquals(List.of(), rw.missed());
		assertEquals(1, staticCalls(cn, "place"));
		assertEquals(1, staticCalls(cn, "insert"));
		assertEquals(1, staticCalls(cn, "stop"));
		assertEquals(0, staticCalls(cn, "untouched"));
		// повторный проход ничего не находит: замены идемпотентны
		assertEquals(0, ThreadsMixinPlugin.rewriteLedgerGolemMap(cn).replaced());
	}

	@Test
	void reportsCallsLeftWithoutMonitor() throws Exception {
		ClassNode cn = read(Partial.class);
		ThreadsMixinPlugin.LedgerRewrite rw = ThreadsMixinPlugin.rewriteLedgerGolemMap(cn);
		assertEquals(1, rw.replaced());
		assertEquals(List.of("compute: WeakHashMap.computeIfAbsent", "count: Map.size"), rw.missed());
	}

	@Test
	void rewrittenClassBehavesTheSame() throws Exception {
		ClassNode cn = read();
		ThreadsMixinPlugin.rewriteLedgerGolemMap(cn);
		ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
		cn.accept(w);
		byte[] bytes = w.toByteArray();
		ClassLoader parent = getClass().getClassLoader();
		Class<?> c = new ClassLoader(parent) {
			@Override
			protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
				if (name.equals(Sample.class.getName())) {
					synchronized (getClassLoadingLock(name)) {
						Class<?> done = findLoadedClass(name);
						return done != null ? done : defineClass(name, bytes, 0, bytes.length);
					}
				}
				return super.loadClass(name, resolve);
			}
		}.loadClass(Sample.class.getName());
		assertFalse(c == Sample.class);
		Object key = new Object(), pos = "pos";
		c.getMethod("place", Object.class, Object.class).invoke(null, key, pos);
		assertEquals(pos, c.getMethod("insert", Object.class).invoke(null, key));
		c.getMethod("stop", Object.class).invoke(null, key);
		assertEquals(null, c.getMethod("insert", Object.class).invoke(null, key));
		c.getMethod("untouched", Object.class).invoke(null, key);
		assertTrue(true);
	}
}
