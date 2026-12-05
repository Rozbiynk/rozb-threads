package pw.rozb.mc.threads.area;

import net.fabricmc.loader.api.FabricLoader;

import java.util.ArrayList;
import java.util.List;

/**
 * Команды-счётчики Carpet и Carpet TIS Addition : их вставки в спавнер, тик сущностей и
 * навигацию пишут в статические карты без защиты. Пока такой счётчик активен, фаза областей идёт в один поток
 * ({@link AreaSerial}). Оба мода необязательные: их классы читаются рефлексией по именам (сверено с Carpet
 * 26.2+v260616 и TIS 1.82.4), без мода его строк нет.
 */
public final class AreaCarpet {
	/** Carpet: {@code {класс, статическое поле или метод, название в сводке}}. */
	static final String[][] CARPET = {
		{"carpet.utils.SpawnReporter", "trackingSpawns", "/spawn tracking"},
		{"carpet.CarpetSettings", "hopperCounters", "правило hopperCounters"},
		{"carpet.utils.CarpetProfiler", "tick_health_requested", "/profile"},
		{"carpet.utils.MobAI", "aiTrackers", "/track"},
		{"carpet.logging.LoggerRegistry", "__pathfinding", "/log pathfinding"},
		{"carpet.logging.LoggerRegistry", "__explosions", "/log explosions"},
		{"carpet.logging.LoggerRegistry", "__tnt", "/log tnt"},
		{"carpet.logging.LoggerRegistry", "__projectiles", "/log projectiles"},
		{"carpet.logging.LoggerRegistry", "__fallingBlocks", "/log fallingBlocks"},
	};

	/** Carpet TIS Addition. */
	static final String[][] TIS = {
		{"carpettisaddition.commands.lifetime.LifeTimeTracker", "isActivated", "/lifetime"},
		{"carpettisaddition.logging.loggers.microtiming.MicroTimingLoggerManager", "isLoggerActivated", "microTiming"},
		{"carpettisaddition.logging.TISAdditionLoggerRegistry", "__damage", "/log damage"},
		{"carpettisaddition.logging.TISAdditionLoggerRegistry", "__item", "/log item"},
		{"carpettisaddition.logging.TISAdditionLoggerRegistry", "__xporb", "/log xporb"},
		{"carpettisaddition.logging.TISAdditionLoggerRegistry", "__movement", "/log movement"},
		{"carpettisaddition.logging.TISAdditionLoggerRegistry", "__raid", "/log raid"},
		{"carpettisaddition.logging.TISAdditionLoggerRegistry", "__phantom", "/log phantom"},
		{"carpettisaddition.logging.TISAdditionLoggerRegistry", "__turtleEgg", "/log turtleEgg"},
		{"carpettisaddition.logging.TISAdditionLoggerRegistry", "__wanderingTrader", "/log wanderingTrader"},
		{"carpettisaddition.logging.TISAdditionLoggerRegistry", "__mobcapsLocal", "/log mobcapsLocal"},
		{"carpettisaddition.logging.TISAdditionLoggerRegistry", "__portalCreation", "/log portalCreation"},
	};

	private AreaCarpet() {
	}

	/** Завести признаки счётчиков; зовётся при запуске сервера, когда этап 2.2 включён. */
	public static void register() {
		ClassLoader loader = AreaCarpet.class.getClassLoader();
		List<AreaSerial.Check> checks = new ArrayList<>();
		List<String> missing = new ArrayList<>();
		if (FabricLoader.getInstance().isModLoaded("carpet")) checks.addAll(AreaSerial.members(loader, CARPET, missing));
		if (FabricLoader.getInstance().isModLoaded("carpet-tis-addition")) checks.addAll(AreaSerial.members(loader, TIS, missing));
		AreaSerial.checks(checks, missing);
	}
}
