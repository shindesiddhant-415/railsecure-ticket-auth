import type {
  AuditEntry,
  BookingIssueResponse,
  CaseDetailResponse,
  CaseView,
  CoachAssignmentView,
  EnrolledDevice,
  MetricsSummary,
  PublicMeta,
  RunDto,
  ScanResult,
  ShiftView,
  SigningKeyMeta,
  StaffUser,
  StationDto,
  StockSheetDto,
  TicketView,
  VerificationBundle,
} from './types';

export class ApiError extends Error {
  status: number;
  code: string;
  correlationId?: string;
  constructor(status: number, code: string, message: string, correlationId?: string) {
    super(message);
    this.status = status;
    this.code = code;
    this.correlationId = correlationId;
  }
}

function getCsrfCookie(): string | null {
  const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
  return match ? decodeURIComponent(match[1]) : null;
}

export async function ensureCsrfCookie(): Promise<void> {
  if (getCsrfCookie()) return;
  try {
    await fetch('/api/v1/auth/csrf', { credentials: 'include' });
  } catch {
    // Offline — ignore
  }
}

async function request<T>(
  path: string,
  options: RequestInit & { idempotencyKey?: string; extraHeaders?: Record<string, string> } = {}
): Promise<T> {
  const method = (options.method || 'GET').toUpperCase();
  const headers: Record<string, string> = {
    Accept: 'application/json',
    ...(options.extraHeaders || {}),
  };
  if (options.body && !(options.body instanceof FormData)) {
    headers['Content-Type'] = 'application/json';
  }
  if (options.idempotencyKey) {
    headers['Idempotency-Key'] = options.idempotencyKey;
  }
  if (['POST', 'PUT', 'PATCH', 'DELETE'].includes(method) && !path.startsWith('/api/v1/auth/login')) {
    let csrf = getCsrfCookie();
    if (!csrf) {
      await ensureCsrfCookie();
      csrf = getCsrfCookie();
    }
    if (csrf) headers['X-XSRF-TOKEN'] = csrf;
  }

  const res = await fetch(path, {
    ...options,
    method,
    headers,
    credentials: 'include',
  });

  if (!res.ok) {
    let code = 'HTTP_' + res.status;
    let message = `Request failed (${res.status})`;
    let correlationId = res.headers.get('X-Correlation-Id') ?? undefined;
    try {
      const err = await res.json();
      if (err.code) code = err.code;
      if (err.message) message = err.message;
      if (err.correlationId) correlationId = err.correlationId;
    } catch {
      // keep fallback
    }
    throw new ApiError(res.status, code, message, correlationId);
  }
  if (res.status === 204) return undefined as T;
  return res.json() as Promise<T>;
}

