/**
 * RBAC3 权限树构建、关键字过滤（保留匹配叶节点的完整祖先路径）、父链补齐与撤销影响预览纯函数工具集。
 */

export interface RawTreeNode {
  id: number
  parentId: number | null
  type: 'DIRECTORY' | 'MENU' | 'BUTTON'
  code: string
  labelZh: string
  status: 'ENABLED' | 'DISABLED'
}

export interface FlattenedTreeRow<T extends RawTreeNode> {
  node: T
  depth: number
  hasChildren: boolean
  expanded: boolean
  ancestorDisabled: boolean
  ancestorMenuIds: number[]
  descendantGrantableIds: number[]
}

export const UI_TYPE_LABELS: Record<RawTreeNode['type'], string> = {
  DIRECTORY: '目录',
  MENU: '菜单',
  BUTTON: '按钮',
}

/** 按 parentId 构建有序树结构，确保顶层 LOGIN 根节点排在首位。 */
export function buildOrderedChildrenMap<T extends RawTreeNode>(nodes: T[]): {
  byId: Map<number, T>
  childrenByParent: Map<number | null, T[]>
  loginRoot: T | null
} {
  const byId = new Map<number, T>()
  for (const n of nodes) byId.set(n.id, n)

  const childrenByParent = new Map<number | null, T[]>()
  for (const n of nodes) {
    const pKey = n.parentId !== null && byId.has(n.parentId) ? n.parentId : null
    const bucket = childrenByParent.get(pKey) ?? []
    bucket.push(n)
    childrenByParent.set(pKey, bucket)
  }

  for (const [k, list] of childrenByParent) {
    list.sort((a, b) => {
      if (a.code === 'LOGIN') return -1
      if (b.code === 'LOGIN') return 1
      return a.id - b.id
    })
    childrenByParent.set(k, list)
  }

  const roots = childrenByParent.get(null) ?? []
  const loginRoot = roots.find(r => r.code === 'LOGIN') ?? roots[0] ?? null
  return { byId, childrenByParent, loginRoot }
}

/**
 * 计算当搜索框输入关键字时应保留显示的节点 ID 集合（命中节点自身 + 完整祖先链），空关键字返回 null 表示显示全部。
 */
export function computeSearchMatchedIds<T extends RawTreeNode>(
  nodes: T[],
  keyword: string,
  extraSearchText?: (node: T) => string,
): { visibleIds: Set<number>; autoExpandedIds: Set<number> } | null {
  const kw = keyword.trim().toLowerCase()
  if (!kw) return null

  const byId = new Map(nodes.map(n => [n.id, n]))
  const visibleIds = new Set<number>()
  const autoExpandedIds = new Set<number>()

  for (const n of nodes) {
    const extra = extraSearchText ? extraSearchText(n) : ''
    const hay = `${n.labelZh} ${n.code} ${UI_TYPE_LABELS[n.type]} ${extra}`.toLowerCase()
    if (!hay.includes(kw)) continue

    visibleIds.add(n.id)
    let curParent = n.parentId
    const guard = new Set<number>([n.id])
    while (curParent !== null && !guard.has(curParent)) {
      guard.add(curParent)
      const p = byId.get(curParent)
      if (!p) break
      visibleIds.add(p.id)
      autoExpandedIds.add(p.id)
      curParent = p.parentId
    }
  }

  return { visibleIds, autoExpandedIds }
}

/**
 * 将树节点按当前展开集合与可选搜索过滤展开为带缩进深度的平面渲染行列表。
 */
export function flattenVisiblePermissionTree<T extends RawTreeNode>(
  nodes: T[],
  expandedIds: ReadonlySet<number>,
  keyword = '',
  extraSearchText?: (node: T) => string,
): FlattenedTreeRow<T>[] {
  const { byId, childrenByParent } = buildOrderedChildrenMap(nodes)
  const searchState = computeSearchMatchedIds(nodes, keyword, extraSearchText)
  const effectiveExpanded = searchState
    ? new Set<number>([...expandedIds, ...searchState.autoExpandedIds])
    : expandedIds

  const descendantCache = new Map<number, number[]>()
  function collectGrantableDescendants(id: number, seen = new Set<number>()): number[] {
    if (descendantCache.has(id)) return descendantCache.get(id)!
    const acc: number[] = []
    seen.add(id)
    for (const child of childrenByParent.get(id) ?? []) {
      if (seen.has(child.id)) continue
      if (child.type !== 'DIRECTORY') acc.push(child.id)
      acc.push(...collectGrantableDescendants(child.id, seen))
    }
    descendantCache.set(id, acc)
    return acc
  }

  const rows: FlattenedTreeRow<T>[] = []

  function walk(parentId: number | null, depth: number, ancestorDis: boolean, ancestorMenus: number[], seen: Set<number>) {
    const children = childrenByParent.get(parentId) ?? []
    for (const child of children) {
      if (seen.has(child.id)) continue
      if (searchState && !searchState.visibleIds.has(child.id)) continue

      const rawKids = (childrenByParent.get(child.id) ?? []).filter(
        k => !searchState || searchState.visibleIds.has(k.id),
      )
      const hasChildren = rawKids.length > 0
      const isExpanded = effectiveExpanded.has(child.id)

      rows.push({
        node: child,
        depth,
        hasChildren,
        expanded: isExpanded,
        ancestorDisabled: ancestorDis,
        ancestorMenuIds: ancestorMenus,
        descendantGrantableIds: collectGrantableDescendants(child.id),
      })

      if (hasChildren && isExpanded) {
        const nextSeen = new Set(seen)
        nextSeen.add(child.id)
        const nextDis = ancestorDis || child.status !== 'ENABLED'
        const nextMenus = child.type === 'MENU' ? [...ancestorMenus, child.id] : ancestorMenus
        walk(child.id, depth + 1, nextDis, nextMenus, nextSeen)
      }
    }
  }

  // 若存在悬空节点（parentId 不在 byId 中）也已在 buildOrderedChildrenMap 归入 null 根列表
  void byId
  walk(null, 0, false, [], new Set<number>())
  return rows
}

