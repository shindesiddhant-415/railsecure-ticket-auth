export type Role = 'ISSUER' | 'CHECKER' | 'SUPERVISOR' | 'ADMIN';

export interface StaffUser {
  staffId: string;
  username: string;
  displayName: string;
  email: string;
  role: Role;
  active: boolean;
}

export interface DemoAccountHint {
  username: string;
  role: Role;
  label: string;
  demoPassword: string;
}

export interface PublicMeta {
  operatorName: string;
  disclaimer: string;
  demoEnabled: boolean;
  replicaId: string;
  demoAccounts: DemoAccountHint[];
}

export interface StationDto {
  code: string;
  name: string;
  region: string;
}

export interface LegDto {
  legId: string;
  runId: string;
  legSeq: number;
  fromCode: string;
  toCode: string;
  departsAt: string;
  arrivesAt: string;
}

export interface RunDto {
  runId: string;
  serviceCode: string;
  serviceName: string;
  serviceType: 'RESERVED' | 'UNRESERVED';
  journeyDate: string;
  departureAt: string;
  arrivalAt: string;
  status: string;
  originCode: string;
  destinationCode: string;
  coaches: string[];
  legs: LegDto[];
}

export interface TicketView {
  ticketId: string;
  demoRef: string;
  bookingId: string;
  externalBookingRef: string;
  sourceSystem: string;
  entitlementId: string;
  passengerLabel: string;
  seatLabel: string;
  coachCode: string;
  travelClass: string;
  serviceCode: string;
  serviceName: string;
  runId: string;
  originCode: string;
  destinationCode: string;
  legIds: string[];
  credentialVersion: number;
  isCurrent: boolean;
  channel: 'COUNTER_PAPER' | 'HOME_PDF';
  stockSerial?: string;
  jwsCompact: string;
  jwsKid: string;
  visualRef: string;
  status: 'ISSUED' | 'CANCELLED' | 'REISSUED';
  pdfStatus: 'NOT_APPLICABLE' | 'PDF_PENDING' | 'READY_TO_PRINT' | 'PRINT_FAILED';
  pdfError?: string;
  printCount: number;
  validFrom: string;
  validUntil: string;
  cancelReason?: string;
  cancelledAt?: string;
  reissuedFromTicketId?: string;
  reissueReason?: string;
  issuedAt: string;
  patchEnrolled: boolean;
  disclaimer: string;
}

export interface BookingIssueResponse {
  bookingId: string;
  externalBookingRef: string;
  sourceSystem: string;
  idempotencyKey: string;
  replayed: boolean;
  tickets: TicketView[];
}

export interface StockSheetDto {
  stockSerial: string;
  batchCode: string;
  status: 'AVAILABLE' | 'ISSUED' | 'DAMAGED' | 'VOIDED';
  ticketId?: string;
  reason?: string;
  updatedAt: string;
}

export interface EnrolledDevice {
  deviceId: string;
  label: string;
  staffId: string;
  staffUsername: string;
  platform: string;
  status: 'ACTIVE' | 'REVOKED';
  revokedReason?: string;
  revokedAt?: string;
  enrolledAt: string;
  lastSeenAt?: string;
}

export interface SigningKeyMeta {
  kid: string;
  algorithm: string;
  status: 'ACTIVE' | 'VERIFY_ONLY' | 'REVOKED';
  validFrom: string;
  validUntil?: string;
  publicJwkJson: string;
  notes?: string;
}

export interface ShiftView {
  shiftId: string;
  staffId: string;
  staffUsername: string;
  deviceId: string;
  serviceCode: string;
  runId: string;
  policyMode: 'ASSIGNED_MODE' | 'UNRESTRICTED_BASELINE';
  startsAt: string;
  endsAt: string;
  status: string;
}

export interface CoachAssignmentView {
  assignmentId: string;
  runId: string;
  coachCode: string;
  segmentFrom: string;
  segmentTo: string;
  deviceId: string;
  staffId: string;
  staffUsername: string;
  assignmentVersion: number;
  policyMode: 'ASSIGNED_MODE' | 'UNRESTRICTED_BASELINE';
  isPrimary: boolean;
  status: 'ACTIVE' | 'HANDED_OVER' | 'REVOKED' | 'SUPERVISOR_EXCEPTION';
  signatureJws: string;
  validFrom: string;
  validUntil: string;
  reason?: string;
}

export interface VerificationBundle {
  bundleVersion: string;
  issuer: string;
  audience: string;
  operatorName: string;
  disclaimer: string;
  issuedAt: string;
  expiresAt: string;
  clockSkewToleranceSeconds: number;
  shift: ShiftView;
  assignments: CoachAssignmentView[];
  publicKeys: SigningKeyMeta[];
  revokedDeviceIds: string[];
  knownCancellations: Array<{
    ticketId: string;
    entitlementId: string;
    credentialVersion: number;
    isCurrent: boolean;
    status: string;
    cancelReason?: string;
  }>;
  knownBoardings: Array<{
    entitlementId: string;
    legId: string;
    status: string;
    observedAt: string;
    deviceId?: string;
  }>;
  runLegIds: string[];
  serviceType: 'RESERVED' | 'UNRESERVED';
  bundleSha256: string;
}

