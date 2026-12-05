import { http } from './client'

export interface ObserveAlert {
  level: string
  metric: string
  value: number | string
  threshold: number | string
  message: string
}

export interface ObserveHeapPool {
  name?: string
  pool?: string
  area?: string
  usedMb?: number
  maxMb?: number
  usagePercent?: number
  [key: string]: unknown
}

/** streams 里的单条流信息（OpenObserve 流：名称 + 文档数） */
export interface ObserveStreamInfo {
  name?: string
  docCount?: number
  [key: string]: unknown
}

export interface ObserveHealthSummary {
  success: boolean
  status?: 'HEALTHY' | 'DEGRADED' | 'CRITICAL' | string
  alerts?: ObserveAlert[]
  serviceName?: string
  windowMinutes: number
  traces?: {
    sampleSpans?: number
    errorSpans?: number
    errorRate?: number
    p50Ms?: number
    p95Ms?: number
    p99Ms?: number
    maxMs?: number
  }
  logs?: {
    sampledErrorLogs?: number
  }
  metrics?: {
    jvm?: {
      heapUsedMb?: number
      heapMaxMb?: number
      heapUsagePercent?: number
      nonHeapUsedMb?: number
      heapPools?: ObserveHeapPool[] | Record<string, unknown>
    }
    cpu?: {
      processUsagePercent?: number
    }
    hikari?: {
      pool?: string
      active?: number
      total?: number
      max?: number
      pending?: number
      usagePercent?: number
    }
  }
  streams?: {
    logs?: string
    traces?: ObserveStreamInfo[]
  }
  error?: string
}

export interface ObserveLlmModelUsage {
  model: string
  calls: number
  errorCalls: number
  errorRate: number
  inputTokens: number
  outputTokens: number
  totalTokens: number
  totalCost: number
  avgMs: number
  p50Ms: number
  p95Ms: number
  maxMs: number
}

export interface ObserveLlmUsageSummary {
  success: boolean
  windowMinutes: number
  sampledCalls: number
  totalInputTokens: number
  totalOutputTokens: number
  totalTokens: number
  totalCost: number
  errorCalls: number
  models: ObserveLlmModelUsage[]
  error?: string
}

export interface ObserveErrorPattern {
  pattern: string
  logger: string
  count: number
  latestTime: string
  sampleTraceId?: string
  sampleBody?: string
}

export interface ObserveErrorsResponse {
  success: boolean
  windowMinutes: number
  sampledErrors: number
  count: number
  patterns: ObserveErrorPattern[]
  error?: string
}

export interface ObserveSlowTrace {
  traceId: string
  spanId: string
  serviceName: string
  operationName: string
  durationMs: number
  status: string
  dbQueryText?: string
}

export interface ObserveSlowTracesResponse {
  success: boolean
  minDurationMs: number
  windowMinutes: number
  count: number
  slowTraces: ObserveSlowTrace[]
  error?: string
}

export interface ObserveQueryParams {
  serviceName?: string
  windowMinutes?: number
}

export async function fetchObserveHealth(params: ObserveQueryParams = {}): Promise<ObserveHealthSummary> {
  const query: Record<string, string | number> = {
    windowMinutes: params.windowMinutes ?? 60,
  }
  if (params.serviceName && params.serviceName.trim()) {
    query.serviceName = params.serviceName.trim()
  }
  const { data } = await http.get<ObserveHealthSummary>('/observe/health', { params: query })
  return data
}

export async function fetchObserveLlmUsage(params: ObserveQueryParams = {}): Promise<ObserveLlmUsageSummary> {
  const query: Record<string, string | number> = {
    windowMinutes: params.windowMinutes ?? 60,
  }
  if (params.serviceName && params.serviceName.trim()) {
    query.serviceName = params.serviceName.trim()
  }
  const { data } = await http.get<ObserveLlmUsageSummary>('/observe/llm-usage', { params: query })
  return data
}

export async function fetchObserveErrors(
  params: ObserveQueryParams & { limit?: number } = {},
): Promise<ObserveErrorsResponse> {
  const query: Record<string, string | number> = {
    windowMinutes: params.windowMinutes ?? 60,
    limit: params.limit ?? 10,
  }
  if (params.serviceName && params.serviceName.trim()) {
    query.serviceName = params.serviceName.trim()
  }
  const { data } = await http.get<ObserveErrorsResponse>('/observe/errors', { params: query })
  return data
}

export async function fetchObserveSlowTraces(
  params: ObserveQueryParams & { minDurationMs?: number; limit?: number } = {},
): Promise<ObserveSlowTracesResponse> {
  const query: Record<string, string | number> = {
    windowMinutes: params.windowMinutes ?? 60,
    minDurationMs: params.minDurationMs ?? 500,
    limit: params.limit ?? 20,
  }
  if (params.serviceName && params.serviceName.trim()) {
    query.serviceName = params.serviceName.trim()
  }
  const { data } = await http.get<ObserveSlowTracesResponse>('/observe/slow-traces', { params: query })
  return data
}
