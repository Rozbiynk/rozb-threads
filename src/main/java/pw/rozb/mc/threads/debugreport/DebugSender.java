package pw.rozb.mc.threads.debugreport;

import com.google.gson.JsonObject;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Отправка пачек: свой поток-демон {@code rozb-threads-debug-report}, HTTPS POST, JSON в gzip, таймаут 10 с. Тик сервера
 * никогда не ждёт: поток только читает буфер. Пачка — раз в период; по запросу сбоя — сразу пачка {@code crash} со всем
 * буфером (не чаще раза в минуту); при остановке — {@code stop}. Ошибка сети — одна строка WARN не чаще раза в
 * 10 минут, повтор со следующей пачкой (неотправленное остаётся в буфере, отдельно не копится).
 */
public final class DebugSender {
	public static final int TIMEOUT_MILLIS = 10_000;
	static final long WARN_GAP_MILLIS = 10 * 60_000L;
	static final long CRASH_GAP_MILLIS = 60_000L;

	private final DebugBuffer buffer;
	private final Supplier<JsonObject> statics;
	private final String server, userAgent;
	private final URI endpoint;
	private final long periodMillis;
	private final LongSupplier clock;
	private final Logger log;
	private final String instance = UUID.randomUUID().toString();
	private final Object lock = new Object();
	/** Раз в секунду в потоке отправки (проверка зависшего тика); может быть {@code null}. */
	private final Runnable everySecond;
	private volatile int limitBytes = DebugBatch.LIMIT_BYTES;

	// под lock
	private boolean crashPending, stopping;
	private Thread thread;

	// только поток отправки (или тест, пока потока нет): sendOnce синхронизирован
	private long seq;
	private String sentStatic;
	private long lastWarn = Long.MIN_VALUE / 2;
	private long lastCrash = Long.MIN_VALUE / 2;
	private volatile boolean lastFailed;
	private volatile int sent, failed;

	public DebugSender(DebugBuffer buffer, Supplier<JsonObject> statics, String server, String endpoint, String version,
			long periodMillis, LongSupplier clock, Logger log, Runnable everySecond) {
		this.buffer = buffer;
		this.statics = statics;
		this.server = server;
		this.endpoint = URI.create(endpoint);
		this.userAgent = "rozb-threads/" + version;
		this.periodMillis = periodMillis;
		this.clock = clock;
		this.log = log;
		this.everySecond = everySecond;
	}

	public String instance() {
		return instance;
	}

	/** Предел пачки в gzip (для тестов). */
	void limitBytes(int bytes) {
		limitBytes = bytes;
	}

	public int sentCount() {
		return sent;
	}

	public int failedCount() {
		return failed;
	}

	public void start() {
		synchronized (lock) {
			if (thread != null) return;
			thread = new Thread(this::loop, "rozb-threads-debug-report");
			thread.setDaemon(true);
			thread.setPriority(Thread.MIN_PRIORITY);
			thread.start();
		}
	}

	/** Сбой: пачка {@code crash} со всем буфером — как можно скорее (не чаще раза в минуту). */
	public void requestCrash() {
		synchronized (lock) {
			crashPending = true;
			lock.notifyAll();
		}
	}

