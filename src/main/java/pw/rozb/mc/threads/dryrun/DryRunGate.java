package pw.rozb.mc.threads.dryrun;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Выключатель сухого прогона: его миксины оборачивают самые горячие методы тика (тик каждой сущности, блок-сущности,
 * чанка), поэтому на живой сервер они ставятся, только если в {@code config/rozb_threads/config.json} стоит
 * {@code "dryRun": true}. Читается один раз при загрузке миксинов (раньше, чем мод разбирает конфиг), смена — перезапуск.
 * Нет файла, поля или файл кривой — выключено. При {@code "statsOnly": true} — тоже выключено: в режиме «только
 * статистика» мод в тик не вмешивается (ключ читается так же, как в {@code ThreadsConfig.parse}: только {@code true}).
 */
public final class DryRunGate {
	public static final String KEY = "dryRun";
	/**
	 * Счётчик загрузок из тика ({@link SyncLoadProbe}, миксины {@code DryRunSyncLoad*}): ставится, только если сухой
	 * прогон включён и JVM запущена с {@code -Drozb.threads.dryrun.syncLoads=true}. Отдельный выключатель, потому что его
	 * точка — {@code ServerChunkCache.getChunk}, самый частый вызов тика (каждый {@code getBlockState}): в обычном сухом
	 * прогоне он не нужен и только исказил бы времена. Свойство, а не поле конфига: разбор конфига не трогаем.
	 */
	public static final String SYNC_LOADS_PROPERTY = "rozb.threads.dryrun.syncLoads";
	private static volatile Boolean enabled;

	private DryRunGate() {
	}

	/** Включён ли сухой прогон; до первого {@link #load} — выключен. */
	public static boolean enabled() {
		Boolean e = enabled;
		return e != null && e;
	}

	/** Прочитать выключатель из файла конфига (один раз; повторные вызовы возвращают первое значение). */
	public static boolean load(Path configFile) {
		Boolean e = enabled;
		if (e == null) {
			e = read(configFile);
			enabled = e;
		}
		return e;
	}

	/** Ставить ли миксины счётчика загрузок (свойство JVM, см. {@link #SYNC_LOADS_PROPERTY}). */
	public static boolean syncLoads() {
		return Boolean.getBoolean(SYNC_LOADS_PROPERTY);
	}

	static boolean read(Path configFile) {
		try {
			if (!Files.isRegularFile(configFile)) return false;
			JsonElement root = JsonParser.parseString(Files.readString(configFile));
			if (!root.isJsonObject()) return false;
			if (isTrue(root.getAsJsonObject().get(pw.rozb.mc.threads.ThreadsConfig.STATS_ONLY))) return false;
			return isTrue(root.getAsJsonObject().get(KEY));
		} catch (Exception e) {
			return false;
		}
	}

	private static boolean isTrue(JsonElement v) {
		return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean() && v.getAsBoolean();
	}
}
