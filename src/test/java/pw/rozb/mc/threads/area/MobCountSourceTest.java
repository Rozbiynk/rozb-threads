package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class MobCountSourceTest {
	private static final class RawList {
		static final Iterable<String> INSTANCE = List.of("raw");
	}

	private static final class LithiumList {
		static final Iterable<String> INSTANCE = new java.util.AbstractCollection<>() {
			@Override
			public java.util.Iterator<String> iterator() {
				return List.of("lithium").iterator();
			}

			@Override
			public int size() {
				return 1;
			}
		};
	}

	private static final class UnknownList {
		static final Iterable<String> INSTANCE = new java.util.AbstractCollection<>() {
			@Override
			public java.util.Iterator<String> iterator() {
				return List.of("unknown").iterator();
			}

			@Override
			public int size() {
				return 1;
			}
		};
	}

	@Test
	void resolvesRawLithiumAndCachesUnknown() {
		AtomicInteger lithiumCalls = new AtomicInteger();
		Object storage = new Object();
		var resolver = new MobCountPass.SourceResolver(
			s -> s == storage,
			s -> {
				lithiumCalls.incrementAndGet();
				return LithiumList.INSTANCE;
			}
		);

		var raw = resolver.resolve(RawList.INSTANCE.getClass(), RawList.INSTANCE.getClass(), RawList.INSTANCE, storage);
		assertNotNull(raw);
		assertEquals(MobCountPass.SourceKind.RAW, raw.kind());
		assertSame(RawList.INSTANCE, raw.entities());
		assertEquals(0, lithiumCalls.get());

		var lit = resolver.resolve(LithiumList.INSTANCE.getClass(), RawList.INSTANCE.getClass(), RawList.INSTANCE, storage);
		assertNotNull(lit);
		assertEquals(MobCountPass.SourceKind.LITHIUM, lit.kind());
		assertSame(LithiumList.INSTANCE, lit.entities());
		assertEquals(1, lithiumCalls.get());

		// неизвестный класс вызывает фабрику только один раз, повторно отбрасывается из негативного кэша
		assertNull(resolver.resolve(UnknownList.INSTANCE.getClass(), RawList.INSTANCE.getClass(), RawList.INSTANCE, storage));
		assertNull(resolver.resolve(UnknownList.INSTANCE.getClass(), RawList.INSTANCE.getClass(), RawList.INSTANCE, storage));
		assertEquals(2, lithiumCalls.get());
	}

	@Test
	void disablesLithiumBridgeOnLinkageErrorOrException() {
		AtomicInteger lithiumCalls = new AtomicInteger();
		Object storage = new Object();
		var resolver = new MobCountPass.SourceResolver(
			s -> s == storage,
			s -> {
				lithiumCalls.incrementAndGet();
				throw new NoSuchMethodError("changed lithium api");
			}
		);

		assertNull(resolver.resolve(LithiumList.INSTANCE.getClass(), RawList.INSTANCE.getClass(), RawList.INSTANCE, storage));
		assertNull(resolver.resolve(UnknownList.INSTANCE.getClass(), RawList.INSTANCE.getClass(), RawList.INSTANCE, storage));
		assertEquals(1, lithiumCalls.get());
	}

	@Test
	void resolvesWithoutLithiumStorage() {
		var resolver = new MobCountPass.SourceResolver(null, null);
		var raw = resolver.resolve(RawList.INSTANCE.getClass(), RawList.INSTANCE.getClass(), RawList.INSTANCE, new Object());
		assertNotNull(raw);
		assertEquals(MobCountPass.SourceKind.RAW, raw.kind());
		assertNull(resolver.resolve(LithiumList.INSTANCE.getClass(), RawList.INSTANCE.getClass(), RawList.INSTANCE, new Object()));
	}
}
