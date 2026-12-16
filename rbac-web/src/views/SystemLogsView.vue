<script setup lang="ts">
import { onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { NButton, NTag } from 'naive-ui'
import {
  formatApiError,
  getLastBusinessTrace,
  rbac3Chain2Api,
  type DepartmentCacheProbeSample,
  type LastRbac3TraceInfo,
  type MongoSystemLogPageVO,
} from '@/api/rbac3'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReadState from '@/components/ReadState.vue'
import TechText from '@/components/TechText.vue'

const route = useRoute()

const loading = ref(false)
const error = ref('')
const pageData = ref<MongoSystemLogPageVO | null>(null)
const selectedRow = ref<Record<string, unknown> | null>(null)
const recentTrace = ref<LastRbac3TraceInfo | null>(getLastBusinessTrace())

const probingCache = ref(false)
const probeSamples = ref<DepartmentCacheProbeSample[]>([])
const probeError = ref('')

const filters = reactive({
  logCategory: 'OPERATION' as 'OPERATION' | 'SECURITY',
  traceId: typeof route.query.traceId === 'string' ? route.query.traceId : '',
  eventType: '',
  outcome: '',
  minDurationMs: undefined as number | undefined,
  page: 1,
})

function formatTime(val: unknown): string {
  if (typeof val !== 'string' || !val) return '—'
  const d = new Date(val)
  return Number.isNaN(d.getTime()) ? val : d.toLocaleString('zh-CN', { hour12: false })
}

function switchCategory(cat: 'OPERATION' | 'SECURITY') {
  filters.logCategory = cat
  filters.page = 1
  void loadLogs()
}

function filterByTraceId(traceId: string) {
  if (!traceId) return
  filters.logCategory = 'OPERATION'
  filters.traceId = traceId
  filters.page = 1
  void loadLogs()
}

async function runTwoPassDepartmentCacheProbe() {
  if (probingCache.value) return
  probingCache.value = true
  probeError.value = ''
  probeSamples.value = []
  try {
    const first = await rbac3Chain2Api.probeEnabledDepartmentsWithTrace(1)
    const second = await rbac3Chain2Api.probeEnabledDepartmentsWithTrace(2)
    probeSamples.value = [first, second]
    recentTrace.value = getLastBusinessTrace()
    if (first.traceId) {
      filterByTraceId(first.traceId)
    }
  } catch (cause) {
    probeError.value = formatApiError(cause, '连续请求高频部门目录接口失败')
  } finally {
    probingCache.value = false
  }
}

async function loadLogs() {
  loading.value = true
  error.value = ''
  recentTrace.value = getLastBusinessTrace()
  try {
    const resp = await rbac3Chain2Api.queryMongoSystemLogs({
      logCategory: filters.logCategory,
      traceId: filters.traceId.trim() || undefined,
      eventType: filters.eventType.trim() || undefined,
      outcome: filters.outcome || undefined,
      minDurationMs: filters.minDurationMs,
      page: filters.page,
      pageSize: 25,
    })
    pageData.value = resp.data
    selectedRow.value = resp.data.items[0] ?? null
  } catch (cause) {
    error.value = formatApiError(cause, '检索运行与安全日志失败')
  } finally {
    loading.value = false
  }
}

watch(
  () => route.query.traceId,
  qTrace => {
    if (typeof qTrace === 'string' && qTrace !== filters.traceId) {
      filters.traceId = qTrace
      filters.page = 1
      void loadLogs()
    }
  },
)

onMounted(() => {
  void loadLogs()
})
</script>

<template>
  <div>
    <PageHeader
      title="运行与安全日志"
      description="按 TraceId、结果分类或安全事件类型检索脱敏后的 MongoDB 分层运行耗时日志（30 天 TTL）与三表防篡改安全告警日志（180 天 TTL）。"
    />

    <Notice v-if="error" type="error" urgent>{{ error }}</Notice>

    <!-- 最近一次业务接口请求 TraceId 快捷联动栏（便于现场对照后端日志与 MongoDB） -->
    <div
      v-if="recentTrace"
      class="surface padded"
      style="margin-bottom: 12px; display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px"
      data-testid="recent-business-trace-bar"
    >
      <div style="display: flex; flex-wrap: wrap; align-items: center; gap: 8px">
        <span class="muted">最近业务请求：</span>
        <code>{{ recentTrace.method }} {{ recentTrace.url }}</code>
        <NTag size="small" type="info" :bordered="false">{{ recentTrace.plane }}</NTag>
        <span class="muted">TraceId：</span>
        <TechText :value="recentTrace.traceId" />
      </div>
      <div class="row-actions">
        <NButton size="small" @click="filterByTraceId(recentTrace.traceId)">
          填入此 TraceId 检索全链路
        </NButton>
        <NButton
          v-if="filters.traceId"
          size="small"
          @click="filters.traceId = ''; filters.page = 1; loadLogs()"
        >
          清除 TraceId 筛选
        </NButton>
      </div>
    </div>

    <!-- 可折叠：高频部门目录连续两次请求 Redis 缓存命中与日志消失现场核验 -->
    <details class="surface padded" style="margin-bottom: 14px" data-testid="redis-cache-probe-panel">
      <summary style="cursor: pointer; font-weight: 600">
        高频目录接口 Redis 读缓存与分层日志现场核验（连续两次请求 GET /auth/departments）
      </summary>
      <p class="help-text" style="margin: 8px 0 10px">
        连续两次请求同一页启用部门目录（<code>GET /auth/departments?page=1&amp;pageSize=10</code>），对比第 1 次查库回填与第 2 次命中
        <code>rbac:dept-page</code> / <code>rbac:reactive:dept-page</code> 缓存后的响应耗时及分层日志变化。
      </p>
      <div class="row-actions" style="margin-bottom: 10px">
        <NButton size="small" type="primary" :loading="probingCache" @click="runTwoPassDepartmentCacheProbe">
          连续发起 2 次同一页部门查询
        </NButton>
      </div>
      <Notice v-if="probeError" type="error">{{ probeError }}</Notice>
      <table v-if="probeSamples.length > 0" class="data-table">
        <thead>
          <tr>
            <th>请求次序</th>
            <th>处理平面</th>
            <th>返回结果摘要</th>
            <th>客户端往返耗时</th>
            <th>请求 TraceId</th>
            <th>日志对照</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="s in probeSamples" :key="s.seq">
            <td><strong>第 {{ s.seq }} 次查询</strong></td>
            <td><NTag size="small" type="info" :bordered="false">{{ s.plane }}</NTag></td>
            <td>共 {{ s.total }} 项（首项 <code>{{ s.firstDepartmentCode }}</code>）</td>
            <td><code>{{ s.durationMs }} ms</code></td>
            <td><TechText v-if="s.traceId" :value="s.traceId" /><span v-else class="muted">—</span></td>
            <td>
              <NButton v-if="s.traceId" size="tiny" @click="filterByTraceId(s.traceId)">
                查此次 TraceId 日志
              </NButton>
            </td>
          </tr>
        </tbody>
      </table>
    </details>

    <section class="surface toolbar" style="margin-bottom: 16px">
      <div class="segmented-tabs" role="tablist">
        <button
          type="button"
          role="tab"
          :class="{ 'is-active': filters.logCategory === 'OPERATION' }"
          @click="switchCategory('OPERATION')"
        >
          分层运行耗时日志
        </button>
        <button
          type="button"
          role="tab"
          :class="{ 'is-active': filters.logCategory === 'SECURITY' }"
          @click="switchCategory('SECURITY')"
        >
          安全与完整性告警日志
        </button>
      </div>

      <div class="field">
        <label for="log-trace">链路追踪 TraceId</label>
        <input id="log-trace" v-model="filters.traceId" placeholder="输入 TraceId 串联全链路" @keyup.enter="filters.page = 1; loadLogs()" />
      </div>

      <div v-if="filters.logCategory === 'OPERATION'" class="field" style="width: 150px">
        <label for="log-outcome">执行结果</label>
        <select id="log-outcome" v-model="filters.outcome" @change="filters.page = 1; loadLogs()">
          <option value="">全部结果</option>
          <option value="OK">正常 (OK)</option>
          <option value="CLIENT_ERROR">客户端拒绝 (4xx)</option>
          <option value="SERVER_ERROR">服务异常 (5xx)</option>
        </select>
      </div>
      <div v-else class="field">
        <label for="log-event">安全事件类型</label>
        <input id="log-event" v-model="filters.eventType" placeholder="如 LOGIN_LOCKOUT_TRIGGERED" @keyup.enter="filters.page = 1; loadLogs()" />
      </div>

      <NButton type="primary" @click="filters.page = 1; loadLogs()">查询日志</NButton>
    </section>

    <div class="grant-tree-and-source">
      <section class="surface table-scroll">
        <ReadState
          v-if="loading || !pageData || pageData.items.length === 0"
          :loading="loading"
          :empty="!loading && (!pageData || pageData.items.length === 0)"
          description="当前筛选条件下暂无日志记录"
        />
        <table v-else-if="filters.logCategory === 'OPERATION'" class="data-table">
          <thead>
            <tr>
              <th>记录时间</th>
              <th>TraceId</th>
              <th>架构分层与范式</th>
              <th>组件方法与请求路径</th>
              <th>耗时</th>
              <th>结果</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="(row, idx) in pageData.items"
              :key="idx"
              :class="{ 'is-selected-row': selectedRow === row }"
              style="cursor: pointer"
              @click="selectedRow = row"
            >
              <td class="one-line">{{ formatTime(row.occurredAt) }}</td>
              <td>
                <TechText v-if="row.traceId" :value="String(row.traceId)" />
                <span v-else class="muted">—</span>
              </td>
              <td>
                <NTag size="small" type="info" :bordered="false">{{ String(row.spanLayer ?? row.layer ?? 'API') }}</NTag>
                <small class="muted" style="margin-left: 6px">{{ String(row.backendStrategy ?? '') }}</small>
              </td>
              <td>
                <strong>{{ String(row.className ?? '') }}.{{ String(row.methodName ?? '') }}</strong>
                <div class="muted"><code>{{ String(row.httpMethod ?? '') }} {{ String(row.pathTemplate ?? row.requestPath ?? '') }}</code></div>
              </td>
              <td><code>{{ String(row.durationMs ?? 0) }} ms</code></td>
              <td>
                <NTag
                  size="small"
                  :type="row.outcome === 'OK' ? 'success' : row.outcome === 'CLIENT_ERROR' ? 'warning' : 'error'"
                  :bordered="false"
                >
                  {{ String(row.outcome ?? '') }} ({{ String(row.httpStatus ?? 200) }})
                </NTag>
              </td>
            </tr>
          </tbody>
        </table>

        <table v-else class="data-table">
          <thead>
            <tr>
              <th>告警时间</th>
              <th>TraceId</th>
              <th>严重级别</th>
              <th>安全事件类型</th>
              <th>主体与说明</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="(row, idx) in pageData.items"
              :key="idx"
              :class="{ 'is-selected-row': selectedRow === row }"
              style="cursor: pointer"
              @click="selectedRow = row"
            >
              <td class="one-line">{{ formatTime(row.occurredAt) }}</td>
              <td>
                <TechText v-if="row.traceId" :value="String(row.traceId)" />
                <span v-else class="muted">—</span>
              </td>
              <td>
                <NTag
                  size="small"
                  :type="row.severity === 'CRITICAL' ? 'error' : 'warning'"
                  :bordered="false"
                >
                  {{ String(row.severity ?? 'WARN') }}
                </NTag>
              </td>
              <td><code>{{ String(row.eventType ?? '') }}</code></td>
              <td>{{ String(row.detail ?? row.message ?? row.actorSubject ?? row.subject ?? '—') }}</td>
            </tr>
          </tbody>
        </table>
      </section>

      <aside v-if="selectedRow" class="surface padded provenance-pane" aria-label="单条日志技术详情">
        <div class="section-heading" style="padding-top: 0">
          <h2>日志技术详情</h2>
        </div>
        <div v-if="selectedRow.traceId" style="margin-bottom: 10px">
          <span class="muted">TraceId：</span>
          <TechText :value="String(selectedRow.traceId)" />
        </div>
        <pre>{{ JSON.stringify(selectedRow, null, 2) }}</pre>
      </aside>
    </div>
  </div>
</template>
