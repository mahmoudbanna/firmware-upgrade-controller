export const STATES = ['PENDING', 'NOTIFIED', 'DOWNLOAD_SENT', 'UPGRADING', 'SUCCEEDED', 'FAILED', 'TIMED_OUT', 'UNREACHABLE'] as const
export type DeviceState = (typeof STATES)[number]
export type CampaignStatus = 'RUNNING' | 'PAUSED' | 'HALTED' | 'COMPLETED'
export type Counts = Record<DeviceState, number>

export interface Page<T> { total: number; page: number; size: number; items: T[] }

export interface CampaignRequest {
  targetVersion: string
  imageUrl: string
  deviceFilter: { currentVersion: string }
  maxConcurrent: number
  failureThresholdPercent: number
}
export interface CampaignView {
  id: string; status: CampaignStatus; total: number; counts: Counts
  failureRatePercent: number; failureReasons: Record<string, number>
}
export interface CampaignSummary {
  id: string; status: CampaignStatus; currentVersion: string; targetVersion: string; imageUrl: string
  maxConcurrent: number; failureThresholdPercent: number; createdAt: number
  total: number; counts: Counts; failureRatePercent: number
}
export interface CampaignDevice {
  deviceId: string; firmwareVersion: string | null; state: DeviceState; reason: string | null
  faultCode: number | null; attempts: number; stateSince: number
}
export interface DeviceSummary {
  deviceId: string; firmwareVersion: string | null; previousVersion: string | null
  versionChangedAt: number | null; lastSeenAt: number | null; activeCampaignId: string | null; state: DeviceState | null
}
export interface DeviceDetails {
  device: DeviceSummary
  versions: { firmwareVersion: string; previousVersion: string | null; source: string; changedAt: number }[]
  campaigns: { campaignId: string; targetVersion: string; state: DeviceState; reason: string | null; attempts: number; stateSince: number }[]
}
export interface VersionCount { version: string | null; devices: number }
export interface Bucket { ts: number; counts: Record<string, number> }
export interface CampaignAnalytics {
  bucketMs: number; timeline: Bucket[]
  stages: { state: DeviceState; devices: number; averageMs: number; p50Ms: number; p95Ms: number }[]
}
export interface Overview { from: number; to: number; bucketMs: number; states: Bucket[]; versions: Bucket[] }

/** One event from GET /stream. */
export interface Change {
  topic: string
  event: {
    eventId: string; ts: number; campaignId?: string; deviceId?: string; type?: string; status?: string
    fromState?: string; toState?: string; reason?: string | null; targetVersion?: string
    firmwareVersion?: string; previousVersion?: string | null; source?: string
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(`/api${path}`, init)
  if (!response.ok) {
    const problem = await response.json().catch(() => null)
    throw new Error(problem?.detail ?? `The server answered ${response.status}`)
  }
  return response.json()
}

const query = (params: Record<string, string | number | undefined>) =>
  new URLSearchParams(Object.entries(params).filter(([, v]) => v !== undefined && v !== '').map(([k, v]) => [k, String(v)])).toString()
const id = encodeURIComponent

export const api = {
  campaigns: (page: number, size: number, status?: string) => request<Page<CampaignSummary>>(`/campaigns?${query({ page, size, status })}`),
  campaign: (c: string) => request<CampaignSummary>(`/campaigns/${id(c)}/summary`),
  view: (c: string) => request<CampaignView>(`/campaigns/${id(c)}`),
  campaignDevices: (c: string, p: { state?: string; search?: string; page: number; size: number }) =>
    request<Page<CampaignDevice>>(`/campaigns/${id(c)}/devices?${query(p)}`),
  create: (body: CampaignRequest) => request<CampaignView>('/campaigns', {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  }),
  pause: (c: string) => request<CampaignView>(`/campaigns/${id(c)}/pause`, { method: 'POST' }),
  resume: (c: string) => request<CampaignView>(`/campaigns/${id(c)}/resume`, { method: 'POST' }),
  devices: (p: { version?: string; search?: string; page: number; size: number }) => request<Page<DeviceSummary>>(`/devices?${query(p)}`),
  device: (d: string) => request<DeviceDetails>(`/devices/${id(d)}`),
  versions: () => request<VersionCount[]>('/versions'),
  overview: (minutes: number) => request<Overview>(`/analytics/overview?${query({ minutes })}`),
  campaignAnalytics: (c: string) => request<CampaignAnalytics>(`/analytics/campaigns/${id(c)}`),
}