/** 默认展开前两层容器节点（LOGIN 根与一级目录），使首次打开即可看清目录分组与主菜单。 */
export function defaultExpandedNodeIds<T extends RawTreeNode>(nodes: T[]): Set<number> {
  const { childrenByParent } = buildOrderedChildrenMap(nodes)
  const expanded = new Set<number>()
  for (const root of childrenByParent.get(null) ?? []) {
    expanded.add(root.id)
    for (const lv1 of childrenByParent.get(root.id) ?? []) {
      if (lv1.type === 'DIRECTORY' || lv1.type === 'MENU') {
        expanded.add(lv1.id)
      }
    }
  }
  return expanded
}

/**
 * 当用户勾选某个子菜单或按钮时，检测其生效所必需但尚未获得的顶层 LOGIN 与上级 MENU 节点。
 */
export function findMissingRequiredAncestorMenus<T extends RawTreeNode>(
  targetNodeId: number,
  nodes: T[],
  currentlyCheckedDirectIds: ReadonlySet<number>,
  inheritedEffectiveIds: ReadonlySet<number>,
): T[] {
  const { byId, loginRoot } = buildOrderedChildrenMap(nodes)
  const target = byId.get(targetNodeId)
  if (!target || target.type === 'DIRECTORY') return []

  const satisfied = (id: number) => currentlyCheckedDirectIds.has(id) || inheritedEffectiveIds.has(id)
  const missing: T[] = []
  const seen = new Set<number>([target.id])

  let cursor = target.parentId
  while (cursor !== null && !seen.has(cursor)) {
    seen.add(cursor)
    const p = byId.get(cursor)
    if (!p) break
    if (p.type === 'MENU' && !satisfied(p.id)) {
      missing.unshift(p)
    }
    cursor = p.parentId
  }

  if (loginRoot && loginRoot.id !== target.id && loginRoot.type === 'MENU' && !satisfied(loginRoot.id)) {
    if (!missing.some(m => m.id === loginRoot.id)) {
      missing.unshift(loginRoot)
    }
  }
  return missing
}

/**
 * 当用户取消勾选某个父菜单（或 LOGIN 根）且该父菜单未由下级角色继承提供时，找出当前已勾选但将因此失去生效前提的下级节点。
 */
export function findDownstreamDeactivatedNodes<T extends RawTreeNode>(
  uncheckedNodeId: number,
  nodes: T[],
  currentlyCheckedDirectIds: ReadonlySet<number>,
  inheritedEffectiveIds: ReadonlySet<number>,
): T[] {
  const { byId, childrenByParent } = buildOrderedChildrenMap(nodes)
  const target = byId.get(uncheckedNodeId)
  if (!target || target.type !== 'MENU' || inheritedEffectiveIds.has(uncheckedNodeId)) {
    return []
  }

  const affected: T[] = []
  const seen = new Set<number>([uncheckedNodeId])
  function collect(id: number) {
    for (const child of childrenByParent.get(id) ?? []) {
      if (seen.has(child.id)) continue
      seen.add(child.id)
      if (child.type !== 'DIRECTORY' && (currentlyCheckedDirectIds.has(child.id) || inheritedEffectiveIds.has(child.id))) {
        affected.push(child)
      }
      collect(child.id)
    }
  }
  collect(uncheckedNodeId)
  return affected
}

/**
 * 计算保存前的直接授权变更摘要（新增直接授权、撤销直接授权、撤销直接授权后仍由下级角色继承保持有效的节点）。
 */
export function computeDirectGrantDiff<T extends RawTreeNode>(
  nodes: T[],
  baselineDirectIds: ReadonlySet<number>,
  draftDirectIds: ReadonlySet<number>,
  inheritedFromJuniorIds: ReadonlySet<number>,
): {
  added: T[]
  removed: T[]
  stillEffectiveViaInheritance: T[]
  hasChanges: boolean
} {
  const byId = new Map(nodes.map(n => [n.id, n]))
  const added: T[] = []
  const removed: T[] = []
  const stillEffectiveViaInheritance: T[] = []

  for (const id of draftDirectIds) {
    if (!baselineDirectIds.has(id)) {
      const n = byId.get(id)
      if (n && n.type !== 'DIRECTORY') added.push(n)
    }
  }
  for (const id of baselineDirectIds) {
    if (!draftDirectIds.has(id)) {
      const n = byId.get(id)
      if (n) {
        removed.push(n)
        if (inheritedFromJuniorIds.has(id)) {
          stillEffectiveViaInheritance.push(n)
        }
      }
    }
  }

  return {
    added,
    removed,
    stillEffectiveViaInheritance,
    hasChanges: added.length > 0 || removed.length > 0,
  }
}
