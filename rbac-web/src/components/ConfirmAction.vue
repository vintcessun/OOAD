<script setup lang="ts">
import { ref } from 'vue'
import { NButton, NModal } from 'naive-ui'
import { formatApiError } from '@/api/rbac3'

const props = withDefaults(
  defineProps<{
    title: string
    description: string
    confirmText?: string
    danger?: boolean
    submit: () => Promise<void>
  }>(),
  {
    confirmText: '确认执行',
    danger: true,
  },
)

const emit = defineEmits<{ close: [] }>()
const busy = ref(false)
const error = ref('')

async function handleConfirm() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await props.submit()
    emit('close')
  } catch (cause) {
    error.value = formatApiError(cause)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <NModal
    :show="true"
    preset="card"
    :title="title"
    class="editor-modal"
    :mask-closable="false"
    :close-on-esc="!busy"
    :closable="!busy"
    @update:show="value => { if (!value && !busy) emit('close') }"
  >
    <p>{{ description }}</p>
    <p v-if="error" class="field-error" role="alert" style="margin-top: 10px">{{ error }}</p>
    <template #footer>
      <div class="dialog-actions">
        <NButton :disabled="busy" @click="emit('close')">取消</NButton>
        <NButton :type="danger ? 'error' : 'primary'" :loading="busy" :disabled="busy" @click="handleConfirm">
          {{ confirmText }}
        </NButton>
      </div>
    </template>
  </NModal>
</template>
