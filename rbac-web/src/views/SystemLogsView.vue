<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { NButton, NTag } from 'naive-ui'
import { formatApiError, rbac3Chain2Api, type MongoSystemLogPageVO } from '@/api/rbac3'
import Notice from '@/components/Notice.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReadState from '@/components/ReadState.vue'
import TechText from '@/components/TechText.vue'

const route = useRoute()

const loading = ref(false)
const error = ref('')
const pageData = ref<MongoSystemLogPageVO | null>(null)
const selectedRow = ref<Record<string, unknown> | null>(null)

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

async function loadLogs() {
  loading.value = true
  error.value = ''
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

onMounted(() => {
  void loadLogs()
})
</script>

<template>
  <div>
    <PageHeader
      title="运行与安全日志"
      description="按 TraceId、结果分类或安全事件类型检索脱敏后的分层运行耗时日志与三表防篡改安全告警日志。"
    />

    <Notice v-if="error" type="error" urgent>{{ error }}</Notice>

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
                <NTag size="small" type="info" :bordered="false">{{ String(row.layer ?? 'API') }}</NTag>
                <small class="muted" style="margin-left: 6px">{{ String(row.backendStrategy ?? '') }}</small>
              </td>
              <td>
                <strong>{{ String(row.className ?? '') }}.{{ String(row.methodName ?? '') }}</strong>
                <div class="muted"><code>{{ String(row.httpMethod ?? '') }} {{ String(row.requestPath ?? '') }}</code></div>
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
                <NTag
                  size="small"
                  :type="row.severity === 'CRITICAL' ? 'error' : 'warning'"
                  :bordered="false"
                >
                  {{ String(row.severity ?? 'WARN') }}
                </NTag>
              </td>
              <td><code>{{ String(row.eventType ?? '') }}</code></td>
              <td>{{ String(row.detail ?? row.message ?? row.subject ?? '—') }}</td>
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
