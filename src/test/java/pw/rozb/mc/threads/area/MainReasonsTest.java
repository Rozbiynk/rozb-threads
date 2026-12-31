package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainReasonsTest {
	private static final long MS = 1_000_000L;

	@Test
	void sameReasonSameSlot() {
		MainReasons r = new MainReasons();
		MainReasons.Slot a = r.slot(MainReasons.Kind.CLASS, "предмет", "ItemEntity", null);
		// другие экземпляры строк с тем же текстом — та же ячейка
		assertSame(a, r.slot(MainReasons.Kind.CLASS, new String("предмет"), new String("ItemEntity"), null));
		assertNotSame(a, r.slot(MainReasons.Kind.CLASS, "предмет", "ItemEntity", "Zombie"));
		assertNotSame(a, r.slot(MainReasons.Kind.FAST, "предмет", "ItemEntity", null));
		assertNotSame(r.slot(MainReasons.Kind.PORTAL, "Zombie"), r.slot(MainReasons.Kind.FAST, "Zombie"));
		assertSame(r.slot(MainReasons.Kind.PORTAL, "Zombie"), r.slot(MainReasons.Kind.PORTAL, "Zombie", null, null));
	}

	@Test
	void labels() {
		MainReasons r = new MainReasons();
		assertEquals("вагонетка MinecartHopper", r.slot(MainReasons.Kind.CLASS, "вагонетка", "MinecartHopper", null).label());
		assertEquals("вагонетка Minecart с пассажиром Shulker", r.slot(MainReasons.Kind.CLASS, "вагонетка", "Minecart", "Shulker").label());
		assertEquals("пассажир Villager в Boat", r.slot(MainReasons.Kind.PASSENGER, "Villager", "Boat", null).label());
		assertEquals("пассажир Villager", r.slot(MainReasons.Kind.PASSENGER, "Villager").label());
		assertEquals("перенесена Wolf", r.slot(MainReasons.Kind.MOVED, "Wolf").label());
		assertEquals("транспорт Minecart с перенесённым пассажиром Villager",
			r.slot(MainReasons.Kind.MOVED, "Minecart", "Villager", null).label());
		assertEquals("портал Zombie", r.slot(MainReasons.Kind.PORTAL, "Zombie").label());
		assertEquals("не-ванильный polymer:thing", r.slot(MainReasons.Kind.FOREIGN, "polymer:thing").label());
		assertEquals("из конфига minecraft:villager", r.slot(MainReasons.Kind.CONFIG, "minecraft:villager").label());
		assertEquals("транспорт игрока Horse", r.slot(MainReasons.Kind.PLAYER_VEHICLE, "Horse").label());
		assertEquals("быстрая Creeper", r.slot(MainReasons.Kind.FAST, "Creeper").label());
		assertEquals("порядок TNT PrimedTnt", r.slot(MainReasons.Kind.TNT_ORDER, "PrimedTnt").label());
		assertEquals("порядок TNT ItemEntity", r.slot(MainReasons.Kind.TNT_ORDER, "ItemEntity").label());
		assertEquals("отложена из области Cow", r.slot(MainReasons.Kind.DEFERRED, "Cow").label());
	}

	@Test
	void sortedByTimeThenCount() {
		MainReasons r = new MainReasons();
		MainReasons.Slot items = r.slot(MainReasons.Kind.CLASS, "предмет", "ItemEntity", null);
		MainReasons.Slot bots = r.slot(MainReasons.Kind.CLASS, "игрок", "EntityPlayerMPFake", null);
		MainReasons.Slot riders = r.slot(MainReasons.Kind.PASSENGER, "Villager", "Minecart", null);
		MainReasons.Slot orbs = r.slot(MainReasons.Kind.CLASS, "сфера опыта", "ExperienceOrb", null);
		r.slot(MainReasons.Kind.PORTAL, "Zombie"); // пустая ячейка в отчёт не идёт
		for (int i = 0; i < 300; i++) items.add(1000);
		for (int i = 0; i < 50; i++) bots.add(11_000);
		for (int i = 0; i < 20; i++) riders.add(0);
		for (int i = 0; i < 40; i++) orbs.add(0);
		assertEquals(410, r.count());
		List<MainReasons.Slot> s = r.sorted();
		assertEquals(List.of(bots, items, orbs, riders), s);
		assertEquals(550_000, bots.nanos());
		assertEquals(300, items.count());
	}

	@Test
	void lineHasTopRestTotalAndKinds() {
		Locale was = Locale.getDefault();
		Locale.setDefault(Locale.ROOT);
		try {
			MainReasons r = new MainReasons();
			assertNull(r.line(1200, 5));
			// за 100 тиков: 5000 предметов на 40 мс, 2000 пассажиров на 1 мс, 100 быстрых на 2 мс, 100 в портале на 0,5 мс
			MainReasons.Slot items = r.slot(MainReasons.Kind.CLASS, "предмет", "ItemEntity", null);
			for (int i = 0; i < 5000; i++) items.add(40 * MS / 5000);
			MainReasons.Slot riders = r.slot(MainReasons.Kind.PASSENGER, "Villager", "Minecart", null);
			for (int i = 0; i < 2000; i++) riders.add(MS / 2000);
			MainReasons.Slot fast = r.slot(MainReasons.Kind.FAST, "Creeper");
			for (int i = 0; i < 100; i++) fast.add(2 * MS / 100);
			MainReasons.Slot portal = r.slot(MainReasons.Kind.PORTAL, "Zombie");
			for (int i = 0; i < 100; i++) portal.add(MS / 200);
			String line = r.line(100, 2);
			assertEquals("Сущности главного потока по причинам за 100 тиков миров (на тик: штук / мс): "
				+ "предмет ItemEntity 50.0 / 0.400; быстрая Creeper 1.0 / 0.020; прочее (причин: 2) 21.0 / 0.015; "
				+ "всего 72.0 / 0.435; по видам: по классу 50.0 / 0.400, пассажир 20.0 / 0.010, портал 1.0 / 0.005, "
				+ "быстрая 1.0 / 0.020", line);
			// всё помещается — записи «прочее» нет
			assertFalse(r.line(100, 10).contains("прочее"));
			assertTrue(r.line(100, 10).contains("пассажир Villager в Minecart 20.0 / 0.010; портал Zombie 1.0 / 0.005; всего"));
		} finally {
			Locale.setDefault(was);
		}
	}

	@Test
	void resetKeepsSlots() {
		MainReasons r = new MainReasons();
		MainReasons.Slot a = r.slot(MainReasons.Kind.FAST, "Creeper");
		a.add(5);
		r.reset();
		assertEquals(0, r.count());
		assertNull(r.line(10, 5));
		assertTrue(r.sorted().isEmpty());
		// ячейка та же: её держит правило класса у вызывающего
		assertSame(a, r.slot(MainReasons.Kind.FAST, "Creeper"));
		a.add(7);
		assertEquals(1, a.count());
		assertEquals(7, a.nanos());
		assertEquals(1, r.sorted().size());
	}

	@Test
	void zeroTicksDoesNotDivideByZero() {
		MainReasons r = new MainReasons();
		r.slot(MainReasons.Kind.FAST, "Creeper").add(MS);
		assertTrue(r.line(0, 5).startsWith("Сущности главного потока по причинам за 0 тиков миров"));
	}

	@Test
	void debugFallbacksFilterCheapAndIncludeMsPerTick() {
		MainReasons r = new MainReasons();
		// Штатный переход динамита через границу даже при дорогом тике не отправляется как отказ.
		r.slot(MainReasons.Kind.TNT_ORDER, "PrimedTnt").add(600 * MS);
		// дешёвый портал: 1000 сущность-тиков за 600 тиков, но суммарно всего 10 мс (0.017 мс/тик < 0.2) — отсеивается
		MainReasons.Slot portal = r.slot(MainReasons.Kind.PORTAL, "MinecartFurnace");
		for (int i = 0; i < 1000; i++) portal.add(10_000L);
		// дорогой fast: 600 тиков, 300 мс (0.5 мс/тик >= 0.2) — проходит с мс/тик в сообщении
		MainReasons.Slot fast = r.slot(MainReasons.Kind.FAST, "Creeper");
		for (int i = 0; i < 120; i++) fast.add(2_500_000L);
		java.util.List<String> msgs = new java.util.ArrayList<>();
		java.util.List<Long> counts = new java.util.ArrayList<>();
		AreaEntities.collectDebugFallbacks(r, 600, (m, c) -> {
			msgs.add(m);
			counts.add(c);
		});
		assertEquals(List.of("быстрая (0.5 мс/тик): быстрая Creeper"), msgs);
		assertEquals(List.of(120L), counts);
	}

	@Test
	void vexBoundInsideLockChecks3x3AreaWithRadius7() {
		// область (0, 0) при areaSize=8: чанки [0..7], замок 3×3: [-8..15], т. е. блоки [-128..255]
		assertTrue(AreaEntities.vexBoundInsideLock(2, 2, 0, 0, 8));
		assertTrue(AreaEntities.vexBoundInsideLock(2, 2, 248, 248, 8)); // 248 + 7 = 255 -> чанк 15, в замке
		assertFalse(AreaEntities.vexBoundInsideLock(2, 2, 249, 248, 8)); // 249 + 7 = 256 -> чанк 16, за замком
		assertTrue(AreaEntities.vexBoundInsideLock(2, 2, -121, -121, 8)); // -121 - 7 = -128 -> чанк -8, в замке
		assertFalse(AreaEntities.vexBoundInsideLock(2, 2, -122, -121, 8)); // -122 - 7 = -129 -> чанк -9, за замком
		// через портал / далеко: точно вне замка
		assertFalse(AreaEntities.vexBoundInsideLock(0, 0, 1000, -1000, 8));
	}

	private abstract static class FakeTextDisplay extends net.minecraft.world.entity.Display.TextDisplay {
		FakeTextDisplay() {
			super(null, null);
		}
	}

	private abstract static class FakeArmorStand extends net.minecraft.world.entity.decoration.ArmorStand {
		FakeArmorStand() {
			super(null, null);
		}
	}

	private abstract static class FakePlayer extends net.minecraft.server.level.ServerPlayer {
		FakePlayer() {
			super(null, null, null, null);
		}
	}

	@Test
	void displayAndForeignSubclassesGoToMainThread() {
		assertEquals("дисплей", EntityClassRules.group(net.minecraft.world.entity.Display.TextDisplay.class));
		assertEquals("дисплей", EntityClassRules.group(net.minecraft.world.entity.Display.ItemDisplay.class));
		assertEquals("дисплей", EntityClassRules.group(net.minecraft.world.entity.Display.BlockDisplay.class));
		assertEquals("дисплей", EntityClassRules.group(FakeTextDisplay.class));
		assertEquals("не-ванильный класс", EntityClassRules.group(FakeArmorStand.class));
		// подкласс ServerPlayer (например Carpet bot) остаётся в группе "игрок"
		assertEquals("игрок", EntityClassRules.group(net.minecraft.server.level.ServerPlayer.class));
		assertEquals("игрок", EntityClassRules.group(FakePlayer.class));
		// обычная ванильная сущность идёт в область
		assertNull(EntityClassRules.group(net.minecraft.world.entity.decoration.ArmorStand.class));
	}

	@Test
	void endCrystalGoesToMainThread() {
		assertEquals("кристалл Энда", EntityClassRules.group(net.minecraft.world.entity.boss.enderdragon.EndCrystal.class));
	}

	@Test
	void primedTntCanTickInAreaButTntCartKeepsItsOwnRule() {
		var tnt = EntityClassRules.RULES.get(net.minecraft.world.entity.item.PrimedTnt.class);
		assertTrue(tnt.tnt);
		assertTrue(tnt.border);
		assertNull(tnt.group);
		var cart = EntityClassRules.RULES.get(net.minecraft.world.entity.vehicle.minecart.MinecartTNT.class);
		assertFalse(cart.tnt);
		assertEquals("вагонетка", cart.group);
	}
}
