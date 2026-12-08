package pw.rozb.mc.threads.save;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InvRestoreCacheTest {
	/** Имитация неизменяемого {@code Snapshot} (identity-сравнение в кэше тегов). */
	record FakeSnapshot(String id, String note, int count) {
		static final Codec<FakeSnapshot> CODEC = RecordCodecBuilder.create(b -> b.group(
			Codec.STRING.fieldOf("id").forGetter(FakeSnapshot::id),
			Codec.STRING.fieldOf("note").forGetter(FakeSnapshot::note),
			Codec.INT.fieldOf("count").forGetter(FakeSnapshot::count)
		).apply(b, FakeSnapshot::new));
	}

	/** Имитация {@code PlayerSnapshotStorage} с изменяемым списком {@code snapshots}. */
	record FakeStorageData(int format, List<FakeSnapshot> snapshots) {
		static final Codec<FakeStorageData> CODEC = RecordCodecBuilder.create(b -> b.group(
			Codec.INT.fieldOf("format_version").forGetter(FakeStorageData::format),
			FakeSnapshot.CODEC.listOf().fieldOf("snapshots").orElse(List.of()).forGetter(FakeStorageData::snapshots)
		).apply(b, (f, l) -> new FakeStorageData(f, new ArrayList<>(l))));
	}

	private static final class CountingSnapCodec {
		int encodes;
		boolean failNext;

		Codec<Object> codec() {
			return Codec.of(
				new com.mojang.serialization.Encoder<>() {
					@Override
					public <T> DataResult<T> encode(Object input, DynamicOps<T> ops, T prefix) {
						encodes++;
						if (failNext) {
							failNext = false;
							return DataResult.error(() -> "forced error");
						}
						return FakeSnapshot.CODEC.encode((FakeSnapshot) input, ops, prefix);
					}
				},
				new com.mojang.serialization.Decoder<>() {
					@Override
					public <T> DataResult<Pair<Object, T>> decode(DynamicOps<T> ops, T input) {
						return FakeSnapshot.CODEC.decode(ops, input).map(p -> Pair.of(p.getFirst(), p.getSecond()));
					}
				}
			);
		}
	}

	private static final class TestBinding implements InvRestoreCache.Binding {
		final Object targetStorage = new Object();
		final Path root;
		final CountingSnapCodec snapCodec = new CountingSnapCodec();
		final Codec<Object> rootCodec;

		TestBinding(Path root) {
			this.root = root;
			this.rootCodec = Codec.of(
				new com.mojang.serialization.Encoder<>() {
					@Override
					public <T> DataResult<T> encode(Object input, DynamicOps<T> ops, T prefix) {
						return FakeStorageData.CODEC.encode((FakeStorageData) input, ops, prefix);
					}
				},
				new com.mojang.serialization.Decoder<>() {
					@Override
					public <T> DataResult<Pair<Object, T>> decode(DynamicOps<T> ops, T input) {
						return FakeStorageData.CODEC.decode(ops, input).map(p -> Pair.of(p.getFirst(), p.getSecond()));
					}
				}
			);
		}

		@Override
		public boolean requiresServer() {
			return false;
		}

		@Override
		public boolean matchesStorage(Object storage) {
			return storage == targetStorage;
		}

		@Override
		public boolean isExpectedData(Object settings) {
			return settings instanceof FakeStorageData;
		}

		@Override
		public int format(Object settings) {
			return ((FakeStorageData) settings).format();
		}

		@Override
		public List<?> snapshots(Object settings) {
			return ((FakeStorageData) settings).snapshots();
		}

		@Override
		public Codec<Object> storageCodec(Object storage) {
			return rootCodec;
		}

		@Override
		public Codec<Object> snapshotCodec() {
			return snapCodec.codec();
		}

		@Override
		public Path fileFor(MinecraftServer server, UUID uuid) {
			return root.resolve(uuid.toString()).resolve("invrestore.dat");
		}

		@Override
		public DynamicOps<Tag> nbtOps(MinecraftServer server) {
			return NbtOps.INSTANCE;
		}
	}

	@AfterEach
	void tearDown() {
		InvRestoreCache.resetForTest();
	}

	private static FakeStorageData readVanilla(Path file) throws Exception {
		CompoundTag nbt = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
		return FakeStorageData.CODEC.decode(NbtOps.INSTANCE, nbt).getOrThrow().getFirst();
	}

	private static void writeVanilla(Path file, FakeStorageData data) throws Exception {
		Files.createDirectories(file.getParent());
		CompoundTag tag = (CompoundTag) FakeStorageData.CODEC.encodeStart(NbtOps.INSTANCE, data).getOrThrow();
		NbtIo.writeCompressed(tag, file);
	}

	@Test
	void fullCycleSkipsCleanReusesTagsAndWritesCompatibleNbt(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		Path file = b.fileFor(null, uuid);

		List<FakeSnapshot> initial = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			initial.add(new FakeSnapshot("id-" + i, "note-" + i, i));
		}
		writeVanilla(file, new FakeStorageData(2, initial));

		InvRestoreCache.LoadResult loadedRes = InvRestoreCache.tryLoad(b.targetStorage, null, uuid);
		assertNotNull(loadedRes);
		FakeStorageData data = (FakeStorageData) loadedRes.value();
		assertNotNull(data);
		assertEquals(20, data.snapshots().size());
		assertEquals(1, InvRestoreCache.snapshot().loads());
		assertEquals(0, b.snapCodec.encodes);

		// Повторный автосейв без новых снапшотов полностью пропускается
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.Snapshot s1 = InvRestoreCache.snapshot();
		assertEquals(1, s1.skippedClean());
		assertEquals(0, s1.savedAsync());
		assertEquals(0, b.snapCodec.encodes);

		// Добавлен 1 новый снапшот: через Codec проходит только он, старые 20 берутся из кэша тегов
		FakeSnapshot added = new FakeSnapshot("id-20", "new-snap", 42);
		data.snapshots().add(added);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		InvRestoreCache.Snapshot s2 = InvRestoreCache.snapshot();
		assertEquals(1, s2.savedAsync());
		assertEquals(1, s2.encodedNew());
		assertEquals(20, s2.reusedTags());
		assertEquals(1, b.snapCodec.encodes);
		assertEquals(0, s2.ioErrors());

		FakeStorageData onDisk = readVanilla(file);
		assertEquals(2, onDisk.format());
		assertEquals(data.snapshots(), onDisk.snapshots());

		// Следующий автосейв без новых изменений снова пропускается
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		assertEquals(2, InvRestoreCache.snapshot().skippedClean());
		assertEquals(1, InvRestoreCache.snapshot().savedAsync());
	}

	@Test
	void coalescesRapidSavesAndLoadWaitsForPendingIo(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		FakeStorageData data = new FakeStorageData(2, new ArrayList<>());

		for (int i = 0; i < 15; i++) {
			data.snapshots().add(new FakeSnapshot("s-" + i, "burst", i));
			assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		}

		// tryLoad обязан дождаться фоновой записи и прочитать все 15 снапшотов
		InvRestoreCache.LoadResult loadedRes = InvRestoreCache.tryLoad(b.targetStorage, null, uuid);
		assertNotNull(loadedRes);
		FakeStorageData loaded = (FakeStorageData) loadedRes.value();
		assertNotNull(loaded);
		assertEquals(15, loaded.snapshots().size());
		assertEquals("s-14", loaded.snapshots().get(14).id());
		assertEquals(0, InvRestoreCache.snapshot().ioErrors());
	}

	@Test
	void missingFileReturnsEmptyLoadResultAndFirstSaveCreatesFile(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();

		InvRestoreCache.LoadResult res = InvRestoreCache.tryLoad(b.targetStorage, null, uuid);
		assertNotNull(res);
		assertNull(res.value());
		assertEquals(0, InvRestoreCache.snapshot().loads());

		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("a", "join", 1))));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		assertTrue(Files.exists(b.fileFor(null, uuid)));
		assertEquals(1, readVanilla(b.fileFor(null, uuid)).snapshots().size());
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		assertEquals(1, InvRestoreCache.snapshot().skippedClean());
	}

	@Test
	void nullSettingsAndForeignStorageDelegateToOriginal(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		Object otherStorage = new Object();

		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("x", "y", 1))));
		assertNull(InvRestoreCache.tryLoad(otherStorage, null, uuid));
		assertNull(InvRestoreCache.trySave(otherStorage, null, uuid, data));

		// Фоновая запись для нашего storage должна завершиться к моменту возврата из null-удаления
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		assertNull(InvRestoreCache.trySave(b.targetStorage, null, uuid, null));
		assertTrue(Files.exists(b.fileFor(null, uuid)));
	}

	@Test
	void listShrinkRebuildsTagMapAndDropsRemovedItems(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();

		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(
			new FakeSnapshot("1", "one", 1),
			new FakeSnapshot("2", "two", 2),
			new FakeSnapshot("3", "three", 3)
		)));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		data.snapshots().remove(0);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		FakeStorageData onDisk = readVanilla(b.fileFor(null, uuid));
		assertEquals(List.of("2", "3"), onDisk.snapshots().stream().map(FakeSnapshot::id).toList());
		assertEquals(3, b.snapCodec.encodes);
	}

	@Test
	void encodeErrorFallsBackWithoutMarkingClean(@TempDir Path dir) {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();

		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("bad", "err", 1))));
		b.snapCodec.failNext = true;
		assertNull(InvRestoreCache.trySave(b.targetStorage, null, uuid, data));

		// После сбоя следующий trySave не должен скипнуться и должен успешно дописать
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertTrue(Files.exists(b.fileFor(null, uuid)));
	}

	@Test
	void ioErrorResetsCleanFlagSoNextSaveRetries(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		Path file = b.fileFor(null, uuid);
		// Создаём каталог на месте целевого файла, чтобы atomic move упал с ошибкой I/O
		Files.createDirectories(file);

		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("retry", "io", 5))));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(1, InvRestoreCache.snapshot().ioErrors());

		// Убираем препятствие и убеждаемся, что повторный trySave не пропущен
		Files.delete(file);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(0, InvRestoreCache.snapshot().skippedClean());
		assertEquals(2, InvRestoreCache.snapshot().savedAsync());
		assertTrue(Files.isRegularFile(file));
		assertEquals("retry", readVanilla(file).snapshots().get(0).id());
	}

	@Test
	void flushAndShutdownDrainsQueueAndSubsequentSavesWriteSynchronously(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();

		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("f1", "flush", 1))));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.flushAndShutdown();
		assertEquals("f1", readVanilla(b.fileFor(null, uuid)).snapshots().get(0).id());

		data.snapshots().add(new FakeSnapshot("f2", "sync-after-stop", 2));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		assertEquals(2, readVanilla(b.fileFor(null, uuid)).snapshots().size());
	}
}
