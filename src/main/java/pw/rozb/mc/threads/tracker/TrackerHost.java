package pw.rozb.mc.threads.tracker;

/** {@code NearbyEntityTracking} VMP с полем фазы трекера этого мира (миксин {@code TrackerNearbyMixin}). */
public interface TrackerHost {
	TrackerPhase rozbThreads$phase();

	void rozbThreads$phase(TrackerPhase p);
}
