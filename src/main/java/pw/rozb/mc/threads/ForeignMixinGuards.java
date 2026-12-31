package pw.rozb.mc.threads;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Защиты быстрых путей {@code rozb-threads} на основе {@link ForeignMixinObserver}: проверяют, не тронул ли чужой
 * незнакомый миксин те же ванильные методы, которые обходит наш fast-path. Проверенные моды нашего стека перечислены
 * явно по префиксам пакетов; неизвестный мод выключает конкретный fast-path и даёт одну строку в лог и {@code /threads}.
 */
public final class ForeignMixinGuards {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");

	/** Проверенные префиксы миксинов модов, совместимых с нашими быстрыми путями. */
	public static final Set<String> TRUSTED_PREFIXES = Set.of(
		"net.caffeinemc.mods.lithium.",
		"com.ishland.c2me.",
		"com.ishland.vmp.",
		"net.fabricmc.fabric.",
		"carpet.",
		"carpettisaddition.",
		"me.wesley1808.servercore.",
		"malte0811.ferritecore.",
		"org.embeddedt.modernfix.",
		"dev.lambdacraft.perplayerspawns.",
		"com.github.quiltservertools.ledger.",
		"com.moulberry.axiom.",
		"com.pixelindiedev.lazy_ai_pixelindiedev.",
		"alternate.current.",
		"eu.pb4.polymer.",
		"dev.isxander.debugify."
	);

	private record Watch(String className, String shortName, List<String> methods, Set<String> trusted) {
	}

	private static final List<Watch> WATCHED = List.of(
		new Watch("net.minecraft.world.level.NaturalSpawner", "NaturalSpawner",
			List.of("createState", "spawnCategoryForPosition", "getRandomSpawnMobAt", "canSpawnMobAt"), TRUSTED_PREFIXES),
		new Watch("net.minecraft.server.level.ServerChunkCache", "ServerChunkCache",
			List.of("tickChunks", "getChunk"), TRUSTED_PREFIXES),
		new Watch("net.minecraft.world.level.Level", "Level",
			List.of("getChunk"), TRUSTED_PREFIXES),
		new Watch("net.minecraft.world.entity.ai.Brain", "Brain",
			List.of("startEachNonRunningBehavior", "tickEachRunningBehavior", "getRunningBehaviors"), TRUSTED_PREFIXES),
		new Watch("net.minecraft.server.level.DistanceManager", "DistanceManager",
			List.of("tickTickets"), TRUSTED_PREFIXES),
		new Watch("com.ishland.vmp.common.playerwatching.NearbyEntityTracking", "NearbyEntityTracking",
			List.of("tick", "tickStaging", "handleTracker"), TRUSTED_PREFIXES)
	);

	private static volatile Boolean brainSafe;
	private static volatile Boolean levelChunkSafe;

	private ForeignMixinGuards() {
	}

	/**
	 * Недоверенные чужие миксины, которые тронули хотя бы один из указанных методов класса.
	 * Пустой список, если класс не наблюдался или все миксины — в {@code trustedPrefixes}.
	 */
	public static List<String> untrustedMixins(String binaryClassName, Set<String> trustedPrefixes, String... methodNames) {
		ForeignMixinObserver.Observed obs = ForeignMixinObserver.get(binaryClassName);
		if (obs == null || obs.changed().isEmpty() || methodNames.length == 0) return List.of();
		Set<String> targets = Set.of(methodNames);
		Set<String> bad = new TreeSet<>();
		for (Map.Entry<String, Set<String>> e : obs.changed().entrySet()) {
			String mixin = e.getKey();
			if (isTrusted(mixin, trustedPrefixes)) continue;
			for (String m : e.getValue()) {
				if (targets.contains(m)) {
					bad.add(mixin);
					break;
				}
			}
		}
		return bad.isEmpty() ? List.of() : List.copyOf(bad);
	}

	private static boolean isTrusted(String mixinClassName, Set<String> trustedPrefixes) {
		for (String prefix : trustedPrefixes) {
			if (mixinClassName.startsWith(prefix)) return true;
		}
		return false;
	}

	/**
	 * Безопасен ли плоский снимок {@code Brain} ({@code AreaBrainMixin}): для {@code Brain} список доверенных пуст —
	 * любой чужой миксин (включая Lithium, если бы его пропустил фильтр), меняющий эти методы, возвращает ванильный путь.
	 */
	public static boolean brainFastPathSafe() {
		Boolean cached = brainSafe;
		if (cached != null) return cached;
		List<String> bad = untrustedMixins("net.minecraft.world.entity.ai.Brain", Set.of(),
			"startEachNonRunningBehavior", "tickEachRunningBehavior", "getRunningBehaviors");
		boolean safe = bad.isEmpty();
		brainSafe = safe;
		if (!safe) {
			String why = "чужие миксины в Brain: " + String.join(", ", bad);
			if (MixinMarks.notApplied("Brain: плоский снимок (AreaBrainMixin)", why)) {
				LOG.warn("Быстрый путь Brain выключен: {}; используется исходный метод", why);
			}
		}
		return safe;
	}

	/**
	 * Безопасен ли обход {@code Level.getChunk} мимо {@code ServerChunkCache.getChunk} ({@code AreaLevelChunkMixin}).
	 * Разрешены проверенные префиксы (C2ME, Lithium, VMP, ServerCore и т. д.); неизвестный мод возвращает обычный вызов.
	 */
	public static boolean levelChunkBypassSafe() {
		Boolean cached = levelChunkSafe;
		if (cached != null) return cached;
		List<String> bad = new ArrayList<>();
		bad.addAll(untrustedMixins("net.minecraft.world.level.Level", TRUSTED_PREFIXES, "getChunk"));
		bad.addAll(untrustedMixins("net.minecraft.server.level.ServerChunkCache", TRUSTED_PREFIXES, "getChunk"));
		boolean safe = bad.isEmpty();
		levelChunkSafe = safe;
		if (!safe) {
			String why = "чужие миксины в getChunk: " + String.join(", ", new TreeSet<>(bad));
			if (MixinMarks.notApplied("AreaLevelChunkMixin: быстрый getChunk", why)) {
				LOG.warn("Обход Level.getChunk выключен: {}; чтение идёт через ServerChunkCache.getChunk", why);
			}
		}
		return safe;
	}

	/**
	 * Диагностическая сводка по критическим классам: строки вида {@code "Class#method <- some.mod.Mixin"} для
	 * любых недоверенных чужих миксинов. Пустой список на чистом стеке.
	 */
	public static List<String> diagnosticTouches() {
		List<String> out = new ArrayList<>();
		for (Watch w : WATCHED) {
			ForeignMixinObserver.Observed obs = ForeignMixinObserver.get(w.className());
			if (obs == null || obs.changed().isEmpty()) continue;
			for (String method : w.methods()) {
				Set<String> hitting = new TreeSet<>();
				for (Map.Entry<String, Set<String>> e : obs.changed().entrySet()) {
					if (isTrusted(e.getKey(), w.trusted())) continue;
					if (e.getValue().contains(method)) hitting.add(e.getKey());
				}
				if (!hitting.isEmpty()) {
					out.add(w.shortName() + "#" + method + " <- " + String.join(", ", hitting));
				}
			}
		}
		return out;
	}

	static void resetForTest() {
		brainSafe = null;
		levelChunkSafe = null;
	}
}
