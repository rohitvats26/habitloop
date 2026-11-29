<script lang="ts">
  import Topbar from '$lib/components/Topbar.svelte';
  import LoadingState from '$lib/components/LoadingState.svelte';
  import { onMount } from 'svelte';
  import { api, ApiError } from '$lib/api';
  import { formatIstDateTime } from '$lib/date';
  import { pushToast } from '$lib/stores/toast.svelte';
  import type { GoogleHealthStatus } from '$lib/types';

  // HabitLoop integrates with Google Health only (real OAuth — docs/10).
  let googleHealth = $state<GoogleHealthStatus | null>(null);
  let loading = $state(true);
  let ghBusy = $state(false);
  let ghSyncing = $state(false);
  let ghError = $state('');

  async function loadGoogleHealth() {
    loading = true;
    try {
      googleHealth = await api.integrations.googleHealth.status();
    } catch {
      googleHealth = null;
    } finally {
      loading = false;
    }
  }

  async function connectGoogleHealth() {
    ghError = '';
    ghBusy = true;
    try {
      const state = crypto.randomUUID();
      sessionStorage.setItem('gh_oauth_state', state);
      const { authorizeUrl } = await api.integrations.googleHealth.authorizeUrl(state);
      window.location.assign(authorizeUrl);
    } catch (e) {
      ghError = e instanceof ApiError ? e.message : 'Could not start Google Health connect';
      ghBusy = false;
    }
  }

  async function syncGoogleHealth() {
    ghSyncing = true;
    try {
      await api.integrations.googleHealth.sync();
      pushToast('Sync started — your latest data will appear shortly', 'success');
      await loadGoogleHealth();
    } catch (e) {
      pushToast(e instanceof ApiError ? e.message : 'Sync failed', 'error');
    } finally {
      ghSyncing = false;
    }
  }

  async function disconnectGoogleHealth() {
    if (!window.confirm('Disconnect Google Health? HabitLoop will stop syncing your data.')) return;
    ghBusy = true;
    try {
      await api.integrations.googleHealth.disconnect();
      pushToast('Google Health disconnected', 'info');
      await loadGoogleHealth();
    } catch (e) {
      pushToast(e instanceof ApiError ? e.message : 'Failed to disconnect', 'error');
    } finally {
      ghBusy = false;
    }
  }

  onMount(() => {
    void loadGoogleHealth();
  });
</script>

<Topbar title="Integrations" subtitle="Connect Google Health to sync your activity automatically." />
{#if ghError}<div class="error-banner" role="alert">{ghError}</div>{/if}

{#if loading}
  <LoadingState message="Loading your integrations…" />
{:else}
  <section class="card connect accent-top" aria-labelledby="gh-heading">
    <div class="connect-copy">
      <span class="icon-chip" aria-hidden="true"><svg viewBox="0 0 24 24"><path d="M12 2v20M5 7v10M19 7v10M8.5 4.5v15M15.5 4.5v15" /></svg></span>
      <div>
        <h2 id="gh-heading">Google Health</h2>
        {#if googleHealth?.connected}
          <p class="muted">Connected — syncs activity, sleep and heart rate{googleHealth.lastSyncAt ? ` · last sync ${formatIstDateTime(googleHealth.lastSyncAt)}` : ''}.</p>
        {:else}
          <p class="muted">Connect Google Health (OAuth) to sync steps, sleep and heart rate. Link Google Health in the mobile app first.</p>
        {/if}
      </div>
    </div>
    <div class="connect-row">
      {#if googleHealth?.connected}
        <button class="btn btn-primary" type="button" onclick={syncGoogleHealth} disabled={ghSyncing || ghBusy}>
          {ghSyncing ? 'Syncing…' : 'Sync now'}
        </button>
        <button class="btn" type="button" onclick={disconnectGoogleHealth} disabled={ghBusy || ghSyncing}>Disconnect</button>
      {:else}
        <button class="btn btn-primary" type="button" onclick={connectGoogleHealth} disabled={ghBusy}>
          {ghBusy ? 'Redirecting…' : 'Connect Google Health'}
        </button>
      {/if}
    </div>
  </section>

  {#if googleHealth?.connected}
    <div class="grid meta-grid">
      <div class="card meta-card">
        <span class="muted">Health user ID</span>
        <strong>{googleHealth.healthUserId ?? '—'}</strong>
      </div>
      <div class="card meta-card">
        <span class="muted">Connected (IST)</span>
        <strong>{googleHealth.connectedAt ? formatIstDateTime(googleHealth.connectedAt) : '—'}</strong>
      </div>
      <div class="card meta-card">
        <span class="muted">Last sync (IST)</span>
        <strong>{googleHealth.lastSyncAt ? formatIstDateTime(googleHealth.lastSyncAt) : '—'}</strong>
      </div>
    </div>
  {/if}
{/if}

<style>
  .connect { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 1rem; margin-bottom: 1.25rem; padding-top: 1.6rem; }
  .connect-copy { display: flex; align-items: center; gap: .9rem; min-width: min(100%, 320px); flex: 1; }
  .connect-copy h2 { margin: 0; font-size: 1.1rem; }
  .connect-copy p { margin: .15rem 0 0; font-size: .88rem; }
  .connect-row { display: flex; gap: .5rem; min-width: min(100%, 320px); }
  .meta-grid { grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr)); gap: 1rem; }
  .meta-card { display: grid; gap: .35rem; }
  .meta-card .muted { font-size: .78rem; }
  .meta-card strong { font-size: .95rem; word-break: break-all; }
</style>
