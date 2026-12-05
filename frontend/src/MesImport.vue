<script setup>
import { api } from './shared'
import { ref } from 'vue'
const props = defineProps({ type: String, input: Object })
const events = ref(null),
  loading = ref(false),
  error = ref(''),
  select = ref([])
const key = (e) => (props.type === 'losses' ? e.eventId : e.orderId + ' / ' + e.stepId)
function duplicate(e) {
  return props.type === 'losses'
    ? props.input.losses.some((x) => x.eventId === e.eventId)
    : props.input.feedback.some((x) => x.orderId === e.orderId && x.stepId === e.stepId && x.quantity >= e.quantity)
}
function reason(e) {
  if (duplicate(e)) return '已登记'
  if (props.type === 'losses' && !props.input.machines.some((m) => m.id === e.machineId)) return '工作区没有对应设备'
  if (props.type === 'feedback') {
    if (!props.input.orders.some((o) => o.id === e.orderId)) return '工作区没有对应工单'
    if (e.asOfDate && e.asOfDate >= props.input.startDate) return '请先将起排日调至反馈日期之后'
  }
  return ''
}
async function open() {
  loading.value = true
  error.value = ''
  select.value = []
  try {
    events.value = (await api('/mes/events'))[props.type]
  } catch (e) {
    error.value = e.message
  } finally {
    loading.value = false
  }
}
function apply() {
  for (const e of select.value) {
    if (reason(e)) continue
    const arr = props.input[props.type]
    const i = props.type === 'feedback' ? arr.findIndex((x) => x.orderId === e.orderId && x.stepId === e.stepId) : -1
    if (i < 0) arr.push({ ...e })
    else arr.splice(i, 1, { ...e })
  }
  events.value = null
}
</script>
<template>
  <button class="btn" :disabled="loading" @click="open">{{ loading ? '读取中…' : '导入 MES 事件' }}</button>
  <p v-if="error" class="invalid" role="alert">{{ error }}</p>
  <Teleport to="body"
    ><div class="overlay" v-if="events" @click.self="events = null">
      <div class="dialog" role="dialog" aria-modal="true" aria-label="导入 MES 事件">
        <header>
          <h2>导入本地 MES 事件</h2>
          <button class="icon" aria-label="关闭" @click="events = null">×</button>
        </header>
        <div class="dialog-body">
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>选择</th>
                  <th>来源记录</th>
                  <th>日期</th>
                  <th>反馈内容</th>
                  <th>状态</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="e in events" :key="key(e)">
                  <td>
                    <input
                      :aria-label="'选择 ' + key(e)"
                      type="checkbox"
                      v-model="select"
                      :value="e"
                      :disabled="!!reason(e)"
                    />
                  </td>
                  <td>{{ key(e) }}</td>
                  <td>{{ e.date || e.asOfDate }}</td>
                  <td>
                    {{ type === 'losses' ? e.machineId + ' 损失 ' + e.hours + ' h' : '累计完成 ' + e.quantity + ' 件' }}
                  </td>
                  <td>{{ reason(e) || '待导入' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
        <footer>
          <button class="btn" @click="events = null">取消</button
          ><button class="btn primary" :disabled="!select.length" @click="apply">
            导入所选（{{ select.length }}）
          </button>
        </footer>
      </div>
    </div></Teleport
  >
</template>
