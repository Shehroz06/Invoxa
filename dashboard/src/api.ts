// Typed client for the Java dashboard API (/api/v1, see docs/api.md).
// The bearer token is kept in sessionStorage only (cleared when the tab closes) and is never
// written into the page or the URL.

export type DocStatus = 'APPROVED' | 'NEEDS_REVIEW' | 'REJECTED';

export interface Overview {
  documents: number;
  byStatus: Record<string, number>;
  openReviews: number;
  anomaliesBySeverity: Record<string, number>;
  contracts: number;
  contractsExpiringIn30Days: number;
  events: number;
  notifications: number;
  storage: string;
}

export interface DocumentRow {
  docId: string;
  source: string;
  docType: string;
  policy: string;
  status: DocStatus;
  fieldCount: number;
  escalations: string[];
  flags: string[];
  rejection: string | null;
  worker: string;
  costMillis: number;
  processedAt: string;
}

export interface Field {
  name: string;
  type: string;
  raw: string;
  value: string;
  confidence: number;
  tool: string;
  evidence: { page: number; line: number; snippet: string };
}

export interface Anomaly {
  id: string;
  docId: string;
  type: string;
  severity: 'LOW' | 'MEDIUM' | 'HIGH' | 'CRITICAL';
  description: string;
  evidence: string[];
  relatedDocs: string[];
  detectionSource: string;
  investigationStatus: string;
  investigationSummary: string | null;
}

export interface AuditRecord {
  seq: number;
  time: string;
  docId: string;
  actor: string;
  kind: string;
  detail: string;
}

export interface DocumentDetail {
  document: DocumentRow;
  fields: Field[];
  notes: string[];
  metadata: Record<string, string>;
  anomalies: Anomaly[];
  audit: AuditRecord[];
}

export interface RecordRow {
  docId: string;
  source: string;
  status: DocStatus;
  verification: 'VERIFIED' | 'PENDING' | 'REJECTED';
  by: string;
  reason: string;
  values: Record<string, string>;
  processedAt: string;
}

export type Decision = 'APPROVE' | 'REJECT' | 'REQUEST_CLARIFICATION';

export interface ReviewTask {
  id: number;
  docId: string;
  source: string;
  reasons: string[];
  status: 'OPEN' | 'APPROVED' | 'REJECTED' | 'CLARIFICATION_REQUESTED';
  createdAt: string;
  decidedAt: string | null;
  reviewer: string | null;
  comment: string | null;
}

export interface Contract {
  docId: string;
  contractId: string | null;
  source: string;
  partyA: string | null;
  partyB: string | null;
  startDate: string | null;
  endDate: string | null;
  daysLeft: number | null;
  noticeDays: number | null;
  value: number | null;
  renewalClause: string | null;
  lastWarningDays: number | null;
}

export interface EventRecord {
  eventId: string;
  type: string;
  status: string;
  detail: string;
  correlationId: string | null;
  updatedAt: string;
}

export interface NotificationRecord {
  docId: string;
  kind: string;
  priority: string;
  channel: string;
  outcome: string;
  subject: string;
  at: string;
}

export interface AiUsage {
  calls: number;
  successes: number;
  failures: number;
  retries: number;
  skippedByCallCap: number;
  inputTokens: number;
  outputTokens: number;
  estimatedUsd: number;
  failuresByKind: Record<string, number>;
  callsByPurpose: Record<string, number>;
}

export interface ContractCheck {
  checkedAt: string;
  newAlerts: { docId: string; window: number; daysLeft: number; description: string }[];
}

export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string) {
    super(message);
  }
}

const TOKEN_KEY = 'invoxa.apiToken';

export const auth = {
  get: (): string | null => sessionStorage.getItem(TOKEN_KEY),
  set: (t: string) => sessionStorage.setItem(TOKEN_KEY, t),
  clear: () => sessionStorage.removeItem(TOKEN_KEY),
};

async function call<T>(path: string, init: RequestInit = {}, token = auth.get()): Promise<T> {
  const res = await fetch(`/api/v1/${path}`, {
    ...init,
    headers: {
      ...(init.body ? { 'Content-Type': 'application/json' } : {}),
      Authorization: `Bearer ${token ?? ''}`,
    },
  });
  const text = await res.text();
  let body: unknown = null;
  try {
    body = text ? JSON.parse(text) : null;
  } catch {
    body = null;
  }
  if (!res.ok) {
    const b = (body ?? {}) as { error?: string; message?: string };
    throw new ApiError(res.status, b.error ?? 'HTTP_' + res.status, b.message ?? res.statusText);
  }
  return body as T;
}

const q = (limit = 200) => `?limit=${limit}`;

export const api = {
  login: (token: string) => call<{ ok: boolean; store: string }>('session', {}, token),
  status: () => call<Record<string, unknown>>('status'),
  overview: () => call<Overview>('overview'),
  documents: () => call<DocumentRow[]>('documents' + q()),
  document: (id: string) => call<DocumentDetail>('documents/' + encodeURIComponent(id)),
  reviews: (all: boolean) => call<ReviewTask[]>('reviews' + q() + (all ? '&status=all' : '')),
  decide: (taskId: number, decision: Decision, reviewer: string, comment: string) =>
    call<ReviewTask>(`reviews/${taskId}/decision`, {
      method: 'POST',
      body: JSON.stringify({ decision, reviewer, comment }),
    }),
  anomalies: () => call<Anomaly[]>('anomalies' + q()),
  contracts: () => call<Contract[]>('contracts'),
  records: (type: 'invoice' | 'contract') => call<RecordRow[]>('records' + q(500) + '&type=' + type),
  checkContracts: () => call<ContractCheck>('contracts/check', { method: 'POST' }),
  events: () => call<EventRecord[]>('events' + q()),
  audit: (docId?: string) =>
    call<AuditRecord[]>('audit' + q(300) + (docId ? '&docId=' + encodeURIComponent(docId) : '')),
  notifications: () => call<NotificationRecord[]>('notifications' + q()),
  aiUsage: () => call<AiUsage>('ai-usage'),
};
