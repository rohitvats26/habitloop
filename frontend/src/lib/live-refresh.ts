/**
 * Live refresh for pages that must reflect asynchronous backend work.
 *
 * Session 2 requires "dynamic dashboard updates after each activity log or external device event".
 * A wearable event travels Integration -> EventBridge -> Lambda -> Activity -> Analytics, so it lands
 * seconds AFTER the user's last click. The dashboard therefore (a) re-fetches while the tab is visible,
 * (b) re-fetches as soon as the user comes back to the tab, and (c) schedules short follow-up fetches
 * after a local log, because analytics are updated asynchronously from the activity.logged event.
 */

export interface VisibilityTarget {
  visibilityState: string;
  addEventListener(type: 'visibilitychange', listener: () => void): void;
  removeEventListener(type: 'visibilitychange', listener: () => void): void;
}

export interface LiveRefreshOptions {
  /** Poll period while the tab is visible. */
  intervalMs?: number;
  /** Never refresh twice within this window (focus + interval can coincide). */
  minGapMs?: number;
  /** Injectable for tests; defaults to the browser document. */
  target?: VisibilityTarget;
  now?: () => number;
}

export const DEFAULT_LIVE_INTERVAL_MS = 20_000;
export const DEFAULT_MIN_GAP_MS = 5_000;
/** Delays after a local activity log, covering analytics / challenge-progress propagation. */
export const FOLLOW_UP_DELAYS_MS = [3_000, 10_000] as const;

/** Starts polling; returns a stop function. Safe to call during SSR (returns a no-op). */
export function startLiveRefresh(refresh: () => void | Promise<void>, options: LiveRefreshOptions = {}): () => void {
  const target = options.target ?? (typeof document === 'undefined' ? undefined : document);
  if (!target) return () => {};
  const intervalMs = options.intervalMs ?? DEFAULT_LIVE_INTERVAL_MS;
  const minGapMs = options.minGapMs ?? DEFAULT_MIN_GAP_MS;
  const now = options.now ?? Date.now;
  let last = now();

  const run = () => {
    if (target.visibilityState !== 'visible') return;
    const t = now();
    if (t - last < minGapMs) return;
    last = t;
    void Promise.resolve(refresh()).catch(() => {
      /* a failed background refresh must never break the page; the next tick retries */
    });
  };

  const timer = setInterval(run, intervalMs);
  target.addEventListener('visibilitychange', run);
  return () => {
    clearInterval(timer);
    target.removeEventListener('visibilitychange', run);
  };
}

/** Runs `refresh` after each delay; returns a cancel function. */
export function scheduleFollowUps(
  refresh: () => void | Promise<void>,
  delaysMs: readonly number[] = FOLLOW_UP_DELAYS_MS
): () => void {
  const timers = delaysMs.map((ms) =>
    setTimeout(() => {
      void Promise.resolve(refresh()).catch(() => {});
    }, ms)
  );
  return () => timers.forEach(clearTimeout);
}
