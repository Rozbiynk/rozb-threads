package pw.rozb.mc.threads;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

class LazyAiCacheCheckTest {
	private static byte[] checker(String fieldName, String desc) {
		ClassWriter w = new ClassWriter(0);
		w.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "com/pixelindiedev/lazy_ai_pixelindiedev/LazyAI$BlockChecker", null, "java/lang/Object", null);
		w.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, fieldName, desc, null, null).visitEnd();
		w.visitEnd();
		return w.toByteArray();
	}

	@Test
	void fastutilMapNeedsWrap() {   // lazy-ai 1.7.0
		assertTrue(ThreadsMixinPlugin.lazyAiCacheUnsafe(checker(ThreadsMixinPlugin.LAZY_AI_CACHE, ThreadsMixinPlugin.LAZY_AI_UNSAFE_DESC)));
	}

	@Test
	void concurrentMapDoesNot() {   // lazy-ai 1.7.2
		assertFalse(ThreadsMixinPlugin.lazyAiCacheUnsafe(checker(ThreadsMixinPlugin.LAZY_AI_CACHE, "Ljava/util/concurrent/ConcurrentHashMap;")));
		assertFalse(ThreadsMixinPlugin.lazyAiCacheUnsafe(checker("other", ThreadsMixinPlugin.LAZY_AI_UNSAFE_DESC)));
	}
}
