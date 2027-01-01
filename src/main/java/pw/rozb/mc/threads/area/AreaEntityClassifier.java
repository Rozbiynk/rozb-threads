package pw.rozb.mc.threads.area;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.vehicle.minecart.MinecartSpawner;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import pw.rozb.mc.threads.area.EntityClassRules.Rule;
import pw.rozb.mc.threads.mixin.area.AreaPrimedTntAccess;

import java.util.List;

import static pw.rozb.mc.threads.area.EntityClassRules.RULES;

/**
 * Классификация сущностей для раскладки тика по областям ({@link AreaEntities}): главный поток против области,
 * проверка границ, скорости и привязки {@code Vex}.
 */
final class AreaEntityClassifier {
	// Карту поколения заполняет только главный поток. configure публикует новую вместе с набором типов.
	private static volatile EntityTypeRules<EntityType<?>> types = new EntityTypeRules<>(List.of(), null,
		t -> BuiltInRegistries.ENTITY_TYPE.getKey(t));
	private static final PassengerScan<Entity> PASSENGERS = new PassengerScan<>();

	private AreaEntityClassifier() {
	}

	static void configure(List<String> mainThreadEntities, MainReasons reasons) {
		types = new EntityTypeRules<>(mainThreadEntities, reasons, t -> BuiltInRegistries.ENTITY_TYPE.getKey(t));
	}

	/** Класс и состояние до раздачи областям. На работнике проверяем скорость заново. */
	static MainReasons.Slot classify(Entity e, Rule rule, double speedLimit, int areaSize, MainReasons reasons) {
		MainReasons.Slot s = early(e, rule, speedLimit, areaSize, reasons);
		if (s != null) return s;
		Vec3 v = e.getDeltaMovement();
		if (fast(e, v, speedLimit)) return reasons.slot(MainReasons.Kind.FAST, rule.name);
		if (rule.border && nearBorder(e, v, areaSize)) return reasons.slot(MainReasons.Kind.BORDER, rule.name);
		return null;
	}

	private static MainReasons.Slot early(Entity e, Rule rule, double speedLimit, int areaSize, MainReasons reasons) {
		// перенос проверяется у каждой сущности, какой бы ни была причина: снимок старого места заводится в первую же
		// раскладку после переноса, даже если в этот тик сущность и так на главном потоке (у границы, пассажир)
		boolean moved = AreaMovedEntities.check(e, speedLimit, areaSize);
		Entity vehicle = e.getVehicle();
		if (vehicle != null) return reasons.slot(MainReasons.Kind.PASSENGER, rule.name, RULES.get(vehicle.getClass()).name, null);
		if (rule.group != null) {
			Entity rider = e.getFirstPassenger();
			if (rider != null) return reasons.slot(MainReasons.Kind.CLASS, rule.group, rule.name, RULES.get(rider.getClass()).name);
			if (rule.plain == null) rule.plain = reasons.slot(MainReasons.Kind.CLASS, rule.group, rule.name, null);
			return rule.plain;
		}
		if (e.portalProcess != null) return reasons.slot(MainReasons.Kind.PORTAL, rule.name);
		MainReasons.Slot byType = types.reason(e.getType());
		if (byType != null) return byType;
		// вагонетка-спавнер ставит моба в Pos из данных спавна — где угодно в мире, мимо предела SpawnRange (AreaRanges)
		if (rule.spawner && ((MinecartSpawner) e).getSpawner() instanceof AreaSpawnerData d && d.rozbThreads$absolutePos()) {
			return reasons.slot(MainReasons.Kind.CLASS, "спавнер с Pos", rule.name, null);
		}
		// VexRandomMoveGoal читает блоки в радиусе 7 от boundOrigin — при далёкой привязке (улетел/портал) это вне замка 3×3
		if (rule.vex) {
			BlockPos bound = ((Vex) e).getBoundOrigin();
			if (bound != null) {
				ChunkPos cp = e.chunkPosition();
				if (!vexBoundInsideLock(cp.x(), cp.z(), bound.getX(), bound.getZ(), areaSize)) {
					return reasons.slot(MainReasons.Kind.CLASS, "привязка Vex", rule.name, null);
				}
			}
		}
		// перенесена и несёт старое место (путь, опорный блок, поля целей за замком) — AreaMoved
		if (moved) return reasons.slot(MainReasons.Kind.MOVED, rule.name);
		if (!e.isVehicle()) return null;
		if (PASSENGERS.collect(e.getIndirectPassengers(), ServerPlayer.class))
			return reasons.slot(MainReasons.Kind.PLAYER_VEHICLE, rule.name);
		try {
			// Только после исключения игрока можно менять состояние переноса пассажиров.
			for (int i = 0; i < PASSENGERS.size(); i++) {
				Entity p = PASSENGERS.get(i);
				Rule pr = RULES.get(p.getClass());
				if (pr.tnt || pr.group != null || types.reason(p.getType()) != null)
					return reasons.slot(MainReasons.Kind.CLASS, "транспорт", rule.name, pr.name);
				if (AreaMovedEntities.check(p, speedLimit, areaSize))
					return reasons.slot(MainReasons.Kind.MOVED, rule.name, pr.name, null);
			}
			return null;
		} finally {
			PASSENGERS.clear();
		}
	}

	/** Влезает ли вся область чтения {@code VexRandomMoveGoal} ({@code bound ± 7} блоков) в замок 3×3 области сущности. */
	static boolean vexBoundInsideLock(int entityCx, int entityCz, int boundX, int boundZ, int areaSize) {
		long area = AreaGrid.ofChunk(entityCx, entityCz, areaSize);
		return AreaGrid.owns(area, (boundX - 7) >> 4, (boundZ - 7) >> 4, areaSize)
			&& AreaGrid.owns(area, (boundX + 7) >> 4, (boundZ + 7) >> 4, areaSize);
	}

	static boolean nearBorder(Entity e, Vec3 v, int areaSize) {
		return AreaSpeed.nearBorder(e.getX(), e.getZ(), v.x, v.z, areaSize,
			e instanceof AreaPrimedTntAccess tnt ? 2.0 * tnt.rozbThreads$explosionPower() + 1 : 0);
	}

	/**
	 * Скорость сущности больше запаса замка; у моба — с тем, что он наберёт и пройдёт в своём же тике
	 * ({@link AreaSpeed#fast(double, double, double, double, double)}: атрибут скорости из команды). Одна мера и для
	 * раскладки, и для проверки перед тиком.
	 */
	static boolean fast(Entity e, Vec3 v, double speedLimit) {
		if (e instanceof LivingEntity le) {
			double attr = ((AreaSpeedCache) le.getAttributes()).rozbThreads$maxSpeedAttr();
			return AreaSpeed.fast(v.x, v.z, le.getSpeed(), attr, speedLimit);
		}
		return AreaSpeed.fast(v.x, v.z, speedLimit);
	}

	/**
	 * Проверка перед самым тиком сущности в потоке области: скорость, набранная в этом тике до её очереди (толчок
	 * взрыва, удар, поршень), больше запаса замка, или сущность с полосой у границы ({@link Rule#border}) с этой
	 * скоростью уже в полосе.
	 */
	static boolean pushedOut(Entity e, boolean border, double speedLimit, int areaSize) {
		Vec3 v = e.getDeltaMovement();
		return fast(e, v, speedLimit) || (border && nearBorder(e, v, areaSize));
	}
}
