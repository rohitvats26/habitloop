import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { scheduleFollowUps, startLiveRefresh, type VisibilityTarget } from './live-refresh';

function fakeDoc(state = 'visible') {
  const listeners = new Set<() => void>();
  const doc: VisibilityTarget & { setState(s: string): void; fire(): void } = {
    visibilityState: state,
    addEventListener: (_t, l) => void listeners.add(l),
    removeEventListener: (_t, l) => void listeners.delete(l),
    setState(s) {
      doc.visibilityState = s;
    },
    fire() {
      listeners.forEach((l) => l());
    }
  };
  return { doc, listeners };
}

describe('startLiveRefresh', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('refreshes on every interval while the tab is visible', () => {
    const { doc } = fakeDoc();
    const refresh = vi.fn();
    const stop = startLiveRefresh(refresh, { intervalMs: 1000, minGapMs: 0, target: doc });
    vi.advanceTimersByTime(3000);
    expect(refresh).toHaveBeenCalledTimes(3);
    stop();
  });

  it('does not poll while the tab is hidden', () => {
    const { doc } = fakeDoc('hidden');
    const refresh = vi.fn();
    startLiveRefresh(refresh, { intervalMs: 1000, minGapMs: 0, target: doc });
    vi.advanceTimersByTime(5000);
    expect(refresh).not.toHaveBeenCalled();
  });

  it('refreshes immediately when the tab becomes visible again', () => {
    const { doc } = fakeDoc('hidden');
    const refresh = vi.fn();
    let t = 0;
    startLiveRefresh(refresh, { intervalMs: 60_000, minGapMs: 5000, target: doc, now: () => t });
    t = 10_000;
    doc.setState('visible');
    doc.fire();
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('suppresses refreshes closer together than minGapMs', () => {
    const { doc } = fakeDoc();
    const refresh = vi.fn();
    let t = 0;
    startLiveRefresh(refresh, { intervalMs: 60_000, minGapMs: 5000, target: doc, now: () => t });
    t = 6000;
    doc.fire();
    t = 7000;
    doc.fire(); // within the gap of the previous run
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('stop() clears the timer and the listener', () => {
    const { doc, listeners } = fakeDoc();
    const refresh = vi.fn();
    const stop = startLiveRefresh(refresh, { intervalMs: 1000, minGapMs: 0, target: doc });
    stop();
    vi.advanceTimersByTime(5000);
    expect(refresh).not.toHaveBeenCalled();
    expect(listeners.size).toBe(0);
  });

  it('swallows refresh failures so the page keeps polling', async () => {
    const { doc } = fakeDoc();
    const refresh = vi.fn().mockRejectedValue(new Error('boom'));
    startLiveRefresh(refresh, { intervalMs: 1000, minGapMs: 0, target: doc });
    vi.advanceTimersByTime(2000);
    await vi.runAllTicks();
    expect(refresh).toHaveBeenCalledTimes(2);
  });
});

describe('scheduleFollowUps', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('fires after each delay and can be cancelled', () => {
    const refresh = vi.fn();
    const cancel = scheduleFollowUps(refresh, [100, 300]);
    vi.advanceTimersByTime(150);
    expect(refresh).toHaveBeenCalledTimes(1);
    cancel();
    vi.advanceTimersByTime(1000);
    expect(refresh).toHaveBeenCalledTimes(1);
  });
});
