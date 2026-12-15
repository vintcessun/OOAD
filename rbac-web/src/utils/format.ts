/** 按冒号拆分层级权限编码片段。 */
export const splitPermissionCode = (code: string): string[] => code.split(':')

/** 审计时间范围统一转换为带时区的 UTC ISO-8601 字符串。 */
export const toInstant = (value: string): string | undefined =>
  value ? new Date(value).toISOString() : undefined
