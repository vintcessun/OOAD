/** 前端口令复杂度即时校验辅助（与后端密码规则对齐），最终以服务端校验为准。 */
export function meetsPolicy(password: string | null | undefined): boolean {
  if (!password || password.length < 8) return false
  return (
    /[A-Z]/.test(password) &&
    /[a-z]/.test(password) &&
    /\d/.test(password) &&
    /[^A-Za-z0-9]/.test(password)
  )
}
