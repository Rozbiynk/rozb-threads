package pw.rozb.mc.threads;

import java.util.function.Supplier;

/**
 * Необязательная точка входа {@code "rozb:status"}: внешний мод (панель или монитор сервера) может забрать JSON-сводку через {@code FabricLoader.getEntrypoints("rozb:status",
 * Supplier.class)}, без зависимости от мода при сборке. Читает готовый снимок и на главный поток сервера не ходит.
 */
public final class ThreadsStatusSupplier implements Supplier<String> {
	@Override
	public String get() {
		ThreadsStatus s = ThreadsState.status();
		return s == null ? "{\"ready\":false}" : s.toJsonString();
	}
}
