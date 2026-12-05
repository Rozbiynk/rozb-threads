package pw.rozb.mc.threads.dryrun;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Часть сухого прогона, которой нужны классы Minecraft: номер мира, категория сущности, условия замера для отчёта.
 *
 * <p><b>Сущности главного потока</b> — список из «Сущности главного потока» плана (он взят из {@code TickingPolicy}
 * Async): игроки (и боты Carpet), снаряды, лодки, вагонетки, шалкеры, дракон, падающие блоки, tnt, предметы, сферы
 * опыта, все не-ванильные сущности, сущности в портале, транспорт с игроком-пассажиром и id из
 * {@code mainThreadEntities} конфига. Их время пишется в {@link DryRunCategory#ENTITY_MAIN} и в области не уходит.
 */
public final class DryRunMc {
	private static final Predicate<Entity> IS_PLAYER = e -> e instanceof Player;
	/** Признак «главного потока», который зависит только от типа сущности; считается один раз на тип. */
	private static final Map<EntityType<?>, Boolean> MAIN_BY_TYPE = new ConcurrentHashMap<>();
	private static volatile Set<String> configured = Set.of();

	private DryRunMc() {
	}

	/** id сущностей главного потока из конфига ({@code mainThreadEntities}). */
	public static void configure(List<String> mainThreadEntities) {
		configured = Set.copyOf(mainThreadEntities);
		MAIN_BY_TYPE.clear();
	}

	public static int world(ServerLevel level) {
		return ((DryRunWorld) level).rozbThreads$dryRunWorld();
	}

	/** Категория тика сущности: {@link DryRunCategory#ENTITY} или {@link DryRunCategory#ENTITY_MAIN}. */
	public static int entityCategory(Entity e) {
		Boolean byType = MAIN_BY_TYPE.get(e.getType());
		if (byType == null) {
			byType = mainByType(e);
			MAIN_BY_TYPE.put(e.getType(), byType);
		}
		if (byType || e.portalProcess != null || (e.isVehicle() && e.hasPassenger(IS_PLAYER))) {
			return DryRunCategory.ENTITY_MAIN.ordinal();
		}
		return DryRunCategory.ENTITY.ordinal();
	}

	private static boolean mainByType(Entity e) {
		if (e instanceof Player || e instanceof Projectile || e instanceof AbstractBoat || e instanceof AbstractMinecart
			|| e instanceof Shulker || e instanceof EnderDragon || e instanceof FallingBlockEntity || e instanceof PrimedTnt
			|| e instanceof ItemEntity || e instanceof ExperienceOrb) {
			return true;
		}
		Identifier id = EntityType.getKey(e.getType());
		return !"minecraft".equals(id.getNamespace()) || configured.contains(id.toString());
	}

	/** Каталог итогов: {@code config/rozb_threads}. */
	public static Path outDir() {
		return FabricLoader.getInstance().getConfigDir().resolve("rozb_threads");
	}

	/** Условия замера для отчёта: версии, моды, которые влияют на тик, дальности, игроки, железо. */
	public static Map<String, String> meta(MinecraftServer server, String modVersion, String label) {
		Map<String, String> m = new LinkedHashMap<>();
		m.put("метка", label == null || label.isEmpty() ? "—" : label);
		m.put("начало", Instant.now().toString());
		m.put("rozb-threads", modVersion);
		m.put("Minecraft", SharedConstants.getCurrentVersion().name());
		m.put("мир", server.getWorldData().getLevelName());
		m.put("игроков в сети при запуске", String.valueOf(server.getPlayerList().getPlayerCount()));
		m.put("дальность прорисовки / симуляции", server.getPlayerList().getViewDistance() + " / "
			+ server.getPlayerList().getSimulationDistance());
		FabricLoader fl = FabricLoader.getInstance();
		StringBuilder mods = new StringBuilder();
		for (String id : List.of("async", "lithium", "c2me", "servercore", "vmp", "carpet", "lazy_ai_pixelindiedev",
			"immersive_optimization", "alternate-current", "scalablelux")) {
			fl.getModContainer(id).ifPresent(c -> mods.append(mods.isEmpty() ? "" : ", ").append(id).append(' ')
				.append(c.getMetadata().getVersion().getFriendlyString()));
		}
		m.put("моды, влияющие на тик", mods.isEmpty() ? "—" : mods.toString());
		m.put(DryRunReport.ASYNC_KEY, fl.isModLoaded("async") ? "да — тик сущностей шёл в его пуле, прогноз тика не выводится"
			: "нет — тик однопоточный");
		m.put("ядер / куча", Runtime.getRuntime().availableProcessors() + " / "
			+ Runtime.getRuntime().maxMemory() / (1 << 20) + " МБ");
		m.put("Java", System.getProperty("java.version"));
		m.put("сущности главного потока из конфига", configured.isEmpty() ? "—" : String.join(", ", configured));
		return m;
	}
}
