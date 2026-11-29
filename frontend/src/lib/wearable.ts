// Latest Google Health (wearable) values for the dashboard widgets.
import { api } from './api';

export interface WearableReading {
  value: number;
  occurredAt: string;
}

export interface WearableVitals {
  steps?: WearableReading;
  sleepMinutes?: WearableReading;
  restingHr?: WearableReading;
}

async function latest(type: string): Promise<WearableReading | undefined> {
  try {
    const page = await api.activity.log({ type, size: 1, sort: 'occurredAt,desc' });
    const row = page.content[0];
    if (!row || row.value == null) return undefined;
    return { value: row.value, occurredAt: row.occurredAt };
  } catch {
    return undefined;
  }
}

export async function loadWearableVitals(): Promise<WearableVitals> {
  const [steps, sleepMinutes, restingHr] = await Promise.all([
    latest('ACTIVITY'),
    latest('SLEEP'),
    latest('HEART_RATE')
  ]);
  return { steps, sleepMinutes, restingHr };
}

export function hasVitals(v: WearableVitals | null): boolean {
  return !!v && !!(v.steps || v.sleepMinutes || v.restingHr);
}

export function formatSteps(value: number): string {
  return Math.round(value).toLocaleString('en-IN');
}

export function formatSleep(minutes: number): string {
  const total = Math.max(0, Math.round(minutes));
  const h = Math.floor(total / 60);
  const m = total % 60;
  return m ? `${h}h ${m}m` : `${h}h`;
}

export function formatHeartRate(value: number): string {
  return `${Math.round(value)} bpm`;
}
