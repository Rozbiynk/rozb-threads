package pw.rozb.mc.threads.tracker;

import com.ishland.vmp.common.config.Config;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ItemFrame;
import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.ThreadsLog;
import pw.rozb.mc.threads.ThreadsProps;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collection;

/**
 * Проверки совместимости с VMP, миксинами и polymer для этапа 1 ({@link TrackerRuntime}).
 */
final class TrackerCompatibility {
	/** Версия VMP, с которой сверены поля, методы и порт цикла {@code NearbyEntityTracking.tick0}. */
	//#if MC>=26.3
	static final String VMP_VERSION = "0.2.0+beta.7.238+26.3";
	//#else
	//$ static final String VMP_VERSION = "0.2.0+beta.7.236+26.2";
	//#endif
	private static final boolean STRICT_VMP_VERSION = ThreadsProps.flag(ThreadsProps.TRACKER_STRICT_VMP_VERSION);
	private static volatile boolean polymerOk = true;
	private static MethodHandle polymerHolders, polymerRidden;
	private static Class<?> polymerEntity;

	private TrackerCompatibility() {
	}

	/**
	 * Проверки при старте сервера (главный поток): есть ли VMP, совместима ли версия, включён ли его трекер, встали ли
	 * миксины и сигнатуры. При успехе инициализирует отражение polymer и возвращает {@code true}.
	 */
	static boolean checkStartup(TrackerStats stats) {
		FabricLoader fl = FabricLoader.getInstance();
		var vmp = fl.getModContainer("vmp");
		if (vmp.isEmpty()) {
			stats.state(TrackerStats.State.VMP_ABSENT, "VMP не загружен — трекер ванильный, этап не включается");
			ThreadsLog.detail(RozbThreads.LOG, "Фаза трекера: VMP не найден — этап 1 не включается, трекер ванильный");
			return false;
		}
		String version = vmp.get().getMetadata().getVersion().getFriendlyString();
		boolean versionDiffers = !VMP_VERSION.equals(version);
		if (versionDiffers && STRICT_VMP_VERSION) {
			stats.state(TrackerStats.State.VMP_VERSION, "VMP " + version + ", порт цикла сверен с " + VMP_VERSION);
			RozbThreads.LOG.warn("Фаза трекера: VMP {} вместо {} (строгая проверка версии) — этап не включается",
				version, VMP_VERSION);
			return false;
		}
		boolean vmpTrackingOn;
		try {
			vmpTrackingOn = Config.USE_OPTIMIZED_ENTITY_TRACKING;
		} catch (LinkageError e) {
			stats.state(TrackerStats.State.VMP_VERSION, "VMP " + version + ": не читается Config.USE_OPTIMIZED_ENTITY_TRACKING (" + e + ")");
			RozbThreads.LOG.warn("Фаза трекера: VMP {} несовместим — не читается Config.USE_OPTIMIZED_ENTITY_TRACKING ({}), этап не включается",
				version, e.toString());
			return false;
		}
		if (!vmpTrackingOn) {
			stats.state(TrackerStats.State.VMP_TRACKING_OFF, "use_optimized_entity_tracking=false — фаза идёт ванильным путём");
			ThreadsLog.detail(RozbThreads.LOG, "Фаза трекера: трекер VMP выключен в его конфиге (use_optimized_entity_tracking=false) — "
				+ "этап 1 не включается");
			return false;
		}
		String problem = TrackerGate.mixinProblem();
		if (problem.isEmpty()) problem = checkInterfaces();
		if (problem.isEmpty()) problem = checkVmpSignatures();
		if (!problem.isEmpty()) {
			stats.state(versionDiffers ? TrackerStats.State.VMP_VERSION : TrackerStats.State.NOT_APPLIED,
				(versionDiffers ? "VMP " + version + ": " : "") + problem);
			RozbThreads.LOG.warn("Фаза трекера: {} (VMP {}) — этап не включается, трекер VMP как без мода", problem, version);
			return false;
		}
		if (versionDiffers) {
			RozbThreads.LOG.warn("Фаза трекера: версия VMP {} отличается от проверенной {}, но миксины и сигнатуры "
				+ "совпали — этап 1 включается", version, VMP_VERSION);
		}
		initPolymer(fl);
		return true;
	}

