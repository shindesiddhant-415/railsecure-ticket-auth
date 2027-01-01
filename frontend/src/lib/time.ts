const IST_FMT = new Intl.DateTimeFormat('en-IN', {
  timeZone: 'Asia/Kolkata',
  day: '2-digit',
  month: 'short',
  year: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
});

const IST_SHORT = new Intl.DateTimeFormat('en-IN', {
  timeZone: 'Asia/Kolkata',
  day: '2-digit',
  month: 'short',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
});

export function formatIst(iso?: string | null): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return `${IST_FMT.format(d)} IST`;
}

export function formatIstShort(iso?: string | null): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return `${IST_SHORT.format(d)} IST`;
}

export function formatUtc(iso?: string | null): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toISOString().replace('T', ' ').slice(0, 19) + ' UTC';
}

export function getOrCreateDeviceId(username: string): string {
  const key = `railsecure-device-id:${username}`;
  if (username === 'checker1') return 'DEV-CHECKER-01';
  if (username === 'checker2') return 'DEV-CHECKER-02';
  const existing = localStorage.getItem(key);
  if (existing) return existing;
  const created = `DEV-${username.toUpperCase().slice(0, 6)}-${Math.random().toString(36).slice(2, 7).toUpperCase()}`;
  localStorage.setItem(key, created);
  return created;
}
