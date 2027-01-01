package pw.rozb.mc.threads.save;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Reflection-привязка {@link InvRestoreCache} к типам {@code invrestore} и {@code player-data-api}. */
final class InvRestoreBinding implements InvRestoreCache.Binding {
	private final Object targetStorage;
	private final Class<?> dataClass;
	private final MethodHandle formatGetter;
	private final MethodHandle snapshotsGetter;
	private final MethodHandle snapshotIdGetter;
	private final MethodHandle storageCodecGetter;
	private final Codec<Object> snapshotCodec;
	private final MethodHandle pathGetter;

	private InvRestoreBinding(Object targetStorage, Class<?> dataClass, MethodHandle formatGetter,
			MethodHandle snapshotsGetter, MethodHandle snapshotIdGetter, MethodHandle storageCodecGetter,
			Codec<Object> snapshotCodec, MethodHandle pathGetter) {
		this.targetStorage = targetStorage;
		this.dataClass = dataClass;
		this.formatGetter = formatGetter;
		this.snapshotsGetter = snapshotsGetter;
		this.snapshotIdGetter = snapshotIdGetter;
		this.storageCodecGetter = storageCodecGetter;
		this.snapshotCodec = snapshotCodec;
		this.pathGetter = pathGetter;
	}

	@SuppressWarnings("unchecked")
	static InvRestoreBinding resolve() throws ReflectiveOperationException {
		Class<?> invRestoreCls = Class.forName("io.github.misode.invrestore.InvRestore");
		Field storageField = invRestoreCls.getField("PLAYER_DATA_STORAGE");
		Object storage = storageField.get(null);
		if (storage == null) throw new IllegalStateException("InvRestore.PLAYER_DATA_STORAGE is null");

		Class<?> dataCls = Class.forName("io.github.misode.invrestore.data.PlayerSnapshotStorage");
		if (!dataCls.isRecord()) throw new IllegalStateException("PlayerSnapshotStorage is not a record");
		RecordComponent[] comps = dataCls.getRecordComponents();
		if (comps == null || comps.length != 2
				|| !comps[0].getName().equals("format") || comps[0].getType() != int.class
				|| !comps[1].getName().equals("snapshots") || !List.class.isAssignableFrom(comps[1].getType())) {
			throw new IllegalStateException("unexpected PlayerSnapshotStorage layout");
		}
		MethodHandles.Lookup lookup = MethodHandles.publicLookup();
		MethodHandle formatGetter = lookup.unreflect(comps[0].getAccessor());
		MethodHandle snapshotsGetter = lookup.unreflect(comps[1].getAccessor());

		Class<?> snapshotCls = Class.forName("io.github.misode.invrestore.data.Snapshot");
		MethodHandle snapshotIdGetter = lookup.unreflect(snapshotCls.getMethod("id"));
		Object rawSnapCodec = snapshotCls.getField("CODEC").get(null);
		if (!(rawSnapCodec instanceof Codec<?>)) {
			throw new IllegalStateException("Snapshot.CODEC is not a Codec");
		}
		Codec<Object> snapshotCodec = (Codec<Object>) rawSnapCodec;

		Class<?> apiCls = Class.forName("eu.pb4.playerdata.api.PlayerDataApi");
		Method getPathMethod = apiCls.getMethod("getPathFor", MinecraftServer.class, UUID.class);
		if (!Path.class.isAssignableFrom(getPathMethod.getReturnType())) {
			throw new IllegalStateException("PlayerDataApi.getPathFor return type mismatch");
		}
		MethodHandle pathGetter = lookup.unreflect(getPathMethod);

		Class<?> storageCls = Class.forName("eu.pb4.playerdata.api.storage.NbtCodecDataStorage");
		if (!storageCls.isInstance(storage)) {
			throw new IllegalStateException("PLAYER_DATA_STORAGE is not NbtCodecDataStorage");
		}
		Method codecMethod = storageCls.getMethod("codec");
		if (!Codec.class.isAssignableFrom(codecMethod.getReturnType())) {
			throw new IllegalStateException("NbtCodecDataStorage.codec return type mismatch");
		}
		MethodHandle storageCodecGetter = lookup.unreflect(codecMethod);

		return new InvRestoreBinding(storage, dataCls, formatGetter, snapshotsGetter, snapshotIdGetter,
			storageCodecGetter, snapshotCodec, pathGetter);
	}

	@Override
	public boolean matchesStorage(Object storage) {
		return storage == targetStorage;
	}

	@Override
	public boolean isExpectedData(Object settings) {
		return dataClass.isInstance(settings);
	}

	@Override
	public int format(Object settings) {
		try {
			return (int) formatGetter.invoke(settings);
		} catch (Throwable t) {
			throw sneaky(t);
		}
	}

	@Override
	public List<?> snapshots(Object settings) {
		try {
			return (List<?>) snapshotsGetter.invoke(settings);
		} catch (Throwable t) {
			throw sneaky(t);
		}
	}

	@Override
	public Object snapshotKey(Object snapshot) {
		if (snapshot == null) return null;
		try {
			return snapshotIdGetter.invoke(snapshot);
		} catch (Throwable t) {
			throw sneaky(t);
		}
	}

	@Override
	@SuppressWarnings("unchecked")
	public Codec<Object> storageCodec(Object storage) {
		try {
			return (Codec<Object>) storageCodecGetter.invoke(storage);
		} catch (Throwable t) {
			throw sneaky(t);
		}
	}

	@Override
	public Codec<Object> snapshotCodec() {
		return snapshotCodec;
	}

	@Override
	public Path fileFor(MinecraftServer server, UUID uuid) {
		try {
			Path dir = (Path) pathGetter.invoke(server, uuid);
			return dir.resolve("invrestore.dat");
		} catch (Throwable t) {
			throw sneaky(t);
		}
	}

	@Override
	public DynamicOps<Tag> nbtOps(MinecraftServer server) {
		return server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
	}

	private static RuntimeException sneaky(Throwable t) {
		if (t instanceof RuntimeException re) return re;
		if (t instanceof Error err) throw err;
		return new RuntimeException(t);
	}
}
