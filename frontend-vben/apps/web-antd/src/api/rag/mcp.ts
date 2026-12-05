import { requestClient } from '#/api/request';

export interface McpToolItem {
  name: string;
  description: string;
  inputSchema: string;
  source: string;
}

export interface McpToolsResponse {
  endpoint: string;
  authRequired: boolean;
  count: number;
  tools: McpToolItem[];
}

export interface McpCallResponse {
  success: boolean;
  name: string;
  durationMs: number;
  result?: unknown;
  rawText?: string;
  error?: string;
}

export async function fetchMcpTools(): Promise<McpToolsResponse> {
  return requestClient.get<McpToolsResponse>('/mcp/admin/tools');
}

export async function callMcpTool(
  name: string,
  args: Record<string, unknown>,
): Promise<McpCallResponse> {
  return requestClient.post<McpCallResponse>('/mcp/admin/call', {
    arguments: args,
    name,
  });
}
