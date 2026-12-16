<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { NButton, NTag } from 'naive-ui'
import {
  formatApiError,
  rbac3AdminApi,
  type AuditLogItemVO,
  type SystemSummaryVO,
} from '@/api/rbac3'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReadState from '@/components/ReadState.vue'
import TechText from '@/components/TechText.vue'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()

const loading = ref(false)
const error = ref('')
const systems = ref<SystemSummaryVO[]>([])
const items = ref<AuditLogItemVO[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20
const selectedLog = ref<AuditLogItemVO | null>(null)

const filters = reactive({
  sourceSystemCode: '',
  actor: '',
  eventType: '',
  target: '',
  courseId: '',
})

function formatTime(iso: string): string {
  if (!iso) return '—'
  const d = new Date(iso)
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleString('zh-CN', { hour12: false })
}

async function loadAudit() {
  loading.value = true
  error.value = ''
  try {
    const resp = await rbac3AdminApi.queryAuditLogs({
      sourceSystemCode: filters.sourceSystemCode || undefined,
      actor: filters.actor.trim() || undefined,
      eventType: filters.eventType.trim() || undefined,
      target: filters.target.trim() || undefined,
      courseId: filters.courseId.trim() || undefined,
      page: page.value,
      pageSize,
    })
    items.value = resp.data.items
    total.value = resp.data.total
    selectedLog.value = resp.data.items[0] ?? null
  } catch (cause) {
    error.value = formatApiError(cause, '检索操作审计记录失败')
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  try {
    const sysResp = await rbac3AdminApi.listSystems()
    systems.value = sysResp.data
  } catch {
    /* ignore optional system dropdown failure */
  }
  await loadAudit()
})
</script>

<template>
  <div>
    <PageHeader
      title="操作审计"
      description="核查权限中心与接入课程系统的权威业务变更记录，清晰回答「谁在何时对什么对象执行了哪项变更」。"
    />

    <Notice v-if="error" type="error" urgent>{{ error }}</Notice>

    <section class="surface toolbar" style="margin-bottom: 16px">
      <div class="field">
        <label for="aud-sys">来源系统</label>
        <select id="aud-sys" v-model="filters.sourceSystemCode" @change="page = 1; loadAudit()">
          <option value="">全部业务系统</option>
          <option v-for="s in systems" :key="s.id" :value="s.code">{{ s.name }} ({{ s.code }})</option>
        </select>
      </div>
      <div class="field">
        <label for="aud-actor">操作人姓名 / 主体</label>
        <input id="aud-actor" v-model="filters.actor" placeholder="例如：张院长" @keyup.enter="page = 1; loadAudit()" />
      </div>
      <div class="field">
        <label for="aud-event">事件类型</label>
        <input id="aud-event" v-model="filters.eventType" placeholder="例如：ROLE_UI_GRANTS_REPLACED" @keyup.enter="page = 1; loadAudit()" />
      </div>
      <div class="field">
        <label for="aud-target">变更摘要关键字</label>
        <input id="aud-target" v-model="filters.target" placeholder="搜索目标描述" @keyup.enter="page = 1; loadAudit()" />
      </div>
      <div class="field">
        <label for="aud-course">课程编号（可选）</label>
        <input id="aud-course" v-model="filters.courseId" placeholder="例如：cpm-course-610001" @keyup.enter="page = 1; loadAudit()" />
      </div>
      <NButton type="primary" @click="page = 1; loadAudit()">检索审计</NButton>
    </section>

    <div class="grant-tree-and-source">
      <section class="surface table-scroll">
        <ReadState
          v-if="loading || items.length === 0"
          :loading="loading"
          :empty="!loading && items.length === 0"
          description="当前筛选条件下暂无操作审计记录"
        />
        <table v-else class="data-table">
          <thead>
            <tr>
              <th>发生时间</th>
              <th>操作人</th>
              <th>来源系统</th>
              <th>业务事件与变更摘要</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="item in items"
              :key="item.id"
              :class="{ 'is-selected-row': selectedLog?.id === item.id }"
              style="cursor: pointer"
              @click="selectedLog = item"
            >
              <td class="one-line">{{ formatTime(item.occurredAt) }}</td>
              <td>
                <strong>{{ item.actor?.name || '系统任务' }}</strong>
                <NTag v-if="item.actor?.deleted" size="small" type="warning" :bordered="false" style="margin-left: 4px">
                  已注销账号
                </NTag>
              </td>
              <td><code>{{ item.sourceSystemCode }}</code></td>
              <td>
                <div><strong>{{ item.target }}</strong></div>
                <small class="muted"><code>{{ item.eventType }}</code> · {{ item.objectType }}#{{ item.objectId }}</small>
              </td>
            </tr>
          </tbody>
        </table>

        <div v-if="total > pageSize" class="pager">
          <span>共 {{ total }} 条</span>
          <NButton size="small" :disabled="page <= 1" @click="page--; loadAudit()">上一页</NButton>
          <span>第 {{ page }} 页</span>
          <NButton size="small" :disabled="page * pageSize >= total" @click="page++; loadAudit()">下一页</NButton>
        </div>
      </section>

      <aside v-if="selectedLog" class="surface padded provenance-pane" aria-label="审计变更详情">
        <div class="section-heading" style="padding-top: 0">
          <h2>审计记录 #{{ selectedLog.id }}</h2>
          <NTag size="small" type="info" :bordered="false">{{ selectedLog.sourceSystemCode }}</NTag>
        </div>

        <dl class="description-grid">
          <div><dt>操作人</dt><dd>{{ selectedLog.actor?.name || '—' }} <small class="muted">{{ selectedLog.actor?.subject }}</small></dd></div>
          <div><dt>发生时间</dt><dd>{{ formatTime(selectedLog.occurredAt) }}</dd></div>
          <div><dt>事件与对象</dt><dd><code>{{ selectedLog.eventType }}</code>（{{ selectedLog.objectType }} · {{ selectedLog.objectId }}）</dd></div>
          <div v-if="selectedLog.courseId || selectedLog.classId">
            <dt>关联课程 / 班级</dt>
            <dd>{{ selectedLog.courseId || '—' }} / {{ selectedLog.classId || '—' }}</dd>
          </div>
        </dl>

        <section class="subsection">
          <h3>变更前后快照对比</h3>
          <div class="diff-grid" style="margin-top: 8px">
            <div>
              <strong class="muted">变更前（Before）</strong>
              <pre style="margin-top: 6px">{{ JSON.stringify(selectedLog.before ?? {}, null, 2) }}</pre>
            </div>
            <div>
              <strong class="muted">变更后（After）</strong>
              <pre style="margin-top: 6px">{{ JSON.stringify(selectedLog.after ?? {}, null, 2) }}</pre>
            </div>
          </div>
        </section>

        <details class="derived-api-drawer" style="margin-top: 14px">
          <summary>技术追踪标识（TraceId / 幂等 RequestId）</summary>
          <div style="margin-top: 8px; display: grid; gap: 6px">
            <div><span class="muted">TraceId：</span> <TechText :value="selectedLog.traceId" /></div>
            <div><span class="muted">幂等 RequestId：</span> <TechText :value="selectedLog.requestId" /></div>
            <RouterLink
              v-if="auth.canVisit('/system-logs') && selectedLog.traceId"
              :to="{ path: '/system-logs', query: { traceId: selectedLog.traceId } }"
            >
              联动查看该笔变更的分层运行耗时日志 ↗
            </RouterLink>
          </div>
        </details>
      </aside>
    </div>
  </div>
</template>
