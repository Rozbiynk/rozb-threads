package pw.rozb.mc.threads.area;

import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartCommandBlock;
import net.minecraft.world.entity.vehicle.minecart.MinecartSpawner;
import net.minecraft.world.entity.vehicle.minecart.MinecartTNT;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/** Неизменные свойства класса для раскладки и ячейка статистики главного потока. */
final class EntityClassRules {
	private EntityClassRules() {}

	/**
	 * Правило по классу сущности считается один раз на класс: {@code group} — чем класс подходит под список главного
	 * потока ({@code null} — не подходит), {@code name} — имя класса для отчёта.
	 */
	static final class Rule {
		final String group, name;
		/**
		 * Класс идёт в область, кроме полосы у её границы ({@link AreaSpeed#nearBorder}): предметы, сферы опыта, вагонетки,
		 * лодки и динамит — пара через границу (слияние, воронка, толчок двух вагонеток, взрыв у соседа) идёт в прежнем
		 * порядке. У динамита полоса шире на коробку его взрыва ({@code 2 × сила + 1}).
		 */
		final boolean border;
		/** Зажжённый динамит, в том числе пассажир: для порядка тиков важен и его транспорт. */
		final boolean tnt;
		/** Вагонетка-спавнер: с абсолютными координатами в данных спавна ({@link AreaSpawnerData}) — главному потоку. */
		final boolean spawner;
		/** Досаждатель ({@link Vex}): с далёкой точкой привязки ({@code boundOrigin} за замком 3×3) — главному потоку. */
		final boolean vex;
		/** Ячейка отчёта «по классу» для сущности без пассажиров; заводит главный поток при первой встрече. */
		MainReasons.Slot plain;

		Rule(String group, String name, boolean border, boolean tnt, boolean spawner, boolean vex) {
			this.group = group;
			this.name = name;
			this.border = border;
			this.tnt = tnt;
			this.spawner = spawner;
			this.vex = vex;
		}
	}

	static final ClassValue<Rule> RULES = new ClassValue<>() {
		@Override
		protected Rule computeValue(Class<?> type) {
			String name = type.getSimpleName();
			boolean tnt = PrimedTnt.class.isAssignableFrom(type);
			boolean border = ItemEntity.class.isAssignableFrom(type) || ExperienceOrb.class.isAssignableFrom(type)
				|| AbstractMinecart.class.isAssignableFrom(type) || AbstractBoat.class.isAssignableFrom(type)
				|| tnt;
			return new Rule(group(type), name.isEmpty() ? type.getName() : name, border, tnt,
				MinecartSpawner.class.isAssignableFrom(type), Vex.class.isAssignableFrom(type));
		}
	};

	static String group(Class<?> type) {
		if (ServerPlayer.class.isAssignableFrom(type)) return "игрок";
		if (Projectile.class.isAssignableFrom(type)) return "снаряд";
		// Вагонетки и лодки с 2026-11-29 идут в области (шаг 3), кроме двух вагонеток. Командная
		// исполняет любую команду. С динамитом: сила взрыва из NBT до 128 плюс скорость — взрыв дальше замка 3×3.
		if (MinecartCommandBlock.class.isAssignableFrom(type)) return "вагонетка";
		if (MinecartTNT.class.isAssignableFrom(type)) return "вагонетка";
		if (VehicleEntity.class.isAssignableFrom(type) && !AbstractMinecart.class.isAssignableFrom(type)
			&& !AbstractBoat.class.isAssignableFrom(type)) {
			return "транспорт";
		}
		// Шалкеры и сферы опыта с 2026-12-01 идут в области (шаг 2): сдвиг игрока открывшимся
		// шалкером — на барьере (AreaShulkerPushMixin), у сфер — полоса у границы, как у предметов (слияние через границу).
		if (EnderDragon.class.isAssignableFrom(type)) return "дракон";
		if (EnderDragonPart.class.isAssignableFrom(type)) return "часть дракона";
		// EndCrystal.tick() не зовёт super.tick() и вызывает applyEffectsFromBlocks() до handlePortal() в том же тике:
		// если кристалл попал в портал, portalProcess создаётся и тут же ведёт в другое измерение мимо раскладки по
		// e.portalProcess != null. Плюс в Энде кристалл может ставить огонь через setBlockAndUpdate.
		if (EndCrystal.class.isAssignableFrom(type)) return "кристалл Энда";
		if (FallingBlockEntity.class.isAssignableFrom(type)) return "падающий блок";
		// Динамит с 2026-11-29 идёт в области: взрыв дальше замка (сила из NBT) исполняет барьер (AreaExplosionMixin),
		// у границы области динамит держит главный поток — полоса шире на коробку взрыва.
		// На сервере Display.tick() почти пустой, но моды часто наследуют TextDisplay/Display для табличек и голограмм,
		// двигая их из tick() за игроком через границу замка 3×3 (например Nameplates).
		if (Display.class.isAssignableFrom(type)) return "дисплей";
		// Сторонние подклассы ванильных Entity с ванильным EntityType несут свой tick() — тоже на главный поток.
		if (!type.getName().startsWith("net.minecraft.")) return "не-ванильный класс";
		return null;
	}

	/** Правило по типу сущности: не-ванильный, из конфига или никакое ({@code kind == null}); {@code id} — для отчёта. */
}