	/**
	 * Остановка сервера: неотправленный сбой и финальная пачка {@code stop}; ждать не дольше {@code waitMillis}. Потока
	 * не было — ничего. Возвращает, закончил ли поток.
	 */
	public boolean stop(long waitMillis) {
		Thread t;
		synchronized (lock) {
			stopping = true;
			lock.notifyAll();
			t = thread;
		}
		if (t == null) return true;
		// прошлая отправка не прошла — сеть, скорее всего, лежит: остановку сервера надолго не держать
		long wait = lastFailed ? Math.min(waitMillis, 3_000) : waitMillis;
		try {
			t.join(wait);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return !t.isAlive();
	}

	/** Как часто просыпается поток: медленный тик ловится по порогу от 200 мс, раз в секунду его пропускали бы. */
	static final long WAKE_MILLIS = 250L;

	private void loop() {
		long next = clock.getAsLong() + periodMillis;
		while (true) {
			boolean crash, stop;
			synchronized (lock) {
				// сбой ждёт своей минуты так же, раз в секунду: без ожидания поток крутился бы вхолостую
				if (!stopping && !(crashPending && clock.getAsLong() - lastCrash >= CRASH_GAP_MILLIS)) {
					try {
						lock.wait(WAKE_MILLIS);
					} catch (InterruptedException e) {
						return;
					}
				}
				stop = stopping;
			}
			try {
				if (everySecond != null && !stop) everySecond.run();
				long now = clock.getAsLong();
				synchronized (lock) {
					crash = crashPending && (stop || now - lastCrash >= CRASH_GAP_MILLIS);
					if (crash) crashPending = false;
				}
				if (crash) {
					lastCrash = now;
					sendOnce("crash", true);
				}
				if (stop) {
					sendOnce("stop", false);
					return;
				}
				if (now >= next) {
					sendOnce("batch", false);
					next = now + periodMillis;
				}
			} catch (Throwable e) {
				// поток отправки не должен умирать молча: строка в лог (с тем же пределом) и дальше
				warn("ошибка потока отправки: " + e.getClass().getSimpleName());
				if (stop) return;
			}
		}
	}

	/**
	 * Собрать и отправить пачку: {@code full} — весь буфер (сбой), иначе неотправленное. Успех — курсор буфера сдвигается.
	 */
	public synchronized boolean sendOnce(String kind, boolean full) {
		long now = clock.getAsLong();
		DebugBuffer.Snapshot snap = buffer.take(full, now);
		JsonObject st = statics == null ? null : statics.get();
		String stText = st == null ? null : DebugBatch.toJsonString(st);
		boolean withStatic = st != null && !stText.equals(sentStatic);
		DebugBatch.Encoded enc = DebugBatch.encode(kind, server, instance, seq++, now, withStatic ? st : null, snap.summaries(),
			snap.events(), limitBytes);
		try {
			int code = post(enc.gzip());
			if (code / 100 != 2) throw new IOException("HTTP " + code);
			buffer.commit(snap);
			if (enc.withStatic()) sentStatic = stText;
			lastFailed = false;
			sent++;
			return true;
		} catch (IOException | RuntimeException e) {
			lastFailed = true;
			failed++;
			String why = e.getMessage() != null && e.getMessage().startsWith("HTTP ") ? e.getMessage() : e.getClass().getSimpleName();
			warn("пачка не отправлена (" + why + "), повтор со следующей");
			return false;
		}
	}

	private void warn(String what) {
		long now = clock.getAsLong();
		if (now - lastWarn < WARN_GAP_MILLIS) return;
		lastWarn = now;
		if (log != null) log.warn("Отладочный режим: {} (следующая такая строка — не раньше чем через 10 минут)", what);
	}

	private int post(byte[] body) throws IOException {
		HttpURLConnection c = (HttpURLConnection) endpoint.toURL().openConnection();
		try {
			c.setConnectTimeout(TIMEOUT_MILLIS);
			c.setReadTimeout(TIMEOUT_MILLIS);
			c.setInstanceFollowRedirects(false);
			c.setUseCaches(false);
			c.setDoOutput(true);
			c.setRequestMethod("POST");
			c.setRequestProperty("Content-Type", "application/json");
			c.setRequestProperty("Content-Encoding", "gzip");
			c.setRequestProperty("User-Agent", userAgent);
			c.setFixedLengthStreamingMode(body.length);
			try (OutputStream out = c.getOutputStream()) {
				out.write(body);
			}
			int code = c.getResponseCode();
			// ответ дочитать, чтобы соединение могло переиспользоваться; содержимое не нужно
			try (InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream()) {
				if (in != null) in.readNBytes(64 * 1024);
			}
			return code;
		} finally {
			c.disconnect();
		}
	}
}
