package pw.rozb.mc.threads.save;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsyncSaveTest {
	@AfterEach
	void cleanup() {
		AsyncSave.clearCapture();
		AsyncSave.shutdown();
		// сбросить флаг прерывания, если его ставил interrupt-тест
		Thread.interrupted();
	}

	@Test
	void writesRealGzipNbtAndBackupInFifoOrder(@TempDir Path dir) throws Exception {
		AsyncSave.resetForTest();
		AsyncSave.configure(true);
		AsyncSave.onServerStarted(true);

		Path target = dir.resolve("player.dat");
		Path backup = dir.resolve("player.dat_old");

		boolean entered = AsyncSave.beginAutoSave(true);
		assertTrue(entered);
		assertTrue(AsyncSave.shouldOffload());

		// первая запись -> станет player.dat_old после второй
		CompoundTag first = new CompoundTag();
		first.putInt("v", 1);
		Path tmp1 = AsyncSave.beginCapture(dir, "u-", ".dat");
		assertFalse(Files.exists(tmp1));
		assertTrue(AsyncSave.captureTag(tmp1, first));
		assertTrue(AsyncSave.finishCapture(tmp1, target, backup, false, true));

		// вторая запись -> актуальный player.dat
		CompoundTag second = new CompoundTag();
		second.putInt("v", 2);
		Path tmp2 = AsyncSave.beginCapture(dir, "u-", ".dat");
		assertTrue(AsyncSave.captureTag(tmp2, second));
		assertTrue(AsyncSave.finishCapture(tmp2, target, backup, false, true));

		AsyncSave.endAutoSave(entered);
		assertFalse(AsyncSave.shouldOffload());

		AsyncSave.drain();
		assertTrue(Files.exists(target));
		assertTrue(Files.exists(backup));
		CompoundTag readNew = NbtIo.readCompressed(target, NbtAccounter.unlimitedHeap());
		CompoundTag readOld = NbtIo.readCompressed(backup, NbtAccounter.unlimitedHeap());
		assertEquals(2, readNew.getInt("v").orElseThrow());
		assertEquals(1, readOld.getInt("v").orElseThrow());

		AsyncSave.Snapshot snap = AsyncSave.snapshot();
		assertEquals(2, snap.playerSaves());
		assertEquals(0, snap.levelSaves());
		assertEquals(0, snap.ioErrors());
		assertTrue(snap.active());
	}

	@Test
	void copyTagProtectsLevelSnapshotFromLaterMutation(@TempDir Path dir) throws Exception {
		CountDownLatch writeStarted = new CountDownLatch(1);
		CountDownLatch allowWrite = new CountDownLatch(1);
		List<Integer> observed = Collections.synchronizedList(new ArrayList<>());

		AsyncSave.resetForTest((d, p, s, tag, t, b) -> {
			writeStarted.countDown();
			try {
				allowWrite.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			observed.add(tag.getInt("Time").orElse(-1));
		}, 8);
		AsyncSave.configure(true);
		AsyncSave.onServerStarted(true);

		boolean entered = AsyncSave.beginAutoSave(true);
		CompoundTag levelTag = new CompoundTag();
		levelTag.putInt("Time", 100);
		Path sentinel = AsyncSave.beginCapture(dir, "level", ".dat");
		assertTrue(AsyncSave.captureTag(sentinel, levelTag));
		assertTrue(AsyncSave.finishCapture(sentinel, dir.resolve("level.dat"), dir.resolve("level.dat_old"), true, false));
		// мутация после enqueue не должна задеть снимок level.dat
		levelTag.putInt("Time", 999);
		AsyncSave.endAutoSave(entered);

		assertTrue(writeStarted.await(5, TimeUnit.SECONDS));
		allowWrite.countDown();
		AsyncSave.drain();

		assertEquals(List.of(100), observed);
		assertEquals(1, AsyncSave.snapshot().levelSaves());
	}

	@Test
	void spreadPlayerContextOffloadsEvenWithoutAutoSave(@TempDir Path dir) {
		AtomicInteger writes = new AtomicInteger();
		AsyncSave.resetForTest((d, p, s, tag, t, b) -> writes.incrementAndGet(), 8);
		AsyncSave.configure(true);
		AsyncSave.onServerStarted(true);

		assertFalse(AsyncSave.shouldOffload());
		boolean spread = AsyncSave.beginSpreadPlayer();
		assertTrue(spread);
		assertTrue(AsyncSave.shouldOffload());

		CompoundTag tag = new CompoundTag();
		tag.putInt("x", 1);
		Path tmp = AsyncSave.beginCapture(dir, "p-", ".dat");
		assertTrue(AsyncSave.captureTag(tmp, tag));
		assertTrue(AsyncSave.finishCapture(tmp, dir.resolve("p.dat"), dir.resolve("p.dat_old"), false, true));

		AsyncSave.endSpreadPlayer(spread);
		assertFalse(AsyncSave.shouldOffload());

		AsyncSave.drain();
		assertEquals(1, writes.get());
		assertEquals(1, AsyncSave.snapshot().playerSaves());
	}

	@Test
	void failureSwitchesSubsequentSavesToSynchronousFallback(@TempDir Path dir) {
		AtomicInteger attempts = new AtomicInteger();
		AtomicInteger syncSuccess = new AtomicInteger();
		AsyncSave.resetForTest((d, p, s, tag, t, b) -> {
			if (attempts.incrementAndGet() == 1) throw new IOException("simulated disk failure");
			syncSuccess.incrementAndGet();
		}, 8);
		AsyncSave.configure(true);
		AsyncSave.onServerStarted(true);

		boolean entered = AsyncSave.beginAutoSave(true);
		Path tmp1 = AsyncSave.beginCapture(dir, "a-", ".dat");
		AsyncSave.captureTag(tmp1, new CompoundTag());
		assertTrue(AsyncSave.finishCapture(tmp1, dir.resolve("a.dat"), dir.resolve("a.dat_old"), false, true));
		AsyncSave.drain();

		AsyncSave.Snapshot afterFail = AsyncSave.snapshot();
		assertTrue(afterFail.failed());
		assertFalse(afterFail.active());
		assertEquals(1, afterFail.ioErrors());
		// из-за failed=true контекст offload больше не активен
		assertFalse(AsyncSave.shouldOffload());
		AsyncSave.endAutoSave(entered);
		assertFalse(AsyncSave.beginAutoSave(true));

		// но если захват уже начат и вдруг очередь в отказе — finishCapture допишет синхронно
		Path tmp2 = AsyncSave.beginCapture(dir, "b-", ".dat");
		AsyncSave.captureTag(tmp2, new CompoundTag());
		assertTrue(AsyncSave.finishCapture(tmp2, dir.resolve("b.dat"), dir.resolve("b.dat_old"), false, true));
		assertEquals(1, syncSuccess.get());
	}

	@Test
	void syncFallbackPropagatesIoFailureAsUnchecked(@TempDir Path dir) {
		AsyncSave.resetForTest((d, p, s, tag, t, b) -> {
			throw new IOException("disk full");
		}, 8);
		AsyncSave.configure(true);
		AsyncSave.onServerStarted(true);

		// доводим очередь до failed
		boolean entered = AsyncSave.beginAutoSave(true);
		Path tmp1 = AsyncSave.beginCapture(dir, "a-", ".dat");
		AsyncSave.captureTag(tmp1, new CompoundTag());
		AsyncSave.finishCapture(tmp1, dir.resolve("a.dat"), dir.resolve("a.dat_old"), false, true);
		AsyncSave.drain();
		AsyncSave.endAutoSave(entered);

		Path tmp2 = AsyncSave.beginCapture(dir, "b-", ".dat");
		AsyncSave.captureTag(tmp2, new CompoundTag());
		assertThrows(UncheckedIOException.class,
			() -> AsyncSave.finishCapture(tmp2, dir.resolve("b.dat"), dir.resolve("b.dat_old"), false, true));
	}

	@Test
	void foreignPathsAndNullPlannedDoNotCapture(@TempDir Path dir) {
		AsyncSave.resetForTest((d, p, s, tag, t, b) -> {}, 8);
		AsyncSave.configure(true);
		AsyncSave.onServerStarted(true);

		// вне автосохранения (planned == false -> засыпание пустого сервера / save-all) offload не включается
		assertFalse(AsyncSave.beginAutoSave(false));
		assertFalse(AsyncSave.shouldOffload());

		Path captured = AsyncSave.beginCapture(dir, "a-", ".dat");
		Path foreign = dir.resolve("other.dat");
		assertNotEquals(captured, foreign);
		assertFalse(AsyncSave.captureTag(foreign, new CompoundTag()));
		assertFalse(AsyncSave.finishCapture(foreign, dir.resolve("t.dat"), dir.resolve("t.dat_old"), false, true));
		AsyncSave.clearCapture();
	}

	@Test
	void drainPreservesInterruptStatus() throws Exception {
		CountDownLatch running = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AsyncSave.resetForTest((d, p, s, tag, t, b) -> {
			running.countDown();
			try {
				release.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}, 4);
		AsyncSave.configure(true);
		AsyncSave.onServerStarted(true);

		boolean entered = AsyncSave.beginAutoSave(true);
		Path tmp = AsyncSave.beginCapture(Path.of("/tmp"), "x-", ".dat");
		AsyncSave.captureTag(tmp, new CompoundTag());
		AsyncSave.finishCapture(tmp, Path.of("/tmp/x.dat"), Path.of("/tmp/x.dat_old"), false, true);
		AsyncSave.endAutoSave(entered);

		assertTrue(running.await(5, TimeUnit.SECONDS));
		Thread.currentThread().interrupt();
		Thread releaseLater = new Thread(() -> {
			try {
				Thread.sleep(40);
			} catch (InterruptedException ignored) {
			}
			release.countDown();
		});
		releaseLater.start();
		AsyncSave.drain();
		assertTrue(Thread.interrupted(), "drain обязан восстановить флаг прерывания потока");
		releaseLater.join(2000);
	}
}
