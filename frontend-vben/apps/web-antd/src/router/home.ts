export interface HomeRouteCandidate {
  authority: string;
  path: string;
}

/**
 * 管理侧按菜单分组与顺序排列的首页候选路由
 */
export const ADMIN_HOME_CANDIDATES: HomeRouteCandidate[] = [
  { authority: 'observe:console', path: '/admin/console' },
  { authority: 'observe:trace', path: '/admin/trace' },
  { authority: 'observe:mcp', path: '/admin/mcp' },
  { authority: 'knowledge:document', path: '/admin/docs' },
  { authority: 'prompt:template', path: '/admin/prompt' },
  { authority: 'eval:run', path: '/admin/eval' },
  { authority: 'eval:badcase', path: '/admin/badcase' },
  { authority: 'agent:registry', path: '/admin/agents' },
  { authority: 'agent:trace', path: '/admin/agent-traces' },
  { authority: 'agent:compare', path: '/admin/compare' },
  { authority: 'system:user', path: '/admin/system/user' },
  { authority: 'system:role', path: '/admin/system/role' },
];

export const FORBIDDEN_PATH = '/403';

/**
 * 按菜单顺序返回第一个有权限的管理侧路由；无任何管理侧权限时返回 403
 */
export function resolveFirstAdminPath(accessCodes: string[]): string {
  const codeSet = new Set(accessCodes);
  for (const item of ADMIN_HOME_CANDIDATES) {
    if (codeSet.has(item.authority)) {
      return item.path;
    }
  }
  return FORBIDDEN_PATH;
}

/**
 * 计算用户首页落点：
 * 有 chat:chat 进 /，否则进第一个有权限的管理页，均无权限进 /403
 */
export function resolveHomePath(accessCodes: string[]): string {
  if (accessCodes.includes('chat:chat')) {
    return '/';
  }
  return resolveFirstAdminPath(accessCodes);
}