	/** Миксины-аксессоры: класс VMP и {@code TrackedEntity} реализуют наши интерфейсы, иначе миксин не встал. */
	private static String checkInterfaces() {
		try {
			Class<?> net = Class.forName("com.ishland.vmp.common.playerwatching.NearbyEntityTracking");
			if (!TrackerHost.class.isAssignableFrom(net)) return "нет обёртки NearbyEntityTracking.tick";
			if (!pw.rozb.mc.threads.mixin.tracker.TrackerNearbyAccess.class.isAssignableFrom(net)) {
				return "нет доступа к полям NearbyEntityTracking";
			}
			if (!TrackerSlot.class.isAssignableFrom(ChunkMap.TrackedEntity.class)) return "нет доступа к полям TrackedEntity";
			if (!pw.rozb.mc.threads.mixin.tracker.TrackerChunkMapAccess.class.isAssignableFrom(ChunkMap.class)) {
				return "нет доступа к ChunkMap.entityMap";
			}
			return "";
		} catch (ClassNotFoundException | LinkageError e) {
			return "класс VMP не загрузился: " + e;
		}
	}

	static String checkVmpSignatures() {
		return VmpBridge.checkSignatures();
	}

	/** polymer: сущности с виртуальными «держателями» и {@code PolymerEntity} в режиме {@code full} — на главном потоке. */
	private static void initPolymer(FabricLoader fl) {
		MethodHandles.Lookup l = MethodHandles.publicLookup();
		boolean ve = fl.isModLoaded("polymer-virtual-entity");
		try {
			Class<?> h = Class.forName("eu.pb4.polymer.virtualentity.impl.HolderAttachmentHolder");
			polymerHolders = l.findVirtual(h, "polymerVE$getHolders", MethodType.methodType(Collection.class))
				.asType(MethodType.methodType(Collection.class, Entity.class));
			Class<?> x = Class.forName("eu.pb4.polymer.virtualentity.impl.EntityExt");
			polymerRidden = l.findVirtual(x, "polymerVE$getVirtualRidden",
					MethodType.methodType(Class.forName("it.unimi.dsi.fastutil.ints.IntList")))
				.asType(MethodType.methodType(Collection.class, Entity.class));
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			polymerHolders = polymerRidden = null;
			if (ve) {
				// «держатели» polymer больше не узнаются — их тики пошли бы из рабочих потоков: full не пускается
				polymerOk = false;
				RozbThreads.LOG.warn("Фаза трекера: отражение polymer-virtual-entity не удалось ({}) — его сущности не "
					+ "распознаются как «только главный поток», режим full не пускается", e.toString());
			}
		}
		try {
			polymerEntity = Class.forName("eu.pb4.polymer.core.api.entity.PolymerEntity");
		} catch (ClassNotFoundException | LinkageError e) {
			polymerEntity = null;
		}
	}

	/** Отражение polymer разобрано (или polymer нет): {@link #mainOnly} узнаёт его сущности. */
	static boolean polymerOk() {
		return polymerOk;
	}

	/**
	 * Режим {@code full}: работу этого трекера (тик и пары) делает главный поток после барьера шага. Рамки — в
	 * {@code sendChanges} они тикают общие {@code MapItemSavedData} (и могут грузить их в общий кэш); polymer — тики
	 * виртуальных «держателей» и его хуки не разбирались.
	 */
	static boolean mainOnly(Entity e) {
		if (e instanceof ItemFrame) return true;
		if (polymerEntity != null && polymerEntity.isInstance(e)) return true;
		try {
			if (polymerHolders != null && !((Collection<?>) polymerHolders.invokeExact(e)).isEmpty()) return true;
			if (polymerRidden != null && !((Collection<?>) polymerRidden.invokeExact(e)).isEmpty()) return true;
		} catch (Throwable t) {
			return true;
		}
		return false;
	}
}
