package pw.rozb.mc.threads.ledger;

import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LedgerOptimTest {
	private record FakeAction(String identifier, Identifier world, Identifier obj, Identifier oldObj,
			String sourceName, String playerName) {
	}

	public static final class FakeSqliteDataSource {
		String synchronous;
		int cacheSize;
		String tempStore;
		int busyTimeout;

		public void setSynchronous(String v) {
			this.synchronous = v;
		}

		public void setCacheSize(int v) {
			this.cacheSize = v;
		}

		public void setTempStore(String v) {
			this.tempStore = v;
		}

		public void setBusyTimeout(int v) {
			this.busyTimeout = v;
		}
	}

	private static final LedgerOptim.ActionReader FAKE_READER = new LedgerOptim.ActionReader() {
		@Override
		public String identifier(Object action) {
			return ((FakeAction) action).identifier();
		}

		@Override
		public Identifier world(Object action) {
			return ((FakeAction) action).world();
		}

		@Override
		public Identifier objectId(Object action) {
			return ((FakeAction) action).obj();
		}

		@Override
		public Identifier oldObjectId(Object action) {
			return ((FakeAction) action).oldObj();
		}

		@Override
		public String sourceName(Object action) {
			return ((FakeAction) action).sourceName();
		}

		@Override
		public String playerName(Object action) {
			return ((FakeAction) action).playerName();
		}
	};

	@AfterEach
	void tearDown() {
		LedgerOptim.resetForTest();
	}

	@Test
	void blockStateCacheSkipsDefaultAndReusesNonDefaultCopy() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		LedgerOptim.configureForTest(() -> LedgerOptim.Blacklist.EMPTY, FAKE_READER, true);

		assertNull(LedgerOptim.blockStateProperties(null));
		assertNull(LedgerOptim.blockStateProperties(Blocks.AIR.defaultBlockState()));
		assertNull(LedgerOptim.blockStateProperties(Blocks.STONE.defaultBlockState()));
		assertEquals(3, LedgerOptim.snapshot().blockStateDefaults());

		BlockState litFurnace = Blocks.FURNACE.defaultBlockState().setValue(FurnaceBlock.LIT, true);
		CompoundTag first = LedgerOptim.blockStateProperties(litFurnace);
		assertNotNull(first);
		assertEquals("true", first.getString("lit").orElse(""));
		assertEquals(1, LedgerOptim.snapshot().blockStateMisses());
		assertEquals(0, LedgerOptim.snapshot().blockStateHits());

		CompoundTag second = LedgerOptim.blockStateProperties(litFurnace);
		assertNotNull(second);
		assertEquals(first, second);
		assertNotSame(first, second);
		assertEquals(1, LedgerOptim.snapshot().blockStateHits());
	}

	@Test
	void emptyBlacklistTakesFastPathWithoutReadingActionFields() {
		AtomicInteger readerCalls = new AtomicInteger();
		LedgerOptim.ActionReader countingReader = new LedgerOptim.ActionReader() {
			@Override public String identifier(Object a) { readerCalls.incrementAndGet(); return ""; }
			@Override public Identifier world(Object a) { readerCalls.incrementAndGet(); return null; }
			@Override public Identifier objectId(Object a) { readerCalls.incrementAndGet(); return null; }
			@Override public Identifier oldObjectId(Object a) { readerCalls.incrementAndGet(); return null; }
			@Override public String sourceName(Object a) { readerCalls.incrementAndGet(); return ""; }
			@Override public String playerName(Object a) { readerCalls.incrementAndGet(); return null; }
		};
		LedgerOptim.configureForTest(() -> LedgerOptim.Blacklist.EMPTY, countingReader, true);

		assertEquals(Boolean.FALSE, LedgerOptim.checkActionBlacklisted(new Object()));
		assertEquals(1, LedgerOptim.snapshot().queueBlacklistChecks());
		assertEquals(0, readerCalls.get());
	}

	@Test
	void blacklistMatchesAllDimensionsAndPlayerAtSyntax() {
		Identifier overworld = Identifier.withDefaultNamespace("overworld");
		Identifier nether = Identifier.withDefaultNamespace("the_nether");
		Identifier stone = Identifier.withDefaultNamespace("stone");
		Identifier dirt = Identifier.withDefaultNamespace("dirt");
		Identifier grass = Identifier.withDefaultNamespace("grass_block");

		LedgerOptim.Blacklist bl = LedgerOptim.Blacklist.of(
			List.of("entity-kill"),
			List.of(stone),
			List.of("decay", "@BadBot"),
			List.of(nether)
		);
		LedgerOptim.configureForTest(() -> bl, FAKE_READER, true);

		// Должно пропускаться: type, obj, oldObj, source, @player, world
		assertEquals(Boolean.TRUE, LedgerOptim.checkActionBlacklisted(
			new FakeAction("entity-kill", overworld, grass, dirt, "player", "Steve")));
		assertEquals(Boolean.TRUE, LedgerOptim.checkActionBlacklisted(
			new FakeAction("block-break", overworld, stone, dirt, "player", "Steve")));
		assertEquals(Boolean.TRUE, LedgerOptim.checkActionBlacklisted(
			new FakeAction("block-break", overworld, dirt, stone, "player", "Steve")));
		assertEquals(Boolean.TRUE, LedgerOptim.checkActionBlacklisted(
			new FakeAction("block-break", overworld, grass, dirt, "decay", null)));
		assertEquals(Boolean.TRUE, LedgerOptim.checkActionBlacklisted(
			new FakeAction("block-place", overworld, grass, dirt, "player", "BadBot")));
		assertEquals(Boolean.TRUE, LedgerOptim.checkActionBlacklisted(
			new FakeAction("block-place", nether, grass, dirt, "player", "Steve")));

		// Не должно пропускаться
		assertEquals(Boolean.FALSE, LedgerOptim.checkActionBlacklisted(
			new FakeAction("block-place", overworld, grass, dirt, "player", "Steve")));
		assertEquals(Boolean.FALSE, LedgerOptim.checkActionBlacklisted(
			new FakeAction("block-place", overworld, grass, dirt, "BadBot", null)));
	}

	@Test
	void tuneSqliteAppliesExpectedPragmasReflectively() {
		FakeSqliteDataSource fake = new FakeSqliteDataSource();
		assertTrue(LedgerOptim.tuneSqliteReflective(fake));
		assertEquals("NORMAL", fake.synchronous);
		assertEquals(-32768, fake.cacheSize);
		assertEquals("MEMORY", fake.tempStore);
		assertEquals(5000, fake.busyTimeout);

		// Чужой DataSource через tuneSqliteDataSource не трогается
		FakeSqliteDataSource untouched = new FakeSqliteDataSource();
		LedgerOptim.configure(true, true);
		LedgerOptim.tuneSqliteDataSource(untouched);
		assertNull(untouched.synchronous);
		assertFalse(LedgerOptim.snapshot().sqliteTuned());
	}
}
