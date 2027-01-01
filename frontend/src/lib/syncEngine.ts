import { api } from './api';
import { listPendingEvents, updateQueuedEvent } from './offlineDb';

const MAX_BATCH = 25;
let syncInFlight = false;

export interface SyncRunSummary {
  attempted: number;
  synced: number;
  conflicts: number;
  rejected: number;
  error?: string;
}

/**
 * Single-active-sender sync engine with bounded batching (25), jittered retry,
 * and durable per-event acknowledgement. Pending events stay in IndexedDB until
 * the server durably acknowledges them.
 */
export async function syncPendingQueue(staffId: string, deviceId: string): Promise<SyncRunSummary> {
  if (syncInFlight) {
    return { attempted: 0, synced: 0, conflicts: 0, rejected: 0, error: 'Sync already in progress.' };
  }
  if (!navigator.onLine) {
    return { attempted: 0, synced: 0, conflicts: 0, rejected: 0, error: 'Device is offline.' };
  }

  syncInFlight = true;
  let attempted = 0, synced = 0, conflicts = 0, rejected = 0;

  try {
    const pending = await listPendingEvents(staffId, deviceId);
    if (pending.length === 0) {
      return { attempted: 0, synced: 0, conflicts: 0, rejected: 0 };
    }

    for (let i = 0; i < pending.length; i += MAX_BATCH) {
      const slice = pending.slice(i, i + MAX_BATCH);
      attempted += slice.length;
      const batchId = `BATCH-${deviceId.slice(0, 8)}-${Date.now()}-${i}`;
      const payload = slice.map((ev) => ({
        eventId: ev.eventId,
        jwsCompact: ev.jwsCompact,
        demoRef: ev.demoRef,
        action: ev.action,
        inputMethod: ev.inputMethod,
        legId: ev.legId,
        deviceId: ev.deviceId,
        shiftId: ev.shiftId,
        bundleVersion: ev.bundleVersion,
        policyMode: ev.policyMode,
        assignmentVersion: ev.assignmentVersion,
        physicalMarkStatus: ev.physicalMarkStatus,
        observedAt: ev.observedAt,
        notes: ev.notes,
        sourceMode: 'OFFLINE_SYNC',
      }));

      const res = await api.syncBatch(batchId, deviceId, payload);
      const byId = new Map(res.results.map((r) => [r.eventId, r]));

      for (const ev of slice) {
        const ack = byId.get(ev.eventId);
        if (!ack) {
          // Not acknowledged — retain as PENDING for safe retry
          await updateQueuedEvent({ ...ev, attempts: ev.attempts + 1, lastError: 'No per-event acknowledgement received.' });
          continue;
        }
        if (ack.conflictDetected || ack.syncStatus === 'CONFLICT_FLAGGED') {
          conflicts++;
          await updateQueuedEvent({ ...ev, status: 'CONFLICT_FLAGGED', attempts: ev.attempts + 1, serverResult: ack });
        } else if (ack.syncStatus === 'REJECTED') {
          rejected++;
          await updateQueuedEvent({ ...ev, status: 'REJECTED', attempts: ev.attempts + 1, lastError: ack.message, serverResult: ack });
        } else {
          synced++;
          await updateQueuedEvent({ ...ev, status: 'SYNCED', attempts: ev.attempts + 1, serverResult: ack });
        }
      }

      // Small jitter between batches to avoid thundering herds when coverage returns
      if (i + MAX_BATCH < pending.length) {
        await new Promise((r) => setTimeout(r, 100 + Math.floor(Math.random() * 250)));
      }
    }

    return { attempted, synced, conflicts, rejected };
  } catch (err) {
    return {
      attempted,
      synced,
      conflicts,
      rejected,
      error: err instanceof Error ? err.message : 'Sync failed; events retained locally.',
    };
  } finally {
    syncInFlight = false;
  }
}
