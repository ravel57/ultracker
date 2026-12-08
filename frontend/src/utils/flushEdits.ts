export type ActiveFieldFlusher = (opts: { keepalive: boolean }) => Promise<void> | void;

const flushers = new Set<ActiveFieldFlusher>();
let listenersAttached = false;

function attachLifecycleListeners() {
  if (listenersAttached || typeof window === 'undefined') return;
  listenersAttached = true;

  window.addEventListener('pagehide', () => {
    void flushActiveFields(true);
  });

  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden') {
      void flushActiveFields(true);
    }
  });
}

export function registerActiveFieldFlusher(fn: ActiveFieldFlusher): () => void {
  attachLifecycleListeners();
  flushers.add(fn);
  return () => {
    flushers.delete(fn);
  };
}

export async function flushActiveFields(keepalive = false): Promise<void> {
  const pending: Promise<void>[] = [];
  for (const fn of [...flushers]) {
    try {
      const res = fn({ keepalive });
      if (res && typeof (res as Promise<void>).then === 'function') {
        pending.push(res.catch(() => {}));
      }
    } catch {
      // Never block navigation or unload due to a flusher error
    }
  }
  if (!keepalive && pending.length > 0) {
    await Promise.all(pending);
  }
}
