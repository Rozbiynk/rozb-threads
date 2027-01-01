package pw.rozb.mc.threads.save;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
		Error errorOnEncode;
		Error errorOnDecode;

		Codec<Object> codec() {
			return Codec.of(
				new com.mojang.serialization.Encoder<>() {
					@Override
					public <T> DataResult<T> encode(Object input, DynamicOps<T> ops, T prefix) {
						encodes++;
						if (errorOnEncode != null) {
							Error err = errorOnEncode;
							errorOnEncode = null;
							throw err;
						}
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
						if (errorOnDecode != null) {
							Error err = errorOnDecode;
							errorOnDecode = null;
							throw err;
						}
						return FakeSnapshot.CODEC.decode(ops, input).map(p -> Pair.of(p.getFirst(), p.getSecond()));
					}
				}
			);
		}
	}

	private static class TestBinding implements InvRestoreCache.Binding {
		final Object targetStorage = new Object();
		final Path root;
		final CountingSnapCodec snapCodec = new CountingSnapCodec();
		final Codec<Object> rootCodec;
		boolean cacheAllowed = true;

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
						if (snapCodec.errorOnDecode != null) {
							Error err = snapCodec.errorOnDecode;
							snapCodec.errorOnDecode = null;
							throw err;
						}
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
		public Object snapshotKey(Object snapshot) {
			return snapshot instanceof FakeSnapshot s ? s.id() : null;
		}

		@Override
		public boolean shouldCachePlayer(MinecraftServer server, UUID uuid) {
			return cacheAllowed;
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
		assertEquals(5, b.snapCodec.encodes);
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

	@Test
	void streamingWriteMatchesVanillaNbtForEmptySingleAndManySnapshots(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);

		for (int count : new int[] { 0, 1, 20 }) {
			UUID uuid = UUID.randomUUID();
			List<FakeSnapshot> list = new ArrayList<>();
			for (int i = 0; i < count; i++) {
				list.add(new FakeSnapshot("id-" + i, "Кириллица 🚀 шалкер #" + i + " " + "x".repeat(i * 5), i * 17));
			}
			FakeStorageData data = new FakeStorageData(2, list);
			assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
			InvRestoreCache.awaitUuid(uuid);

			Path asyncFile = b.fileFor(null, uuid);
			Path vanillaFile = dir.resolve("vanilla-" + count + ".dat");
			writeVanilla(vanillaFile, data);

			CompoundTag asyncNbt = NbtIo.readCompressed(asyncFile, NbtAccounter.unlimitedHeap());
			CompoundTag vanillaNbt = NbtIo.readCompressed(vanillaFile, NbtAccounter.unlimitedHeap());
			assertEquals(vanillaNbt, asyncNbt, "NBT mismatch for count=" + count);
		}
	}

	@Test
	void evictsByTotalMemoryBudgetAndKeepsDirtySkip(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		InvRestoreCache.setLimitsForTest(450L, 400L);

		List<UUID> uuids = new ArrayList<>();
		List<FakeStorageData> datas = new ArrayList<>();
		for (int p = 0; p < 3; p++) {
			UUID uuid = UUID.randomUUID();
			List<FakeSnapshot> snaps = new ArrayList<>();
			for (int i = 0; i < 30; i++) {
				snaps.add(new FakeSnapshot("p" + p + "-s" + i,
					"note-" + p + "-" + i + "-" + UUID.nameUUIDFromBytes((p + ":" + i).getBytes()), i));
			}
			FakeStorageData data = new FakeStorageData(2, snaps);
			assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
			InvRestoreCache.awaitUuid(uuid);
			uuids.add(uuid);
			datas.add(data);
		}

		// Убеждаемся, что при чанковом сжатии 3 игрока гарантированно превысили 450 B, но поодиночке влезают в 400 B:
		// если нужно — снижаем лимит, здесь 3 чанка ~180 B каждый = ~540 B > 450 B.
		InvRestoreCache.Snapshot snap = InvRestoreCache.snapshot();
		assertTrue(snap.cachedBytes() <= 450L, "cachedBytes=" + snap.cachedBytes());
		assertTrue(snap.evictions() > 0, "expected evictions > 0, cachedBytes=" + snap.cachedBytes());

		// Даже у выселенного первого игрока повторный save без изменений всё равно скипается и файл на диске валиден
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuids.get(0), datas.get(0)));
		assertEquals(1, InvRestoreCache.snapshot().skippedClean());
		assertEquals(30, readVanilla(b.fileFor(null, uuids.get(0))).snapshots().size());

		// После добавления нового снапшота выселенный игрок корректно перекодируется и записывается на диск
		datas.get(0).snapshots().add(new FakeSnapshot("p0-extra", "new", 99));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuids.get(0), datas.get(0)));
		InvRestoreCache.awaitUuid(uuids.get(0));
		assertEquals(31, readVanilla(b.fileFor(null, uuids.get(0))).snapshots().size());
		assertTrue(InvRestoreCache.snapshot().cachedBytes() <= 450L);
	}

	@Test
	void oversizedPlayerSkipsByteCacheButStillSkipsCleanAndWritesAsync(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		InvRestoreCache.setLimitsForTest(1024L * 1024L, 120L);
		UUID uuid = UUID.randomUUID();

		List<FakeSnapshot> snaps = new ArrayList<>();
		for (int i = 0; i < 15; i++) {
			snaps.add(new FakeSnapshot("big-" + i, "long-payload-" + i + "-" + "qrst".repeat(15), i));
		}
		FakeStorageData data = new FakeStorageData(2, snaps);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		InvRestoreCache.Snapshot s1 = InvRestoreCache.snapshot();
		assertEquals(0L, s1.cachedBytes());
		assertTrue(s1.evictions() > 0);
		assertEquals(1, s1.savedAsync());
		assertEquals(15, readVanilla(b.fileFor(null, uuid)).snapshots().size());

		// Dirty-пропуск работает даже когда байтовый кэш игрока отключён по лимиту
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		assertEquals(1, InvRestoreCache.snapshot().skippedClean());
		assertEquals(1, InvRestoreCache.snapshot().savedAsync());
	}

	@Test
	void onPlayerRemovedEvictsBytesImmediately(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();

		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(
			new FakeSnapshot("a", "first-" + "xyz".repeat(20), 1),
			new FakeSnapshot("b", "second-" + "uvw".repeat(20), 2)
		)));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertTrue(InvRestoreCache.snapshot().cachedBytes() > 0L);

		InvRestoreCache.onPlayerRemoved(uuid);
		assertEquals(0L, InvRestoreCache.snapshot().cachedBytes());
		assertEquals(0L, InvRestoreCache.snapshot().evictions());
		assertEquals(2, readVanilla(b.fileFor(null, uuid)).snapshots().size());
	}

	@Test
	void errorIsNotSwallowedOnLoadOrSave(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("e1", "err", 1))));
		writeVanilla(b.fileFor(null, uuid), data);

		b.snapCodec.errorOnDecode = new OutOfMemoryError("simulated load oom");
		assertThrows(OutOfMemoryError.class, () -> InvRestoreCache.tryLoad(b.targetStorage, null, uuid));

		b.snapCodec.errorOnEncode = new AssertionError("simulated save error");
		assertThrows(AssertionError.class, () -> InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
	}

	@Test
	void chunkedCompressionHandlesThousandsOfSnapshotsCompactlyAndReusesPrefix(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		Path file = b.fileFor(null, uuid);

		List<FakeSnapshot> initial = new ArrayList<>(2000);
		for (int i = 0; i < 2000; i++) {
			initial.add(new FakeSnapshot("c-" + i, "inventory-payload-" + (i % 10) + "-" + "abcd".repeat(12), i));
		}
		writeVanilla(file, new FakeStorageData(2, initial));

		InvRestoreCache.LoadResult res = InvRestoreCache.tryLoad(b.targetStorage, null, uuid);
		assertNotNull(res);
		FakeStorageData data = (FakeStorageData) res.value();
		assertNotNull(data);

		long cachedAfterLoad = InvRestoreCache.snapshot().cachedBytes();
		assertEquals(0L, cachedAfterLoad, "tryLoad must not synchronously compress chunks on main thread");
		assertEquals(0L, InvRestoreCache.snapshot().evictions());

		data.snapshots().add(new FakeSnapshot("c-2000", "added-tail", 2000));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		InvRestoreCache.Snapshot s = InvRestoreCache.snapshot();
		assertEquals(1L, s.encodedNew());
		assertEquals(2000L, s.reusedTags());
		assertEquals(1, b.snapCodec.encodes);
		assertEquals(0L, s.evictions());

		FakeStorageData onDisk = readVanilla(file);
		assertEquals(2001, onDisk.snapshots().size());
		assertEquals("c-0", onDisk.snapshots().get(0).id());
		assertEquals("c-2000", onDisk.snapshots().get(2000).id());
	}

	@Test
	void freshSaveChunkedCompressionHandlesThousandsOfSnapshotsCompactly(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		Path file = b.fileFor(null, uuid);

		List<FakeSnapshot> initial = new ArrayList<>(2000);
		for (int i = 0; i < 2000; i++) {
			initial.add(new FakeSnapshot("c-" + i, "inventory-payload-" + (i % 10) + "-" + "abcd".repeat(12), i));
		}
		FakeStorageData data = new FakeStorageData(2, initial);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		long cachedBytes = InvRestoreCache.snapshot().cachedBytes();
		assertTrue(cachedBytes > 0L && cachedBytes < 128L * 1024L, "expected compact chunks, got " + cachedBytes);
		assertEquals(0L, InvRestoreCache.snapshot().evictions());
		assertEquals(2000, readVanilla(file).snapshots().size());
	}

	@Test
	void offlineLoadAndSaveDoNotPopulateCache(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		Path file = b.fileFor(null, uuid);

		List<FakeSnapshot> initial = new ArrayList<>();
		for (int i = 0; i < 25; i++) {
			initial.add(new FakeSnapshot("off-" + i, "offline-note-" + i, i));
		}
		writeVanilla(file, new FakeStorageData(2, initial));

		b.cacheAllowed = false;
		InvRestoreCache.LoadResult loaded = InvRestoreCache.tryLoad(b.targetStorage, null, uuid);
		assertNotNull(loaded);
		FakeStorageData data = (FakeStorageData) loaded.value();
		assertNotNull(data);
		assertEquals(25, data.snapshots().size());
		assertEquals(0L, InvRestoreCache.snapshot().cachedBytes());

		data.snapshots().add(new FakeSnapshot("off-25", "added-offline", 25));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(0L, InvRestoreCache.snapshot().cachedBytes());
		assertEquals(26, readVanilla(file).snapshots().size());
		assertFalse(Files.exists(file.resolveSibling("invrestore.dat.tmp")));
	}

	@Test
	void prefixTrimOrFrontRemovalReencodesCleanly(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		List<FakeSnapshot> list = new ArrayList<>();
		for (int i = 0; i < 300; i++) {
			list.add(new FakeSnapshot("t-" + i, "payload-" + i, i));
		}
		FakeStorageData data = new FakeStorageData(2, list);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(300, b.snapCodec.encodes);

		// Удаление первого снапшота (имитация обрезки старого хвоста) — полный пересчёт с индекса 0 и валидный файл
		data.snapshots().remove(0);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		FakeStorageData onDisk = readVanilla(b.fileFor(null, uuid));
		assertEquals(299, onDisk.snapshots().size());
		assertEquals("t-1", onDisk.snapshots().get(0).id());
		assertEquals("t-299", onDisk.snapshots().get(298).id());
		assertEquals(599, b.snapCodec.encodes);
	}

	@Test
	void prefixRetainedWhenPlayerExceedsBudget(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		// Лимит 2048 байт: 1-й чанк (256 однотипных) ~1.2-1.5 KiB влезает, следующие чанки вылезают за лимит
		InvRestoreCache.setLimitsForTest(1024L * 1024L, 2048L);
		UUID uuid = UUID.randomUUID();

		List<FakeSnapshot> snaps = new ArrayList<>();
		for (int i = 0; i < 256; i++) {
			snaps.add(new FakeSnapshot("p-" + i, "repeated-prefix-payload", i));
		}
		for (int i = 256; i < 650; i++) {
			snaps.add(new FakeSnapshot("p-" + i, UUID.nameUUIDFromBytes(("tail-" + i).getBytes()).toString() + "-" + (i * 7919), i));
		}
		FakeStorageData data = new FakeStorageData(2, snaps);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		InvRestoreCache.Snapshot s1 = InvRestoreCache.snapshot();
		assertTrue(s1.cachedBytes() > 0L && s1.cachedBytes() <= 2048L, "expected retained prefix <= 2048B, got " + s1.cachedBytes());
		assertTrue(s1.evictions() > 0L);

		// Добавили ещё 1 снапшот — все 650 префиксных снапшотов берутся поточно с диска без перекодирования!
		data.snapshots().add(new FakeSnapshot("p-650", "tail-new", 650));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		InvRestoreCache.Snapshot s2 = InvRestoreCache.snapshot();
		assertEquals(650L, s2.reusedTags());
		assertEquals(651, b.snapCodec.encodes);
		assertEquals(651, readVanilla(b.fileFor(null, uuid)).snapshots().size());
	}

	@Test
	void tinyTailCompactionShrinksFragmentedChunks(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		FakeStorageData data = new FakeStorageData(2, new ArrayList<>());

		for (int i = 0; i < 36; i++) {
			data.snapshots().add(new FakeSnapshot("seq-" + i, "tiny-msg-" + i, i));
			assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		}
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(36, readVanilla(b.fileFor(null, uuid)).snapshots().size());
		assertTrue(InvRestoreCache.snapshot().cachedBytes() > 0L);
	}

	@Test
	void oversizedDiskPrefixAppendsWithoutReencodingTail(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		InvRestoreCache.setLimitsForTest(1024L * 1024L, 120L);
		UUID uuid = UUID.randomUUID();
		Path file = b.fileFor(null, uuid);

		List<FakeSnapshot> snaps = new ArrayList<>(652);
		for (int i = 0; i < 650; i++) {
			snaps.add(new FakeSnapshot("o-" + i, "long-note-" + i + "-" + "xyzw".repeat(25), i));
		}
		FakeStorageData data = new FakeStorageData(2, snaps);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(650, b.snapCodec.encodes);
		assertEquals(0L, InvRestoreCache.snapshot().cachedBytes());

		data.snapshots().add(new FakeSnapshot("o-650", "tail-650", 650));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		data.snapshots().add(new FakeSnapshot("o-651", "tail-651", 651));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		InvRestoreCache.Snapshot s = InvRestoreCache.snapshot();
		assertEquals(652, b.snapCodec.encodes);
		assertEquals(650L + 651L, s.reusedTags());
		assertEquals(0L, s.ioErrors());
		assertEquals(0L, s.cachedBytes());

		FakeStorageData onDisk = readVanilla(file);
		assertEquals(652, onDisk.snapshots().size());
		assertEquals("o-0", onDisk.snapshots().get(0).id());
		assertEquals("o-651", onDisk.snapshots().get(651).id());
	}

	@Test
	void coalescesRapidSavesOverDiskPrefix(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		InvRestoreCache.setLimitsForTest(1024L * 1024L, 120L);
		UUID uuid = UUID.randomUUID();
		Path file = b.fileFor(null, uuid);

		List<FakeSnapshot> snaps = new ArrayList<>(660);
		for (int i = 0; i < 650; i++) {
			snaps.add(new FakeSnapshot("c-" + i, "long-note-" + i + "-" + "mnop".repeat(25), i));
		}
		FakeStorageData data = new FakeStorageData(2, snaps);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(650, b.snapCodec.encodes);

		for (int i = 650; i < 660; i++) {
			data.snapshots().add(new FakeSnapshot("c-" + i, "rapid-" + i, i));
			assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		}
		InvRestoreCache.awaitUuid(uuid);

		assertEquals(660, b.snapCodec.encodes);
		assertEquals(0L, InvRestoreCache.snapshot().ioErrors());
		FakeStorageData onDisk = readVanilla(file);
		assertEquals(660, onDisk.snapshots().size());
		for (int i = 0; i < 660; i++) {
			assertEquals("c-" + i, onDisk.snapshots().get(i).id());
		}
	}

	@Test
	void streamingCopyHandlesAllNbtTypesAndAlternateRootLayouts(@TempDir Path dir) throws Exception {
		CompoundTag extra = new CompoundTag();
		extra.putByte("b", (byte) 7);
		extra.putShort("s", (short) -1234);
		extra.putInt("i", 987654);
		extra.putLong("l", 1234567890123L);
		extra.putFloat("f", 3.25f);
		extra.putDouble("d", -6.5);
		extra.putByteArray("ba", new byte[] {1, 2, -3, 127});
		extra.putString("str", "привет-мир-🚀");
		extra.put("emptyList", new ListTag());
		ListTag ints = new ListTag();
		ints.add(IntTag.valueOf(11));
		ints.add(IntTag.valueOf(22));
		extra.put("ints", ints);
		CompoundTag nested = new CompoundTag();
		nested.putString("k", "вложено");
		extra.put("nested", nested);
		extra.putIntArray("ia", new int[] {10, -20, 30});
		extra.putLongArray("la", new long[] {100L, -200L});

		ListTag snapsList = new ListTag();
		CompoundTag snap0 = new CompoundTag();
		snap0.putString("id", "a0");
		snap0.put("payload", extra.copy());
		snapsList.add(snap0);
		CompoundTag snap1 = new CompoundTag();
		snap1.putString("id", "a1");
		snap1.putInt("cnt", 42);
		snapsList.add(snap1);
		CompoundTag snap2 = new CompoundTag();
		snap2.putString("id", "a2");
		snap2.putLong("ts", 999999L);
		snapsList.add(snap2);

		CompoundTag inner = new CompoundTag();
		// Все 12 типов до "snapshots" — проверяют skipTagPayload; сама обёртка "" — альтернативную корневую структуру.
		inner.put("aaa_skipped_all_types", extra.copy());
		inner.putByte("skip_b", (byte) 1);
		inner.putShort("skip_s", (short) 2);
		inner.putInt("skip_i", 3);
		inner.putLong("skip_l", 4L);
		inner.putFloat("skip_f", 1.5f);
		inner.putDouble("skip_d", 2.5);
		inner.putByteArray("skip_ba", new byte[] {9, 8});
		inner.putString("skip_str", "строка-utf8-юникод");
		inner.put("skip_empty", new ListTag());
		inner.putIntArray("skip_ia", new int[] {7, 8});
		inner.putLongArray("skip_la", new long[] {9L, 10L});
		inner.putInt("format_version", 2);
		inner.put("snapshots", snapsList);

		CompoundTag root = new CompoundTag();
		root.put("", inner);
		Path src = dir.resolve("src.dat");
		NbtIo.writeCompressed(root, src);

		Path dst = dir.resolve("dst.dat");
		try (DataOutputStream dos = new DataOutputStream(
				new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(dst), 8192), 8192))) {
			dos.writeByte(Tag.TAG_COMPOUND);
			dos.writeUTF("");
			dos.writeByte(Tag.TAG_INT);
			dos.writeUTF("format_version");
			dos.writeInt(2);
			dos.writeByte(Tag.TAG_LIST);
			dos.writeUTF("snapshots");
			dos.writeByte(Tag.TAG_COMPOUND);
			dos.writeInt(3);
			assertTrue(SnapshotPrefix.copy(src, 3, dos));
			dos.writeByte(Tag.TAG_END);
		}

		CompoundTag decoded = NbtIo.readCompressed(dst, NbtAccounter.unlimitedHeap());
		assertEquals(snapsList, decoded.get("snapshots"));
	}

	@Test
	void diskPrefixFailureResetsStateAndRecoversOnNextSave(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		InvRestoreCache.setLimitsForTest(1024L * 1024L, 64L);
		UUID uuid = UUID.randomUUID();
		Path file = b.fileFor(null, uuid);

		List<FakeSnapshot> snaps = new ArrayList<>(42);
		for (int i = 0; i < 40; i++) {
			snaps.add(new FakeSnapshot("f-" + i, "long-note-" + i + "-" + "abcd".repeat(25), i));
		}
		FakeStorageData data = new FakeStorageData(2, snaps);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(40, b.snapCodec.encodes);
		assertEquals(0L, InvRestoreCache.snapshot().ioErrors());

		Files.delete(file);

		// Пропавший файл ломает поточную копию с диска: сбрасывает diskPrefixValid и savedOnDisk.
		data.snapshots().add(new FakeSnapshot("f-40", "fail-40", 40));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(1L, InvRestoreCache.snapshot().ioErrors());

		// На следующем сохранении перекодирует всё с нуля и восстанавливает валидный файл.
		data.snapshots().add(new FakeSnapshot("f-41", "recover-41", 41));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		assertEquals(40 + 1 + 42, b.snapCodec.encodes);
		assertEquals(1L, InvRestoreCache.snapshot().ioErrors());
		assertEquals(42, readVanilla(file).snapshots().size());
	}

	@Test
	void largeLoadSkipsMainThreadWarmupAndUsesDiskPrefixOnSave(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		Path file = b.fileFor(null, uuid);

		List<FakeSnapshot> initial = new ArrayList<>(450);
		String pad = "-pad-".repeat(320);
		for (int i = 0; i < 450; i++) {
			initial.add(new FakeSnapshot("l-" + i, UUID.nameUUIDFromBytes(("seed-" + i).getBytes()) + pad, i));
		}
		writeVanilla(file, new FakeStorageData(2, initial));

		InvRestoreCache.LoadResult res = InvRestoreCache.tryLoad(b.targetStorage, null, uuid);
		assertNotNull(res);
		FakeStorageData data = (FakeStorageData) res.value();
		assertNotNull(data);
		assertEquals(450, data.snapshots().size());
		assertEquals(0, b.snapCodec.encodes);

		InvRestoreCache.Snapshot sLoad = InvRestoreCache.snapshot();
		assertEquals(0L, sLoad.evictions());
		assertEquals(0L, sLoad.cachedBytes());

		data.snapshots().add(new FakeSnapshot("l-450", "new-tail", 450));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		InvRestoreCache.Snapshot sSave = InvRestoreCache.snapshot();
		assertEquals(1, b.snapCodec.encodes);
		assertEquals(450L, sSave.reusedTags());
		assertEquals(0L, sSave.cachedBytes());
		assertEquals(0L, sSave.evictions());
		assertEquals(0L, sSave.ioErrors());
		assertEquals(451, readVanilla(file).snapshots().size());

		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		assertEquals(1L, InvRestoreCache.snapshot().skippedClean());
	}

	@Test
	void sequentialAwaitAndSaveDoesNotRaceWithDrainSlotExit(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		InvRestoreCache.setLimitsForTest(1024L * 1024L, 64L);
		UUID uuid = UUID.randomUUID();
		Path file = b.fileFor(null, uuid);

		FakeSnapshot base = new FakeSnapshot("base", "base-" + UUID.randomUUID() + "-" + "xyzw".repeat(25), 0);
		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(base)));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		for (int i = 0; i < 400; i++) {
			if ((i & 1) == 0) {
				data.snapshots().add(new FakeSnapshot("race-" + i, "payload-" + i, i));
			} else {
				data.snapshots().remove(1);
			}
			assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
			InvRestoreCache.awaitUuid(uuid);
			assertEquals(0, InvRestoreCache.pendingCountForTest(), "pending slot must be removed before awaitUuid returns at i=" + i);
			List<FakeSnapshot> onDisk = readVanilla(file).snapshots();
			int expectedSize = (i & 1) == 0 ? 2 : 1;
			assertEquals(expectedSize, onDisk.size(), "size mismatch after await at i=" + i);
			if (expectedSize == 2) {
				assertEquals("race-" + i, onDisk.get(1).id(), "tail mismatch after await at i=" + i);
			}
		}
		assertEquals(0L, InvRestoreCache.snapshot().ioErrors());
	}

	@Test
	void encodeErrorAwaitsInFlightWriteAndInvalidatesPrefixAndCleanFlag(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("e-1", "first", 1))));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		// Добавляем второй снапшот (уходит в фон), затем сразу форсируем сбой кодирования третьего.
		data.snapshots().add(new FakeSnapshot("e-2", "second", 2));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		data.snapshots().add(new FakeSnapshot("e-3", "third", 3));
		b.snapCodec.failNext = true;
		assertNull(InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		// К моменту возврата null фоновая запись обязана завершиться.
		assertEquals(0, InvRestoreCache.pendingCountForTest());
		assertEquals(2, readVanilla(b.fileFor(null, uuid)).snapshots().size());

		// Следующий trySave с тем же списком не должен быть пропущен как SKIPPED_CLEAN.
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(0L, InvRestoreCache.snapshot().skippedClean());
		assertEquals(3, readVanilla(b.fileFor(null, uuid)).snapshots().size());
	}

	@Test
	void exceptionInFileForAwaitsAndInvalidatesSavedOnDisk(@TempDir Path dir) throws Exception {
		UUID uuid = UUID.randomUUID();
		AtomicBoolean throwFileFor = new AtomicBoolean(false);
		TestBinding b = new TestBinding(dir) {
			@Override
			public Path fileFor(MinecraftServer server, UUID u) {
				if (throwFileFor.getAndSet(false)) throw new IllegalStateException("fileFor boom");
				return super.fileFor(server, u);
			}
		};
		InvRestoreCache.configureForTest(b, true);
		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("ex-1", "ok", 1))));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		data.snapshots().add(new FakeSnapshot("ex-2", "boom", 2));
		throwFileFor.set(true);
		assertNull(InvRestoreCache.trySave(b.targetStorage, null, uuid, data));

		// Повтор с тем же списком не должен скипнуться — предыдущая попытка упала до enqueue.
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(0L, InvRestoreCache.snapshot().skippedClean());
		assertEquals(2, readVanilla(superFileFor(dir, uuid)).snapshots().size());
	}

	private static Path superFileFor(Path dir, UUID uuid) {
		return dir.resolve(uuid.toString()).resolve("invrestore.dat");
	}

	@Test
	void awaitUuidIgnoresInterruptUntilWriteFinishesAndRestoresFlag(@TempDir Path dir) throws Exception {
		UUID uuid = UUID.randomUUID();
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		List<FakeSnapshot> snaps = new ArrayList<>(120);
		for (int i = 0; i < 120; i++) snaps.add(new FakeSnapshot("ir-" + i, "payload-" + i + "x".repeat(200), i));
		FakeStorageData data = new FakeStorageData(2, snaps);
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		Thread.currentThread().interrupt();
		try {
			InvRestoreCache.awaitUuid(uuid);
			assertTrue(Thread.currentThread().isInterrupted(), "interrupt flag must be restored");
		} finally {
			Thread.interrupted();
		}
		assertEquals(0, InvRestoreCache.pendingCountForTest());
		assertEquals(120, readVanilla(b.fileFor(null, uuid)).snapshots().size());
	}

	@Test
	void uniqueTempFileWorksForSingleCharFilename(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir) {
			@Override
			public Path fileFor(MinecraftServer server, UUID u) {
				return dir.resolve("a");
			}
		};
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("s1", "short", 1))));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(1, readVanilla(dir.resolve("a")).snapshots().size());
	}

	@Test
	void pendingAndPlayerEpochAreCleanedAndLogoutPreventsRepopulation(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("ep-1", "hi", 1))));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		// Сразу выходим до завершения фоновой записи — первая сессия не должна залить BY_UUID_LRU после logout.
		InvRestoreCache.onPlayerRemoved(uuid);
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(0, InvRestoreCache.pendingCountForTest());
		assertEquals(0, InvRestoreCache.epochCountForTest());
		assertEquals(0L, InvRestoreCache.snapshot().cachedBytes());
	}

	@Test
	void drainAllAndAutoSaveDepthWork(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		assertFalse(InvRestoreCache.inAutoSave());
		InvRestoreCache.beginAutoSave();
		assertTrue(InvRestoreCache.inAutoSave());
		InvRestoreCache.endAutoSave();
		assertFalse(InvRestoreCache.inAutoSave());

		List<UUID> uuids = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			UUID u = UUID.randomUUID();
			uuids.add(u);
			FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("d-" + i, "drain", i))));
			assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, u, data));
		}
		InvRestoreCache.drainAll();
		assertEquals(0, InvRestoreCache.pendingCountForTest());
		for (UUID u : uuids) {
			assertEquals(1, readVanilla(b.fileFor(null, u)).snapshots().size());
		}
	}

	@Test
	void nullSaveInvalidatesRetainedSettingsObject(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("del-1", "one", 1))));
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);

		// Удаление с null обязано сбросить savedOnDisk даже для удерживаемого экземпляра settings.
		assertNull(InvRestoreCache.trySave(b.targetStorage, null, uuid, null));
		Files.deleteIfExists(b.fileFor(null, uuid));

		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(0L, InvRestoreCache.snapshot().skippedClean());
		assertTrue(Files.exists(b.fileFor(null, uuid)));
		assertEquals(1, readVanilla(b.fileFor(null, uuid)).snapshots().size());
	}

	@Test
	void interruptedShutdownDrainsInFlightReplacementAndQueuedPlayer(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID first = UUID.randomUUID(), second = UUID.randomUUID();
		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(new FakeSnapshot("a", "old", 1))));
		FakeStorageData queued = new FakeStorageData(2, List.of(new FakeSnapshot("c", "queued", 3)));
		AtomicBoolean restored = new AtomicBoolean();
		Thread shutdown = Thread.ofPlatform().daemon().unstarted(() -> {
			Thread.currentThread().interrupt();
			InvRestoreCache.flushAndShutdown();
			restored.set(Thread.currentThread().isInterrupted());
		});
		// После rename писатель ждет этот монитор для коммита, второй UUID остается в очереди.
		synchronized (InvRestoreMemoryCache.stateFor(first, data)) {
			assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, first, data));
			long deadline = System.nanoTime() + 5_000_000_000L;
			while (!Files.exists(b.fileFor(null, first)) && System.nanoTime() < deadline) Thread.sleep(5);
			assertEquals(data, readVanilla(b.fileFor(null, first)));
			data.snapshots().add(new FakeSnapshot("b", "latest", 2));
			assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, first, data));
			assertEquals(Boolean.TRUE, InvRestoreCache.trySave(b.targetStorage, null, second, queued));
			shutdown.start();
			deadline = System.nanoTime() + 5_000_000_000L;
			while (shutdown.isAlive() && shutdown.getState() != Thread.State.TIMED_WAITING
					&& System.nanoTime() < deadline) Thread.sleep(5);
			assertEquals(Thread.State.TIMED_WAITING, shutdown.getState(), "shutdown must wait for the active write");
			shutdown.interrupt();
		}
		shutdown.join(5000);
		assertFalse(shutdown.isAlive());
		assertTrue(restored.get());
		assertEquals(0, InvRestoreCache.pendingCountForTest());
		assertEquals(data, readVanilla(b.fileFor(null, first)));
		assertEquals(queued, readVanilla(b.fileFor(null, second)));
	}

	private static void saveAndCheck(TestBinding binding, UUID uuid, FakeStorageData data) throws Exception {
		assertEquals(Boolean.TRUE, InvRestoreCache.trySave(binding.targetStorage, null, uuid, data));
		InvRestoreCache.awaitUuid(uuid);
		assertEquals(data, readVanilla(binding.fileFor(null, uuid)));
	}

	@Test
	void changedPrefixWithSameLastSnapshotIsSaved(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		FakeStorageData data = new FakeStorageData(2, new ArrayList<>(List.of(
			new FakeSnapshot("a", "old", 1), new FakeSnapshot("z", "last", 3))));
		saveAndCheck(b, uuid, data);
		data.snapshots().set(0, new FakeSnapshot("b", "new", 2));
		saveAndCheck(b, uuid, data);
	}

	@Test
	void retainedStorageMustRewriteAfterAnotherStorageSaved(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		UUID uuid = UUID.randomUUID();
		FakeStorageData a = new FakeStorageData(2, List.of(new FakeSnapshot("a", "first", 1)));
		saveAndCheck(b, uuid, a);
		saveAndCheck(b, uuid, new FakeStorageData(2, List.of(new FakeSnapshot("b", "second", 2))));
		saveAndCheck(b, uuid, a);
	}

	@Test
	void sharedStorageMustSaveForBothPlayers(@TempDir Path dir) throws Exception {
		TestBinding b = new TestBinding(dir);
		InvRestoreCache.configureForTest(b, true);
		FakeStorageData data = new FakeStorageData(2, List.of(new FakeSnapshot("a", "first", 1)));
		saveAndCheck(b, UUID.randomUUID(), data);
		saveAndCheck(b, UUID.randomUUID(), data);
	}
}
