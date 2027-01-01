import { openDB, type DBSchema, type IDBPDatabase } from 'idb';
import type { QueuedScanEvent, VerificationBundle } from './types';

interface RailSecureDB extends DBSchema {
  bundles: {
    key: string; // `${staffId}::${deviceId}`
    value: VerificationBundle & { ownerKey: string; savedAt: string };
  };
  queue: {
    key: string; // eventId
    value: QueuedScanEvent & { ownerKey: string };
    indexes: { 'by-owner': string; 'by-status': string };
  };
  meta: {
    key: string;
    value: { key: string; value: string };
  };
}

const DB_NAME = 'railsecure-v2-offline';
const DB_VERSION = 1;
const MAX_STORED_EVENTS = 1000;

let dbPromise: Promise<IDBPDatabase<RailSecureDB>> | null = null;

function getDb() {
  if (!dbPromise) {
    dbPromise = openDB<RailSecureDB>(DB_NAME, DB_VERSION, {
      upgrade(db) {
        if (!db.objectStoreNames.contains('bundles')) {
          db.createObjectStore('bundles', { keyPath: 'ownerKey' });
        }
        if (!db.objectStoreNames.contains('queue')) {
          const q = db.createObjectStore('queue', { keyPath: 'eventId' });
          q.createIndex('by-owner', 'ownerKey');
          q.createIndex('by-status', 'status');
        }
        if (!db.objectStoreNames.contains('meta')) {
          db.createObjectStore('meta', { keyPath: 'key' });
        }
      },
    });
  }
  return dbPromise;
}

export function ownerKey(staffId: string, deviceId: string): string {
  return `${staffId}::${deviceId}`;
}

export async function saveBundle(staffId: string, deviceId: string, bundle: VerificationBundle): Promise<void> {
  const db = await getDb();
  await db.put('bundles', {
    ...bundle,
    ownerKey: ownerKey(staffId, deviceId),
    savedAt: new Date().toISOString(),
  });
}

export async function loadBundle(staffId: string, deviceId: string): Promise<(VerificationBundle & { savedAt: string }) | undefined> {
  const db = await getDb();
  return db.get('bundles', ownerKey(staffId, deviceId));
}

export async function enqueueScanEvent(event: QueuedScanEvent): Promise<void> {
  const db = await getDb();
  const key = ownerKey(event.staffId, event.deviceId);
  const existing = await db.getAllFromIndex('queue', 'by-owner', key);
  if (existing.length >= MAX_STORED_EVENTS) {
    // Prune oldest SYNCED events first, NEVER silently drop PENDING work!
    const synced = existing.filter((e) => e.status === 'SYNCED').sort((a, b) => a.observedAt.localeCompare(b.observedAt));
    if (synced.length > 0) {
      await db.delete('queue', synced[0].eventId);
    } else {
      throw new Error('Offline storage quota reached with pending unsynced events. Connect and sync before scanning more.');
    }
  }
  await db.put('queue', { ...event, ownerKey: key });
}

export async function listEventsForOwner(staffId: string, deviceId: string): Promise<QueuedScanEvent[]> {
  const db = await getDb();
  const rows = await db.getAllFromIndex('queue', 'by-owner', ownerKey(staffId, deviceId));
  return rows.sort((a, b) => b.observedAt.localeCompare(a.observedAt));
}

export async function listPendingEvents(staffId: string, deviceId: string): Promise<QueuedScanEvent[]> {
  const all = await listEventsForOwner(staffId, deviceId);
  return all.filter((e) => e.status === 'PENDING').sort((a, b) => a.observedAt.localeCompare(b.observedAt));
}

export async function updateQueuedEvent(event: QueuedScanEvent): Promise<void> {
  const db = await getDb();
  await db.put('queue', { ...event, ownerKey: ownerKey(event.staffId, event.deviceId) });
}

export async function getMeta(key: string): Promise<string | undefined> {
  const db = await getDb();
  const row = await db.get('meta', key);
  return row?.value;
}

export async function setMeta(key: string, value: string): Promise<void> {
  const db = await getDb();
  await db.put('meta', { key, value });
}
