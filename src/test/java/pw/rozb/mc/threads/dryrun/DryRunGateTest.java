package pw.rozb.mc.threads.dryrun;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DryRunGateTest {
	@Test
	void dryRunOnlyWithKeyAndNotInStatsOnly(@TempDir Path dir) throws Exception {
		Path f = dir.resolve("config.json");
		assertFalse(DryRunGate.read(f));
		Files.writeString(f, "{\"dryRun\":true}");
		assertTrue(DryRunGate.read(f));
		// режим «только статистика» сильнее: точки сухого прогона в тик не ставятся
		Files.writeString(f, "{\"dryRun\":true,\"statsOnly\":true}");
		assertFalse(DryRunGate.read(f));
		// ключ не true/false — как у разбора конфига: режим не включён, dryRun действует
		Files.writeString(f, "{\"dryRun\":true,\"statsOnly\":\"true\"}");
		assertTrue(DryRunGate.read(f));
		Files.writeString(f, "{\"dryRun\":true,\"statsOnly\":false}");
		assertTrue(DryRunGate.read(f));
	}
}
