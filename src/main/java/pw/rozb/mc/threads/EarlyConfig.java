package pw.rozb.mc.threads;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Единая точка раннего чтения конфига на этапе загрузки миксинов (до инициализации Fabric-мода).
 * Чистая Java: не тянет классов Minecraft и Fabric API.
 *
 * <p>Файл читается ровно один раз при первом обращении ({@link #load}); после снятия конфликтов с другими модами
 * ({@link ThreadsConflicts}) загрузчик миксинов публикует итоговый конфиг через {@link #conflictsApplied}, чтобы
 * сам мод и все подсистемы видели ровно тот же конфиг, по которому ставились миксины.
 */
public final class EarlyConfig {
	private static volatile ThreadsConfig config;

	private EarlyConfig() {
	}

	/** Конфиг на момент загрузки миксинов (один раз; повторные вызовы возвращают кэшированное значение). */
	public static ThreadsConfig load(Path configFile) {
		ThreadsConfig c = config;
		if (c == null) {
			c = read(configFile);
			config = c;
		}
		return c;
	}

	/** Прочитать конфиг с диска без кэширования; нет файла или ошибка — {@link ThreadsConfig#defaults()}. */
	public static ThreadsConfig read(Path configFile) {
		try {
			if (!Files.isRegularFile(configFile)) return ThreadsConfig.defaults();
			ThreadsConfig c = ThreadsConfig.parse(Files.readString(configFile)).config();
			if (c.debugReport().needsName()) {
				String saved = ThreadsConfig.readInstanceId(configFile);
				if (saved != null) c = ThreadsConfig.withDebugName(c, saved);
			}
			return c;
		} catch (Exception e) {
			return ThreadsConfig.defaults();
		}
	}

	/** Запомнить конфиг после снятия конфликтов с загруженными модами. */
	public static void conflictsApplied(ThreadsConfig c) {
		config = c;
	}

	/** Конфиг, по которому ставились миксины; {@code null}, если загрузчик миксинов его не читал. */
	public static ThreadsConfig loaded() {
		return config;
	}
}
