import { describe, expect, it, vi, beforeEach } from 'vitest';

vi.mock('./api', () => ({ api: { activity: { log: vi.fn() } } }));

import { api } from './api';
import {
  loadWearableVitals,
  hasVitals,
  formatSteps,
  formatSleep,
  formatHeartRate
} from './wearable';

const log = api.activity.log as unknown as ReturnType<typeof vi.fn>;

describe('wearable formatters', () => {
  it('formats steps with grouping and rounding', () => {
    expect(formatSteps(500)).toBe('500');
    expect(formatSteps(8421.6)).toBe('8,422');
  });

  it('formats sleep minutes as hours/minutes', () => {
    expect(formatSleep(420)).toBe('7h');
    expect(formatSleep(430)).toBe('7h 10m');
    expect(formatSleep(0)).toBe('0h');
  });

  it('formats resting heart rate', () => {
    expect(formatHeartRate(59.6)).toBe('60 bpm');
  });

  it('hasVitals is true only when at least one reading exists', () => {
    expect(hasVitals(null)).toBe(false);
    expect(hasVitals({})).toBe(false);
    expect(hasVitals({ steps: { value: 1, occurredAt: 'x' } })).toBe(true);
  });
});

describe('loadWearableVitals', () => {
  // Braces matter: a function RETURNED from beforeEach is run by vitest as a cleanup hook (it would call the mock with no args).
  beforeEach(() => {
    log.mockReset();
  });

  it('maps the latest value per type and omits missing ones', async () => {
    log.mockImplementation(async ({ type }: { type: string }) => {
      if (type === 'ACTIVITY') return { content: [{ value: 8000, occurredAt: '2026-11-27T12:00:00+05:30' }] };
      if (type === 'SLEEP') return { content: [{ value: 420, occurredAt: '2026-11-27T12:00:00+05:30' }] };
      return { content: [] }; // HEART_RATE: none
    });

    const vitals = await loadWearableVitals();

    expect(vitals.steps?.value).toBe(8000);
    expect(vitals.sleepMinutes?.value).toBe(420);
    expect(vitals.restingHr).toBeUndefined();
  });

  it('returns undefined for a type when the request fails', async () => {
    log.mockRejectedValue(new Error('boom'));
    const vitals = await loadWearableVitals();
    expect(vitals.steps).toBeUndefined();
    expect(vitals.sleepMinutes).toBeUndefined();
    expect(vitals.restingHr).toBeUndefined();
  });
});
