<script setup>
import { computed, ref, watch } from 'vue'
import RecordEditor from './RecordEditor.vue'
import MesImport from './MesImport.vue'
import { api, num, copy, weekdays } from './shared'
const props = defineProps({ input: Object, type: String, locked: { type: Array, default: () => [] } })
const emit = defineEmits(['error'])
const labels = {
  orders: '工单',
  machines: '设备',
  products: '产品工艺',
  suppliers: '供应商',
  feedback: '完成反馈',
  losses: '故障损失',
}
const headers = {
  orders: ['工单编号', '产品', '排产量 / 总量', '预计总工时', '交期', '优先级'],
  machines: ['设备编号', '名称', '设备类型', '加工能力', '每日产能', '状态'],
  products: ['产品编号', '名称', '工艺路线'],
  suppliers: ['供应商编号', '名称', '加工能力', '交付周期（工作日）', '状态'],
  losses: ['日期', '设备', '损失工时', '原因'],
  feedback: ['工单', '工序', '累计完成', '实绩日期'],
}
const search = ref(''),
  editor = ref(null),
  removing = ref(null),
  importList = ref(null),
  selected = ref([]),
  importing = ref(false),
  importError = ref(''),
  exceptionDate = ref(''),
  exceptionValue = ref(false)
watch(
  () => props.type,
  () => {
    search.value = ''
    editor.value = null
    removing.value = null
    importList.value = null
  },
)
const prod = (id) => props.input.products.find((p) => p.id === id)?.name || id
function cols(r) {
  switch (props.type) {
    case 'orders':
      return [
        r.id,
        prod(r.productId),
        num(r.planQuantity ?? r.quantity) + ' / ' + num(r.quantity),
        num(r.totalHours) + ' h',
        r.dueDate,
        r.priority,
      ]
    case 'products':
      return [r.id, r.name, r.steps.map((x) => x.name + ' ' + x.share + '%').join(' → ')]
    case 'machines':
      return [r.id, r.name, r.type || '—', r.capability, num(r.dailyHours) + ' h', r.active ? '启用' : '停用']
    case 'suppliers':
      return [
        r.id,
        r.name,
        r.capability,
        r.bands
          .map((b) => b.minQty + '–' + (b.maxQty ?? '∞') + ' 件 / ' + (b.days == null ? '另议' : b.days + ' 天'))
          .join('　'),
        r.active ? '启用' : '停用',
      ]
    case 'losses':
      return [r.date, r.machineId, num(r.hours) + ' h', r.reason || '—']
    case 'feedback':
      return [r.orderId, r.stepId, num(r.quantity) + ' 件', r.asOfDate || '—']
    default:
      return []
  }
}
const filtered = computed(() =>
  (props.input[props.type] || [])
    .map((r, i) => ({ r, i, cells: cols(r) }))
    .filter((row) => row.cells.join(' ').toLowerCase().includes(search.value.trim().toLowerCase())),
)
function initial() {
  switch (props.type) {
    case 'orders':
      return { id: '', productId: '', quantity: 1, totalHours: 1, dueDate: props.input.startDate, priority: 'P2' }
    case 'machines':
      return { id: '', name: '', capability: '', dailyHours: 8, active: true }
    case 'products':
      return { id: '', name: '', steps: [] }
    case 'suppliers':
      return { id: '', name: '', capability: '', active: true, bands: [] }
    case 'losses':
      return { machineId: '', date: props.input.startDate, hours: 1 }
    case 'feedback':
      return { orderId: '', stepId: '', quantity: 0 }
  }
}
function apply(row) {
  const rows = props.input[props.type],
    index = editor.value.i
  if (
    props.type === 'feedback' &&
    rows.some((x, i) => i !== index && x.orderId === row.orderId && x.stepId === row.stepId)
  ) {
    editor.value.error = '同一工单工序已有累计反馈，请编辑原记录。'
    return
  }
  if (index < 0) rows.push(row)
  else rows.splice(index, 1, row)
  editor.value = null
}
function confirmRemoval() {
  const i = removing.value.i,
    r = props.input[props.type][i]
  const used =
    (props.type === 'products' && props.input.orders.some((o) => o.productId === r.id)) ||
    ((props.type === 'machines' || props.type === 'suppliers') &&
      [...props.input.products, ...props.input.orders].some((x) =>
        x.steps?.some(
          (s) =>
            s.type === (props.type === 'machines' ? 'INTERNAL' : 'OUTSOURCE') &&
            s.resources.some((item) => item.id === r.id),
        ),
      )) ||
    (props.type === 'machines' && props.input.losses.some((x) => x.machineId === r.id)) ||
    (props.type === 'orders' && props.input.feedback.some((x) => x.orderId === r.id))
  if (used) {
    removing.value = null
    emit('error', '此记录已被其他输入引用，请先修改关联记录。')
    return
  }
  props.input[props.type].splice(i, 1)
  removing.value = null
}
const importedFields = ['productId', 'quantity', 'totalHours', 'dueDate', 'priority']
const fieldLabels = { productId: '产品', quantity: '件数', totalHours: '总工时', dueDate: '交期', priority: '优先级' }
function importChanges(row) {
  const old = props.input.orders.find((o) => o.id === row.id)
  return old
    ? importedFields
        .filter((k) => old[k] !== row[k])
        .map((k) => fieldLabels[k] + ' ' + old[k] + ' → ' + row[k])
        .join(' / ')
    : ''
}
function importState(row) {
  const old = props.input.orders.find((o) => o.id === row.id)
  return old
    ? importedFields.some((k) => old[k] !== row[k])
      ? '有变化 · ' + importChanges(row)
      : '已在排程池'
    : '待导入'
}
async function openImport() {
  importing.value = true
  importError.value = ''
  selected.value = []
  try {
    importList.value = await api('/erp/orders')
  } catch (e) {
    emit('error', e.message)
  } finally {
    importing.value = false
  }
}
function importSelected() {
  for (const row of importList.value.filter((x) => selected.value.includes(x.id))) {
    if (!props.input.products.some((p) => p.id === row.productId)) {
      importError.value = row.id + ' 缺少产品工艺 ' + row.productId + '，请先维护产品。'
      return
    }
  }
  for (const row of importList.value.filter((x) => selected.value.includes(x.id))) {
    const i = props.input.orders.findIndex((o) => o.id === row.id)
    if (i < 0) props.input.orders.push(copy(row))
    else {
      const old = props.input.orders[i]
      const updated = { ...old, ...row }
      if (old.productId !== row.productId) {
        delete updated.steps
        delete updated.agreedDays
      }
      props.input.orders.splice(i, 1, updated)
    }
  }
  importList.value = null
}
function addException() {
  props.input.calendar.exceptions[exceptionDate.value] = exceptionValue.value
  exceptionDate.value = ''
}
function toggleDay(day) {
  const days = props.input.calendar.weekdays
  props.input.calendar.weekdays = days.includes(day) ? days.filter((x) => x !== day) : [...days, day].sort()
}
</script>
<template>
  <section v-if="type === 'calendar'" class="panel">
    <div class="panel-head">
      <div>
        <h2>工厂日历</h2>
        <p>例外日期优先于每周工作日。</p>
      </div>
    </div>
    <div class="panel-body">
      <h3>每周工作日</h3>
      <div class="week">
        <button
          v-for="(w, i) in weekdays"
          :key="w"
          :aria-pressed="input.calendar.weekdays.includes(i + 1)"
          :class="{ selected: input.calendar.weekdays.includes(i + 1) }"
          @click="toggleDay(i + 1)"
        >
          周{{ w }}
        </button>
      </div>
      <h3>例外日期</h3>
      <form
        class="filters"
        @submit.prevent="addException"
      >
        <input type="date" required v-model="exceptionDate" aria-label="例外日期" /><select
          v-model="exceptionValue"
          aria-label="日历例外"
        >
          <option :value="true">调班工作</option>
          <option :value="false">停工休息</option></select
        ><button class="btn">添加或更新</button>
      </form>
      <table>
        <thead>
          <tr>
            <th>日期</th>
            <th>类型</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="d in Object.keys(input.calendar.exceptions).sort()" :key="d">
            <td>{{ d }}</td>
            <td>{{ input.calendar.exceptions[d] ? '调班工作' : '停工休息' }}</td>
            <td><button class="text danger" @click="delete input.calendar.exceptions[d]">移除</button></td>
          </tr>
        </tbody>
      </table>
      <p v-if="!Object.keys(input.calendar.exceptions).length" class="empty">尚未设置例外日期</p>
    </div>
  </section>
  <section v-else class="panel">
    <div class="panel-head">
      <div>
        <h2>{{ type === 'orders' ? '排程工单池' : labels[type] + '列表' }}</h2>
        <p>
          {{
            {
              orders: '勾选参与本次试算的工单。已发布工单自动参与，以保留资源占用。',
              machines: '维护设备能力、日工时和可用状态。',
              products: '按加工顺序维护工序、工时占比和资源配比。',
              suppliers: '按供应商能力和委外件数维护交付周期。',
              losses: '按设备和日期登记工时损失，试算时从当日产能中扣除。',
              feedback: '按工单工序登记起排日前累计完成量，试算仅安排剩余工作。',
            }[type]
          }}
        </p>
      </div>
      <div class="actions">
        <MesImport v-if="type === 'losses' || type === 'feedback'" :key="type" :type="type" :input="input" /><button
          v-if="type === 'orders'"
          class="btn"
          :disabled="importing"
          @click="openImport"
        >
          {{ importing ? '读取中…' : '导入 ERP 工单' }}</button
        ><button class="btn accent" @click="editor = { i: -1, r: initial() }">＋ 新增{{ labels[type] }}</button>
      </div>
    </div>
    <div class="filter-strip">
      <input
        type="search"
        v-model="search"
        :placeholder="'搜索' + labels[type]"
        :aria-label="'搜索' + labels[type]"
      /><small>共 {{ filtered.length }} 条</small>
    </div>
    <div class="table-scroll">
      <table>
        <thead>
          <tr>
            <th v-if="type === 'orders'">参与</th>
            <th v-for="h in headers[type]" :key="h">{{ h }}</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in filtered" :key="row.i">
            <td v-if="type === 'orders'">
              <input
                type="checkbox"
                :aria-label="'参与试算 ' + row.r.id"
                :checked="row.r.included !== false"
                :disabled="locked.includes(row.r.id)"
                :title="locked.includes(row.r.id) ? '已发布，锁定参与' : ''"
                @change="row.r.included = $event.target.checked"
              />
            </td>
            <td v-for="(c, j) in row.cells" :key="j" :class="{ mono: j === 0 }">
              <span :class="{ pill: c === '启用' || (type === 'orders' && j === 5), warm: c === 'P1' }">{{ c }}</span>
            </td>
            <td class="row-actions">
              <button class="text" @click="editor = { i: row.i, r: row.r }">编辑</button
              ><button
                class="text secondary"
                :disabled="type === 'orders' && locked.includes(row.r.id)"
                @click="removing = row"
              >
                移除
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <p class="empty" v-if="!filtered.length">{{ search ? '没有匹配的记录' : '暂无记录' }}</p>
  </section>
  <RecordEditor
    v-if="editor"
    :type="type"
    :input="input"
    :initial="editor.r"
    :existing="editor.i >= 0"
    :parent-error="editor.error"
    @close="editor = null"
    @save="apply"
  />
  <div v-if="removing" class="overlay" @click.self="removing = null">
    <section class="dialog small" role="dialog" aria-modal="true">
      <header>
        <h2>移除{{ labels[type] }}</h2>
      </header>
      <div class="dialog-body">确认从工作区移除 {{ removing.cells[0] }}？</div>
      <footer>
        <button class="btn" @click="removing = null">取消</button
        ><button class="btn primary" @click="confirmRemoval">确认移除</button>
      </footer>
    </section>
  </div>
  <div v-if="importList" class="overlay" @click.self="importList = null">
    <section class="dialog" role="dialog" aria-modal="true" aria-label="导入 ERP 工单">
      <header>
        <h2>导入 ERP 工单</h2>
        <button class="icon" @click="importList = null" aria-label="关闭">×</button>
      </header>
      <div class="dialog-body">
        <p class="muted">来源为本地模拟 ERP。勾选变更工单将更新产品、数量、工时、交期和优先级。</p>
        <div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>选择</th>
                <th>工单</th>
                <th>产品</th>
                <th>件数</th>
                <th>交期</th>
                <th>状态</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in importList" :key="r.id">
                <td>
                  <input
                    type="checkbox"
                    :aria-label="'选择 ' + r.id"
                    :disabled="importState(r) === '已在排程池'"
                    :value="r.id"
                    v-model="selected"
                  />
                </td>
                <td>{{ r.id }}</td>
                <td>{{ prod(r.productId) }}</td>
                <td>{{ r.quantity }}</td>
                <td>{{ r.dueDate }}</td>
                <td>{{ importState(r) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-if="importError" class="alert error">{{ importError }}</p>
      </div>
      <footer>
        <button class="btn" @click="importList = null">取消</button
        ><button class="btn primary" :disabled="!selected.length" @click="importSelected">
          导入所选（{{ selected.length }}）
        </button>
      </footer>
    </section>
  </div>
</template>
