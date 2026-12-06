package pw.rozb.mc.threads.debugreport;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * Пачка отладочной отправки, схема 1 (документацию проекта):
 * <pre>
 * {"schema":1,"kind":"batch"|"crash"|"stop","server":…,"instance":…,"seq":…,"sentAt":…,"static":{…}|null,
 * "summaries":[{"t","ticks","mspt":{"med","p95","p99","max"},"phases":{…},"areas"|null,"entities","players",
 * "hotArea":{…}|null}],
 * "events":[{"t","type","count","msg","stack":[…],"entity","dim","ax","az"}]}
 * </pre>
 * Неизвестное в событии — {@code null}. Тело — JSON в gzip; больше предела — обрезается: сначала старые сводки, потом
 * старые события, в последнюю очередь static. Чистая Java.
 */
public final class DebugBatch {
	public static final int SCHEMA = 1;
	/** Предел пачки в gzip. */
	public static final int LIMIT_BYTES = 1 << 20;

	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

	/** Готовое тело: gzip, сколько сводок и событий в него вошло и был ли static. */
	public record Encoded(byte[] gzip, int summaries, int events, boolean withStatic) {
	}

	private DebugBatch() {
	}

	public static JsonObject json(String kind, String server, String instance, long seq, long sentAt, JsonObject stat,
			List<DebugBuffer.Summary> summaries, List<DebugBuffer.Event> events) {
		JsonObject o = new JsonObject();
		o.addProperty("schema", SCHEMA);
		o.addProperty("kind", kind);
		o.addProperty("server", server);
		o.addProperty("instance", instance);
		o.addProperty("seq", seq);
		o.addProperty("sentAt", sentAt);
		o.add("static", stat == null ? JsonNull.INSTANCE : stat);
		JsonArray ss = new JsonArray();
		for (DebugBuffer.Summary s : summaries) ss.add(summary(s));
		o.add("summaries", ss);
		JsonArray es = new JsonArray();
		for (DebugBuffer.Event e : events) es.add(event(e));
		o.add("events", es);
		return o;
	}

	static JsonObject summary(DebugBuffer.Summary s) {
		JsonObject o = new JsonObject();
		o.addProperty("t", s.t());
		o.addProperty("ticks", s.ticks());
		JsonObject m = new JsonObject();
		m.addProperty("med", s.med());
		m.addProperty("p95", s.p95());
		m.addProperty("p99", s.p99());
		m.addProperty("max", s.max());
		o.add("mspt", m);
		JsonObject ph = new JsonObject();
		for (Map.Entry<String, Double> e : s.phases().entrySet()) ph.addProperty(e.getKey(), e.getValue());
		o.add("phases", ph);
		o.add("areas", s.areas() == null ? JsonNull.INSTANCE : new JsonPrimitive(s.areas()));
		o.addProperty("entities", s.entities());
		o.addProperty("players", s.players());
		if (s.hotArea() == null) {
			o.add("hotArea", JsonNull.INSTANCE);
		} else {
			JsonObject h = new JsonObject();
			h.add("dim", str(s.hotArea().dim()));
			h.addProperty("ax", s.hotArea().ax());
			h.addProperty("az", s.hotArea().az());
			h.addProperty("ms", s.hotArea().ms());
			o.add("hotArea", h);
		}
		if (s.gc() != null) {
			JsonObject g = new JsonObject();
			g.addProperty("count", s.gc().count());
			g.addProperty("ms", s.gc().ms());
			o.add("gc", g);
		}
		return o;
	}

	static JsonObject event(DebugBuffer.Event e) {
		JsonObject o = new JsonObject();
		o.addProperty("t", e.t());
		o.addProperty("type", e.type());
		o.addProperty("count", e.count());
		o.addProperty("msg", e.msg() == null ? "" : e.msg());
		JsonArray st = new JsonArray();
		for (String f : e.stack()) st.add(f);
		o.add("stack", st);
		o.add("entity", str(e.entity()));
		o.add("dim", str(e.dim()));
		o.add("ax", e.ax() == null ? JsonNull.INSTANCE : new JsonPrimitive(e.ax()));
		o.add("az", e.az() == null ? JsonNull.INSTANCE : new JsonPrimitive(e.az()));
		return o;
	}

	private static com.google.gson.JsonElement str(String s) {
		return s == null ? JsonNull.INSTANCE : new JsonPrimitive(s);
	}

	/** JSON пачки в gzip не больше {@code limit} байт; лишнее обрезается (см. описание класса). */
	public static Encoded encode(String kind, String server, String instance, long seq, long sentAt, JsonObject stat,
			List<DebugBuffer.Summary> summaries, List<DebugBuffer.Event> events, int limit) {
		List<DebugBuffer.Summary> ss = new ArrayList<>(summaries);
		List<DebugBuffer.Event> es = new ArrayList<>(events);
		JsonObject st = stat;
		while (true) {
			byte[] gz = gzip(GSON.toJson(json(kind, server, instance, seq, sentAt, st, ss, es)));
			if (gz.length <= limit) return new Encoded(gz, ss.size(), es.size(), st != null);
			// убирать понемногу: десятая часть за раз, но не меньше одной записи
			if (!ss.isEmpty()) {
				ss.subList(0, Math.max(1, ss.size() / 10)).clear();
			} else if (!es.isEmpty()) {
				es.subList(0, Math.max(1, es.size() / 10)).clear();
			} else if (st != null) {
				st = null;
			} else {
				return new Encoded(gz, 0, 0, false);
			}
		}
	}

	public static String toJsonString(JsonObject o) {
		return GSON.toJson(o);
	}

	static byte[] gzip(String json) {
		ByteArrayOutputStream bo = new ByteArrayOutputStream(Math.max(256, json.length() / 4));
		try (GZIPOutputStream gz = new GZIPOutputStream(bo)) {
			gz.write(json.getBytes(StandardCharsets.UTF_8));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return bo.toByteArray();
	}
}
