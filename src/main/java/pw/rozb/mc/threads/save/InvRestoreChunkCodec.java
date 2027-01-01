package pw.rozb.mc.threads.save;

import net.minecraft.nbt.Tag;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.Inflater;

/** Чанковое сжатие/схлопывание NBT-снапшотов и потоковая атомарная запись {@code invrestore.dat}. */
final class InvRestoreChunkCodec {
	static final int CHUNK_RAW_TARGET_BYTES = 64 * 1024;
	static final int CHUNK_MAX_SNAPSHOTS = 256;
	static final int TINY_TAIL_COMPACT_COUNT = 32;
	static final int TINY_CHUNK_BYTES = 2048;

	private InvRestoreChunkCodec() {
	}

	/** Чанк сжатых подряд снапшотов и их неизменяемых ключей ({@code Snapshot.id}); сам {@code Snapshot} в кэш не попадает. */
	record Chunk(byte[] deflated, Object[] keys) {
	}

	/** Несжатый NBT-байт одного снапшота и его ключ ({@code Snapshot.id}); хвост записи, ещё не попавший в чанк-кэш. */
	record RawEntry(Object key, byte[] rawBytes) {
	}

	static byte[] compressRawBuffer(ByteArrayOutputStream rawBuf, Deflater deflater) throws IOException {
		deflater.reset();
		ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, rawBuf.size() / 4));
		try (DeflaterOutputStream dos = new DeflaterOutputStream(out, deflater, 4096, false)) {
			rawBuf.writeTo(dos);
		}
		return out.toByteArray();
	}

	/** Схлопнуть хвост из 32+ мелких чанков (<2 КиБ) в один сжатый чанк, чтобы частые одиночные сохранения не фрагментировали кэш. */
	static void compactTinyTail(List<Chunk> chunks) throws IOException {
		int n = chunks.size();
		if (n < TINY_TAIL_COMPACT_COUNT) return;
		int start = n;
		int totalKeys = 0;
		for (int i = n - 1; i >= 0; i--) {
			Chunk ch = chunks.get(i);
			if (ch.deflated().length >= TINY_CHUNK_BYTES) break;
			if (totalKeys + ch.keys().length > CHUNK_MAX_SNAPSHOTS) break;
			start = i;
			totalKeys += ch.keys().length;
		}
		if (n - start < TINY_TAIL_COMPACT_COUNT) return;

		ByteArrayOutputStream rawBuf = new ByteArrayOutputStream(CHUNK_RAW_TARGET_BYTES);
		List<Object> mergedKeys = new ArrayList<>(totalKeys);
		Inflater inflater = new Inflater(true);
		byte[] buf = new byte[8192];
		try {
			for (int i = start; i < n; i++) {
				Chunk ch = chunks.get(i);
				inflateInto(ch.deflated(), inflater, buf, rawBuf);
				mergedKeys.addAll(Arrays.asList(ch.keys()));
			}
		} finally {
			inflater.end();
		}
		Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
		byte[] mergedDeflated;
		try {
			mergedDeflated = compressRawBuffer(rawBuf, deflater);
		} finally {
			deflater.end();
		}
		chunks.subList(start, n).clear();
		chunks.add(new Chunk(mergedDeflated, mergedKeys.toArray()));
	}

	static void inflateInto(byte[] compressed, Inflater inflater, byte[] buf, OutputStream out) throws IOException {
		inflater.reset();
		inflater.setInput(compressed);
		while (!inflater.finished()) {
			int n;
			try {
				n = inflater.inflate(buf);
			} catch (DataFormatException e) {
				throw new IOException("corrupted compressed snapshot NBT", e);
			}
			if (n > 0) {
				out.write(buf, 0, n);
			} else if (inflater.needsInput() || inflater.needsDictionary()) {
				throw new IOException("truncated compressed snapshot NBT");
			}
		}
	}

	/** Собрать чанк-кэш сжатых снапшотов на фоновом потоке (сжатие не должно попадать на main-поток). */
	static List<Chunk> buildCacheChunks(List<Chunk> ramChunks, List<RawEntry> rawTail) throws IOException {
		List<Chunk> chunks = new ArrayList<>();
		List<Object> chunkKeys = new ArrayList<>();
		ByteArrayOutputStream rawBuf = new ByteArrayOutputStream(CHUNK_RAW_TARGET_BYTES);
		DataOutputStream rawDos = new DataOutputStream(rawBuf);
		Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
		boolean hadUncached = false;
		try {
			for (Chunk ch : ramChunks) {
				chunks.add(ch);
			}
			for (RawEntry e : rawTail) {
				if (e.key() == null) {
					if (!chunkKeys.isEmpty()) {
						byte[] comp = compressRawBuffer(rawBuf, deflater);
						chunks.add(new Chunk(comp, chunkKeys.toArray()));
						chunkKeys.clear();
						rawBuf.reset();
					}
					hadUncached = true;
					break;
				}
				rawDos.write(e.rawBytes());
				chunkKeys.add(e.key());
				if (rawBuf.size() >= CHUNK_RAW_TARGET_BYTES || chunkKeys.size() >= CHUNK_MAX_SNAPSHOTS) {
					byte[] comp = compressRawBuffer(rawBuf, deflater);
					rawBuf.reset();
					chunks.add(new Chunk(comp, chunkKeys.toArray()));
					chunkKeys.clear();
				}
			}
			if (!hadUncached && !chunkKeys.isEmpty()) {
				byte[] comp = compressRawBuffer(rawBuf, deflater);
				rawBuf.reset();
				chunks.add(new Chunk(comp, chunkKeys.toArray()));
				chunkKeys.clear();
			}
		} finally {
			deflater.end();
		}
		if (!hadUncached) {
			compactTinyTail(chunks);
		}
		return chunks;
	}

	/** Потоковая запись root-CompoundTag в GZIP-файл напрямую из сжатых чанков без аллокации NBT-дерева в куче. */
	static void writeAtomically(InvRestoreAsyncWriter.WriteTask task) throws IOException {
		Path file = task.file();
		int format = task.format();
		int snapshotCount = task.snapshotCount();
		Path parent = file.getParent();
		Path dir = parent != null ? parent : file.toAbsolutePath().getParent();
		if (dir != null) Files.createDirectories(dir);
		Path tmp = Files.createTempFile(dir, "invrestore.", ".tmp");
		Inflater inflater = new Inflater(true);
		byte[] buf = new byte[8192];
		try {
			try (DataOutputStream dos = new DataOutputStream(
					new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp), 16384), 8192))) {
				dos.writeByte(Tag.TAG_COMPOUND);
				dos.writeUTF("");
				dos.writeByte(Tag.TAG_INT);
				dos.writeUTF("format_version");
				dos.writeInt(format);
				dos.writeByte(Tag.TAG_LIST);
				dos.writeUTF("snapshots");
				dos.writeByte(snapshotCount == 0 ? Tag.TAG_END : Tag.TAG_COMPOUND);
				dos.writeInt(snapshotCount);
				if (task.usesDiskPrefix()) {
					if (!SnapshotPrefix.copy(task.file(), task.diskPrefixCount(), dos)) {
						throw new IOException("snapshots list not found in " + task.file());
					}
				} else {
					for (Chunk ch : task.ramChunks()) {
						inflateInto(ch.deflated(), inflater, buf, dos);
					}
				}
				for (RawEntry e : task.rawTail()) {
					dos.write(e.rawBytes());
				}
				dos.writeByte(Tag.TAG_END);
			}
			try {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException ignored) {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			inflater.end();
			try {
				Files.deleteIfExists(tmp);
			} catch (IOException ignored) {
			}
		}
	}
}