export const api = {
  getPublicMeta: () => request<PublicMeta>('/api/v1/public/meta'),
  login: (username: string, password: string) =>
    request<StaffUser>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    }),
  logout: () => request<{ status: string }>('/api/v1/auth/logout', { method: 'POST' }),
  me: () => request<StaffUser>('/api/v1/auth/me'),

  // Fleet
  stations: () => request<StationDto[]>('/api/v1/fleet/stations'),
  runs: () => request<RunDto[]>('/api/v1/fleet/runs'),

  // Ticketing
  issueBooking: (payload: {
    externalBookingRef?: string;
    runId: string;
    travelClass: string;
    coachCode: string;
    passengerCount: number;
    passengerLabels: string[];
    channel: 'COUNTER_PAPER' | 'HOME_PDF';
  }, idempotencyKey?: string) =>
    request<BookingIssueResponse>('/api/v1/tickets/issue', {
      method: 'POST',
      body: JSON.stringify(payload),
      idempotencyKey,
    }),
  searchTickets: (q?: string, status?: string) => {
    const params = new URLSearchParams();
    if (q) params.set('q', q);
    if (status) params.set('status', status);
    return request<TicketView[]>(`/api/v1/tickets?${params.toString()}`);
  },
  getTicket: (ticketId: string) => request<TicketView>(`/api/v1/tickets/${encodeURIComponent(ticketId)}`),
  getTicketByRef: (demoRef: string) => request<TicketView>(`/api/v1/tickets/by-ref/${encodeURIComponent(demoRef)}`),
  cancelTicket: (ticketId: string, reason: string) =>
    request<TicketView>(`/api/v1/tickets/${encodeURIComponent(ticketId)}/cancel`, {
      method: 'POST',
      body: JSON.stringify({ reason }),
    }),
  reissueTicket: (ticketId: string, reason: string, channel?: string) =>
    request<TicketView>(`/api/v1/tickets/${encodeURIComponent(ticketId)}/reissue`, {
      method: 'POST',
      body: JSON.stringify({ reason, channel }),
    }),
  reprintTicket: (ticketId: string) =>
    request<TicketView>(`/api/v1/tickets/${encodeURIComponent(ticketId)}/reprint`, { method: 'POST' }),
  replayPdf: (ticketId: string) =>
    request<{ status: string }>(`/api/v1/tickets/${encodeURIComponent(ticketId)}/pdf/replay`, { method: 'POST' }),
  listStock: (status?: string) =>
    request<StockSheetDto[]>(`/api/v1/stock${status ? `?status=${encodeURIComponent(status)}` : ''}`),
  updateStock: (serial: string, status: string, reason: string) =>
    request<StockSheetDto>(`/api/v1/stock/${encodeURIComponent(serial)}`, {
      method: 'PATCH',
      body: JSON.stringify({ status, reason }),
    }),

  // Verification & Sync
  verifyOnline: (payload: {
    eventId: string;
    jwsCompact?: string;
    demoRef?: string;
    action: string;
    inputMethod: string;
    legId?: string;
    deviceId?: string;
    shiftId?: string;
    bundleVersion?: string;
    policyMode?: string;
    assignmentVersion?: number;
    physicalMarkStatus?: string;
    observedAt: string;
    notes?: string;
    sourceMode?: string;
  }) =>
    request<ScanResult>('/api/v1/verify', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  confirmPhysicalMark: (eventId: string, markStatus: string, notes?: string) =>
    request<{ eventId: string; markStatus: string; markConfirmed: boolean }>(
      `/api/v1/verify/events/${encodeURIComponent(eventId)}/mark`,
      { method: 'POST', body: JSON.stringify({ markStatus, notes }) }
    ),
  prepareBundle: (deviceId: string, runId: string, policyMode: string) =>
    request<VerificationBundle>('/api/v1/bundles/prepare', {
      method: 'POST',
      body: JSON.stringify({ deviceId, runId, policyMode }),
    }),
  syncBatch: (batchId: string, deviceId: string, events: unknown[]) =>
    request<{
      batchId: string;
      totalEvents: number;
      acceptedCount: number;
      replayedCount: number;
      conflictCount: number;
      rejectedCount: number;
      replicaId: string;
      serverTime: string;
      results: ScanResult[];
    }>('/api/v1/sync/batch', {
      method: 'POST',
      body: JSON.stringify({ batchId, deviceId, events }),
    }),
  listShifts: () => request<ShiftView[]>('/api/v1/shifts'),
  listAssignments: (runId?: string) =>
    request<CoachAssignmentView[]>(`/api/v1/assignments${runId ? `?runId=${encodeURIComponent(runId)}` : ''}`),
  assignCoach: (payload: {
    runId: string;
    coachCode: string;
    segmentFrom: string;
    segmentTo: string;
    deviceId: string;
    staffId: string;
    policyMode: string;
    supervisorException: boolean;
    reason: string;
  }) =>
    request<CoachAssignmentView>('/api/v1/assignments', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  // Cases
  listCases: (filters: { status?: string; reason?: string; serviceCode?: string; shiftId?: string }) => {
    const p = new URLSearchParams();
    if (filters.status) p.set('status', filters.status);
    if (filters.reason) p.set('reason', filters.reason);
    if (filters.serviceCode) p.set('serviceCode', filters.serviceCode);
    if (filters.shiftId) p.set('shiftId', filters.shiftId);
    return request<CaseView[]>(`/api/v1/cases?${p.toString()}`);
  },
  getCaseDetail: (caseId: string) => request<CaseDetailResponse>(`/api/v1/cases/${encodeURIComponent(caseId)}`),
  assignCase: (caseId: string, assigneeStaffId: string, reason: string) =>
    request<CaseView>(`/api/v1/cases/${encodeURIComponent(caseId)}/assign`, {
      method: 'POST',
      body: JSON.stringify({ assigneeStaffId, reason }),
    }),
  annotateCase: (caseId: string, reason: string, notes: string) =>
    request<CaseView>(`/api/v1/cases/${encodeURIComponent(caseId)}/annotate`, {
      method: 'POST',
      body: JSON.stringify({ reason, notes }),
    }),
  resolveCase: (caseId: string, outcome: string, reason: string, notes?: string) =>
    request<CaseView>(`/api/v1/cases/${encodeURIComponent(caseId)}/resolve`, {
      method: 'POST',
      body: JSON.stringify({ outcome, reason, notes }),
    }),
  reopenCase: (caseId: string, reason: string, notes?: string) =>
    request<CaseView>(`/api/v1/cases/${encodeURIComponent(caseId)}/reopen`, {
      method: 'POST',
      body: JSON.stringify({ reason, notes }),
    }),

  // Admin & Keys
  listStaff: () => request<StaffUser[]>('/api/v1/admin/staff'),
  updateStaff: (staffId: string, role: string, active: boolean, reason: string) =>
    request<StaffUser>(`/api/v1/admin/staff/${encodeURIComponent(staffId)}`, {
      method: 'PATCH',
      body: JSON.stringify({ role, active, reason }),
    }),
  listDevices: () => request<EnrolledDevice[]>('/api/v1/admin/devices'),
  enrollDevice: (deviceId: string, label: string, platform: string) =>
    request<EnrolledDevice>('/api/v1/admin/devices/enroll', {
      method: 'POST',
      body: JSON.stringify({ deviceId, label, platform }),
    }),
  revokeDevice: (deviceId: string, reason: string) =>
    request<EnrolledDevice>(`/api/v1/admin/devices/${encodeURIComponent(deviceId)}/revoke`, {
      method: 'POST',
      body: JSON.stringify({ reason }),
    }),
  listKeys: () => request<SigningKeyMeta[]>('/api/v1/keys'),
  rotateKey: (notes: string) =>
    request<SigningKeyMeta>('/api/v1/keys/rotate', {
      method: 'POST',
      body: JSON.stringify({ notes }),
    }),
  revokeKey: (kid: string, notes: string) =>
    request<{ kid: string; status: string }>(`/api/v1/keys/${encodeURIComponent(kid)}/revoke`, {
      method: 'POST',
      body: JSON.stringify({ notes }),
    }),

  // Reporting & Audit & Demo Fixtures
  reportingSummary: () => request<MetricsSummary>('/api/v1/reporting/summary'),
  outboxJobs: () => request<Array<Record<string, unknown>>>('/api/v1/reporting/outbox'),
  listAudit: (limit = 100, action?: string) => {
    const p = new URLSearchParams({ limit: String(limit) });
    if (action) p.set('action', action);
    return request<AuditEntry[]>(`/api/v1/audit?${p.toString()}`);
  },
  generateFixtures: () => request<{
    validCounter: TicketView;
    homeGroup: TicketView[];
    cancelled: TicketView;
    unreserved: TicketView;
    alteredJws: string;
    malformedInput: string;
    disclaimer: string;
  }>('/api/v1/demo/fixtures', { method: 'POST' }),
};
