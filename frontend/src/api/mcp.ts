import { http } from './client'

export interface McpToolItem {
  name: string
  description: string
  inputSchema: string
  source: string
}

export interface McpToolsResponse {
  endpoint: string
  authRequired: boolean
  count: number
  tools: McpToolItem[]
}

export interface McpCallResponse {
  success: boolean
  name: string
  durationMs: number
  result?: unknown
  rawText?: string
  error?: string
}

export async function fetchMcpTools(): Promise<McpToolsResponse> {
  const { data } = await http.get<McpToolsResponse>('/mcp/admin/tools')
  return data
}

export async function callMcpTool(
  name: string,
  args: Record<string, unknown>,
): Promise<McpCallResponse> {
  const { data } = await http.post<McpCallResponse>('/mcp/admin/call', {
    name,
    arguments: args,
  })
  return data
}
