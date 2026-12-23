package pw.rozb.mc.threads.save;

import net.minecraft.nbt.Tag;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

/** Потоковое копирование префикса NBT. Блокировки и состояние записи остаются в InvRestoreCache. */
final class SnapshotPrefix {
	private static final int MAX_NBT_DEPTH = 512;

	private SnapshotPrefix() {}

	/**
	 * Скопировать префикс списка {@code snapshots} из уже записанного файла в новый поток без разбора NBT в куче.
	 *
	 * @return {@code false}, если файл не подошёл (нет списка {@code snapshots} нужного размера).
	 */
	static boolean copy(Path sourceFile, int expectedCount, DataOutputStream out) throws IOException {
		byte[] buf = new byte[8192];
		try (DataInputStream in = new DataInputStream(
				new BufferedInputStream(new GZIPInputStream(Files.newInputStream(sourceFile), 16384), 16384))) {
			byte rootType = in.readByte();
			if (rootType != Tag.TAG_COMPOUND) return false;
			int rootNameLen = in.readUnsignedShort();
			skipExact(in, buf, rootNameLen);
			return findAndCopySnapshots(in, expectedCount, out, buf, true);
		}
	}

	private static boolean findAndCopySnapshots(DataInputStream in, int expectedCount, DataOutputStream out, byte[] buf,
			boolean allowEmptyWrapper) throws IOException {
		while (true) {
			byte type = in.readByte();
			if (type == Tag.TAG_END) return false;
			String name = in.readUTF();
			if (type == Tag.TAG_COMPOUND && name.isEmpty() && allowEmptyWrapper) {
				if (findAndCopySnapshots(in, expectedCount, out, buf, false)) return true;
			} else if (type == Tag.TAG_LIST && "snapshots".equals(name)) {
				byte elemType = in.readByte();
				int listSize = in.readInt();
				if (listSize < expectedCount || (expectedCount != 0 && elemType != Tag.TAG_COMPOUND)) return false;
				for (int i = 0; i < expectedCount; i++) {
					copyTagPayload(Tag.TAG_COMPOUND, in, out, buf, 0);
				}
				return true;
			} else {
				skipTagPayload(type, in, buf, 0);
			}
		}
	}

	private static void copyTagPayload(byte type, DataInputStream in, DataOutputStream out, byte[] buf, int depth)
			throws IOException {
		if (depth > MAX_NBT_DEPTH) throw new IOException("NBT nesting too deep");
		switch (type) {
			case Tag.TAG_BYTE -> out.writeByte(in.readByte());
			case Tag.TAG_SHORT -> out.writeShort(in.readShort());
			case Tag.TAG_INT -> out.writeInt(in.readInt());
			case Tag.TAG_LONG -> out.writeLong(in.readLong());
			case Tag.TAG_FLOAT -> out.writeFloat(in.readFloat());
			case Tag.TAG_DOUBLE -> out.writeDouble(in.readDouble());
			case Tag.TAG_BYTE_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 4L > Integer.MAX_VALUE) throw new IOException("bad byte array length");
				out.writeInt(len);
				copyExact(in, out, buf, len);
			}
			case Tag.TAG_STRING -> {
				int len = in.readUnsignedShort();
				if (len * 4L > Integer.MAX_VALUE) throw new IOException("bad string length");
				out.writeShort(len);
				copyExact(in, out, buf, len);
			}
			case Tag.TAG_LIST -> {
				byte elemType = in.readByte();
				int listSize = in.readInt();
				if (listSize < 0 || listSize * 4L > Integer.MAX_VALUE) throw new IOException("bad list size");
				out.writeByte(elemType);
				out.writeInt(listSize);
				for (int i = 0; i < listSize; i++) {
					copyTagPayload(elemType, in, out, buf, depth + 1);
				}
			}
			case Tag.TAG_COMPOUND -> {
				while (true) {
					byte memberType = in.readByte();
					if (memberType == Tag.TAG_END) break;
					out.writeByte(memberType);
					int nameLen = in.readUnsignedShort();
					if (nameLen * 4L > Integer.MAX_VALUE) throw new IOException("bad name length");
					out.writeShort(nameLen);
					copyExact(in, out, buf, nameLen);
					copyTagPayload(memberType, in, out, buf, depth + 1);
				}
				out.writeByte(Tag.TAG_END);
			}
			case Tag.TAG_INT_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 4L > Integer.MAX_VALUE) throw new IOException("bad int array length");
				out.writeInt(len);
				copyExact(in, out, buf, len * 4);
			}
			case Tag.TAG_LONG_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 8L > Integer.MAX_VALUE) throw new IOException("bad long array length");
				out.writeInt(len);
				copyExact(in, out, buf, len * 8);
			}
			default -> throw new IOException("unknown NBT tag type " + type);
		}
	}

	private static void skipTagPayload(byte type, DataInputStream in, byte[] buf, int depth) throws IOException {
		if (depth > MAX_NBT_DEPTH) throw new IOException("NBT nesting too deep");
		switch (type) {
			case Tag.TAG_BYTE -> in.readByte();
			case Tag.TAG_SHORT -> in.readShort();
			case Tag.TAG_INT -> in.readInt();
			case Tag.TAG_LONG -> in.readLong();
			case Tag.TAG_FLOAT -> in.readFloat();
			case Tag.TAG_DOUBLE -> in.readDouble();
			case Tag.TAG_BYTE_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 4L > Integer.MAX_VALUE) throw new IOException("bad byte array length");
				skipExact(in, buf, len);
			}
			case Tag.TAG_STRING -> {
				int len = in.readUnsignedShort();
				if (len * 4L > Integer.MAX_VALUE) throw new IOException("bad string length");
				skipExact(in, buf, len);
			}
			case Tag.TAG_LIST -> {
				byte elemType = in.readByte();
				int listSize = in.readInt();
				if (listSize < 0 || listSize * 4L > Integer.MAX_VALUE) throw new IOException("bad list size");
				for (int i = 0; i < listSize; i++) {
					skipTagPayload(elemType, in, buf, depth + 1);
				}
			}
			case Tag.TAG_COMPOUND -> {
				while (true) {
					byte memberType = in.readByte();
					if (memberType == Tag.TAG_END) break;
					int nameLen = in.readUnsignedShort();
					if (nameLen * 4L > Integer.MAX_VALUE) throw new IOException("bad name length");
					skipExact(in, buf, nameLen);
					skipTagPayload(memberType, in, buf, depth + 1);
				}
			}
			case Tag.TAG_INT_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 4L > Integer.MAX_VALUE) throw new IOException("bad int array length");
				skipExact(in, buf, len * 4);
			}
			case Tag.TAG_LONG_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 8L > Integer.MAX_VALUE) throw new IOException("bad long array length");
				skipExact(in, buf, len * 8);
			}
			default -> throw new IOException("unknown NBT tag type " + type);
		}
	}

	private static void copyExact(DataInputStream in, DataOutputStream out, byte[] buf, int count) throws IOException {
		int left = count;
		while (left > 0) {
			int n = in.read(buf, 0, Math.min(buf.length, left));
			if (n < 0) throw new EOFException("unexpected end of NBT stream");
			out.write(buf, 0, n);
			left -= n;
		}
	}

	private static void skipExact(DataInputStream in, byte[] buf, int count) throws IOException {
		int left = count;
		while (left > 0) {
			int n = in.read(buf, 0, Math.min(buf.length, left));
			if (n < 0) throw new EOFException("unexpected end of NBT stream");
			left -= n;
		}
	}
}
