package pw.rozb.mc.threads.ledger;

import pw.rozb.mc.threads.ledger.LedgerOptim.ActionReader;
import pw.rozb.mc.threads.ledger.LedgerOptim.Blacklist;
import pw.rozb.mc.threads.ledger.LedgerOptim.ConfigSource;
import net.minecraft.resources.Identifier;
import net.minecraft.server.players.NameAndId;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.List;

/** Связывание с необязательным Ledger только в момент включения интеграции. */
final class LedgerBridge {
	private LedgerBridge() {}

	@SuppressWarnings("unchecked")
	static ConfigSource resolveConfigSource() throws Throwable {
		Class<?> cfgKt = Class.forName("com.github.quiltservertools.ledger.config.LedgerConfigKt");
		Object cfg = cfgKt.getMethod("getConfig").invoke(null);
		if (cfg == null) throw new IllegalStateException("LedgerConfigKt.getConfig() is null");

		Class<?> specCls = Class.forName("com.github.quiltservertools.ledger.config.ActionsSpec");
		Object spec = specCls.getField("INSTANCE").get(null);
		Object typeItem = specCls.getMethod("getTypeBlacklist").invoke(spec);
		Object objItem = specCls.getMethod("getObjectBlacklist").invoke(spec);
		Object srcItem = specCls.getMethod("getSourceBlacklist").invoke(spec);
		Object worldItem = specCls.getMethod("getWorldBlacklist").invoke(spec);

		Class<?> itemCls = Class.forName("com.uchuhimo.konf.Item");
		Method getMethod = cfg.getClass().getMethod("get", itemCls);
		MethodHandle getter = MethodHandles.publicLookup().unreflect(getMethod);

		return () -> {
			List<String> types = (List<String>) getter.invoke(cfg, typeItem);
			List<Identifier> objects = (List<Identifier>) getter.invoke(cfg, objItem);
			List<String> sources = (List<String>) getter.invoke(cfg, srcItem);
			List<Identifier> worlds = (List<Identifier>) getter.invoke(cfg, worldItem);
			return Blacklist.of(types, objects, sources, worlds);
		};
	}

	static ActionReader resolveActionReader() throws Throwable {
		Class<?> actionCls = Class.forName("com.github.quiltservertools.ledger.actions.ActionType");
		MethodHandles.Lookup lookup = MethodHandles.publicLookup();
		MethodHandle getId = lookup.unreflect(actionCls.getMethod("getIdentifier"));
		MethodHandle getWorld = lookup.unreflect(actionCls.getMethod("getWorld"));
		MethodHandle getObj = lookup.unreflect(actionCls.getMethod("getObjectIdentifier"));
		MethodHandle getOldObj = lookup.unreflect(actionCls.getMethod("getOldObjectIdentifier"));
		MethodHandle getSource = lookup.unreflect(actionCls.getMethod("getSourceName"));
		MethodHandle getProfile = lookup.unreflect(actionCls.getMethod("getSourceProfile"));

		return new ActionReader() {
			@Override
			public String identifier(Object action) throws Throwable {
				return (String) getId.invoke(action);
			}

			@Override
			public Identifier world(Object action) throws Throwable {
				return (Identifier) getWorld.invoke(action);
			}

			@Override
			public Identifier objectId(Object action) throws Throwable {
				return (Identifier) getObj.invoke(action);
			}

			@Override
			public Identifier oldObjectId(Object action) throws Throwable {
				return (Identifier) getOldObj.invoke(action);
			}

			@Override
			public String sourceName(Object action) throws Throwable {
				return (String) getSource.invoke(action);
			}

			@Override
			public String playerName(Object action) throws Throwable {
				Object profile = getProfile.invoke(action);
				return profile instanceof NameAndId n ? n.name() : null;
			}
		};
	}
}
