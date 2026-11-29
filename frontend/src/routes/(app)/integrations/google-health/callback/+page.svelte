<script lang="ts">
  import { onMount } from 'svelte';
  import { goto } from '$app/navigation';
  import { api, ApiError } from '$lib/api';
  import { pushToast } from '$lib/stores/toast.svelte';
  import LoadingState from '$lib/components/LoadingState.svelte';

  let status = $state<'working' | 'error'>('working');
  let message = $state('Finishing your Google Health connection…');

  onMount(async () => {
    const params = new URLSearchParams(window.location.search);
    const stored = sessionStorage.getItem('gh_oauth_state');
    sessionStorage.removeItem('gh_oauth_state');

    const denied = params.get('error');
    const code = params.get('code');
    const state = params.get('state');

    if (denied) {
      status = 'error';
      message = 'Google authorization was cancelled or denied.';
      return;
    }
    if (!code) {
      status = 'error';
      message = 'No authorization code returned from Google.';
      return;
    }
    if (!stored || state !== stored) {
      status = 'error';
      message = 'Could not verify the request (state mismatch). Please try connecting again.';
      return;
    }

    try {
      await api.integrations.googleHealth.connect(code);
      pushToast('Google Health connected', 'success');
      await goto('/integrations');
    } catch (e) {
      status = 'error';
      message = e instanceof ApiError ? e.message : 'Could not complete the Google Health connection.';
    }
  });
</script>

{#if status === 'working'}
  <LoadingState message={message} />
{:else}
  <div class="card center" role="alert">
    <h2>Google Health connection failed</h2>
    <p class="muted">{message}</p>
    <a class="btn btn-primary" href="/integrations">Back to integrations</a>
  </div>
{/if}

<style>
  .center { display: grid; gap: 0.75rem; justify-items: start; max-width: 480px; margin: 3rem auto; }
</style>
