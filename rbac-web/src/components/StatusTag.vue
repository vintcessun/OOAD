<script setup lang="ts">
import { computed } from 'vue'
import { NTag } from 'naive-ui'

const props = defineProps<{ value: string }>()

const STATUS_MAP: Record<string, { label: string; type: 'success' | 'warning' | 'error' | 'info' | 'default' }> = {
  ENABLED: { label: '已启用', type: 'success' },
  ACTIVE: { label: '正常活跃', type: 'success' },
  DISABLED: { label: '已停用', type: 'warning' },
  DELETED: { label: '已删除', type: 'error' },
  PROTECTED: { label: '受保护', type: 'info' },
  AUTHENTICATED: { label: '仅需认证', type: 'default' },
  PUBLIC: { label: '公开访问', type: 'default' },
  DIRECTORY: { label: '目录', type: 'default' },
  MENU: { label: '菜单', type: 'info' },
  BUTTON: { label: '按钮', type: 'success' },
}

const resolved = computed(() => STATUS_MAP[props.value] ?? { label: props.value, type: 'default' as const })
</script>

<template>
  <NTag size="small" :type="resolved.type" :bordered="false" class="status-tag">
    {{ resolved.label }}
  </NTag>
</template>