export interface ScanResult {
  eventId: string;
  replayed: boolean;
  resultCode: string;
  authStatus: string;
  operationalStatus: string;
  syncStatus: string;
  patchStatus: string;
  patchScore?: number;
  message: string;
  guidance: string;
  expectedMarkCell?: string;
  shouldApplyPhysicalMark: boolean;
  conflictDetected: boolean;
  caseId?: string;
  ticketId?: string;
  entitlementId?: string;
  credentialVersion?: number;
  legId?: string;
  ticket?: TicketView;
  observedAt: string;
  receivedAt?: string;
  clockSkewMs: number;
  replicaId?: string;
  /** Client-only flag for offline provisional results */
  isOfflineResult?: boolean;
  verifiedClaims?: Record<string, unknown>;
}

export interface QueuedScanEvent {
  eventId: string;
  staffId: string;
  deviceId: string;
  shiftId?: string;
  bundleVersion?: string;
  policyMode: 'ASSIGNED_MODE' | 'UNRESTRICTED_BASELINE';
  assignmentVersion?: number;
  action: 'INSPECT' | 'BOARD' | 'PRINT_MISMATCH' | 'CANNOT_READ';
  inputMethod: 'CAMERA' | 'IMAGE_IMPORT' | 'HANDHELD' | 'MANUAL_REF' | 'FIXTURE';
  jwsCompact?: string;
  demoRef?: string;
  legId?: string;
  physicalMarkStatus?: string;
  observedAt: string;
  notes?: string;
  status: 'PENDING' | 'SYNCED' | 'CONFLICT_FLAGGED' | 'REJECTED';
  attempts: number;
  lastError?: string;
  serverResult?: ScanResult;
}

export interface CaseView {
  caseId: string;
  caseNumber: string;
  reason: string;
  severity: 'LOW' | 'MEDIUM' | 'HIGH';
  status: 'OPEN' | 'IN_REVIEW' | 'RESOLVED' | 'REOPENED';
  serviceCode?: string;
  runId?: string;
  shiftId?: string;
  ticketId?: string;
  entitlementId?: string;
  legId?: string;
  summary: string;
  assignedToStaffId?: string;
  assignedToUsername?: string;
  resolutionOutcome?: string;
  createdAt: string;
  updatedAt: string;
  resolvedAt?: string;
}

export interface CaseDetailResponse {
  caseInfo: CaseView;
  decisions: Array<{
    decisionId: string;
    actorUsername: string;
    action: string;
    previousStatus?: string;
    newStatus: string;
    outcome?: string;
    reason: string;
    notes?: string;
    correlationId?: string;
    createdAt: string;
  }>;
  claims: Array<{
    claimId: string;
    ticketId: string;
    credentialVersion: number;
    eventId: string;
    status: string;
    policyMode: string;
    assignmentVersion?: number;
    deviceId?: string;
    staffUsername: string;
    observedAt: string;
    receivedAt: string;
    markConfirmed: boolean;
    markStatus?: string;
  }>;
  scans: Array<{
    eventId: string;
    sourceMode: string;
    inputMethod: string;
    action: string;
    ticketId?: string;
    credentialVersion?: number;
    legId?: string;
    deviceId?: string;
    staffUsername: string;
    resultCode: string;
    authStatus: string;
    operationalStatus: string;
    syncStatus: string;
    physicalMarkStatus?: string;
    patchStatus: string;
    notes?: string;
    observedAt: string;
    receivedAt: string;
    clockSkewMs: number;
  }>;
}

export interface MetricsSummary {
  computedAt: string;
  timeWindow: string;
  replicaId: string;
  activeSigningKid: string;
  totalTicketsIssued: number;
  activeTickets: number;
  cancelledTickets: number;
  reissuedTickets: number;
  totalScanEvents: number;
  inspectionsCount: number;
  acceptedBoardings: number;
  conflictBoardings: number;
  openCases: number;
  resolvedCases: number;
  syncBatchesReceived: number;
  outboxPendingCount: number;
  outboxFailedCount: number;
  oldestPendingOutboxSeconds: number;
  p50ScanLatencyMs: number;
  p95ScanLatencyMs: number;
  counterStockAvailable: number;
  counterStockIssued: number;
  activeDevices: number;
  revokedDevices: number;
  policyComparison: Array<{
    policyMode: string;
    acceptedCount: number;
    conflictCount: number;
    totalClaims: number;
  }>;
}

export interface AuditEntry {
  auditId: number;
  actorUsername: string;
  actorRole: string;
  action: string;
  resourceType: string;
  resourceId?: string;
  reason?: string;
  metadataJson: string;
  correlationId: string;
  replicaId: string;
  createdAt: string;
}
