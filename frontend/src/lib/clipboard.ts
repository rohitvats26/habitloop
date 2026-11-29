export async function copyToClipboard(value: string): Promise<void> {
  // Preferred path: the async Clipboard API. Only available in a secure context
  // (HTTPS or localhost) and when the user hasn't blocked clipboard permission.
  if (navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(value);
      return;
    } catch {
      // fall through to the legacy path (insecure context, permission denied, etc.)
    }
  }
  if (legacyCopy(value)) {
    return;
  }
  throw new Error('Clipboard access is unavailable. Copy the value manually.');
}

/** Fallback for browsers/contexts without the Clipboard API: a hidden textarea + execCommand('copy'). */
function legacyCopy(value: string): boolean {
  if (typeof document === 'undefined') {
    return false;
  }
  const textarea = document.createElement('textarea');
  textarea.value = value;
  textarea.setAttribute('readonly', '');
  textarea.style.position = 'fixed';
  textarea.style.top = '-9999px';
  textarea.style.opacity = '0';
  document.body.appendChild(textarea);

  const selection = document.getSelection();
  const previousRange = selection && selection.rangeCount > 0 ? selection.getRangeAt(0) : null;

  textarea.select();
  textarea.setSelectionRange(0, value.length);

  let ok = false;
  try {
    ok = document.execCommand('copy');
  } catch {
    ok = false;
  }

  document.body.removeChild(textarea);
  if (selection && previousRange) {
    selection.removeAllRanges();
    selection.addRange(previousRange);
  }
  return ok;
}
