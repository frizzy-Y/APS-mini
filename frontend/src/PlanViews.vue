<script setup>
import { computed, ref, watch } from 'vue'
import { num, workday, dayNumber, isoDay, planState } from './shared'
import OrderBreakdown from './OrderBreakdown.vue'
const props = defineProps({ plan: Object, base: Object, view: String })
const emit = defineEmits(['run'])
const day = ref(''),
  machine = ref(''),
  orderId = ref(''),
  pageStart = ref('')
const input = computed(() => props.plan?.input)
const tasks = computed(() => props.plan?.result?.tasks || [])
const orders = computed(() => props.plan?.result?.orders || [])
const dateRange = computed(() => {
  const dates = [
    input.value?.startDate,
    ...tasks.value.flatMap((t) => [t.date, t.endDate]),
    ...orders.value.map((o) => o.finishDate),
  ]
    .filter(Boolean)
    .sort()
  return [dates[0], dates.at(-1)]
})
watch(
  () => props.plan?.id,
  () => {
    day.value = dateRange.value[0] || ''
    pageStart.value = dateRange.value[0] || ''
    machine.value = ''
    orderId.value = ''
  },
  { immediate: true },
)
const days = computed(() => {
  if (!pageStart.value) return []
  return Array.from({ length: 14 }, (_, i) => isoDay(dayNumber(pageStart.value) + i))
})
function shift(span) {
  pageStart.value = isoDay(dayNumber(pageStart.value) + span)
}
const matches = (row, order) => !order || row.orderId === order
const internal = computed(() => tasks.value.filter((t) => t.type === 'INTERNAL' && t.date === day.value))
const uniqueLosses = computed(() => {
  const seen = new Set()
  return (input.value?.losses || []).filter((loss) => {
    if (!loss.eventId) return true
    if (seen.has(loss.eventId)) return false
    seen.add(loss.eventId)
    return true
  })
})
const totals = computed(() =>
  (input.value?.machines || [])
    .filter((m) => !machine.value || m.id === machine.value)
    .map((m) => {
      const assigned = internal.value.filter((t) => t.resourceId === m.id),
        used = assigned.reduce((s, t) => s + t.hours, 0)
      const lost = uniqueLosses.value
        .filter((x) => x.machineId === m.id && x.date === day.value)
        .reduce((s, x) => s + x.hours, 0)
      const available =
        assigned[0]?.availableHours ??
        (m.active && workday(day.value, input.value.calendar) ? Math.max(0, m.dailyHours - lost) : 0)
      return {
        m,
        used,
        available,
        qty: assigned.reduce((s, t) => s + t.quantity, 0),
        percent: available ? Math.round((used / available) * 100) : 0,
      }
    }),
)
const dayTasks = computed(() =>
  tasks.value.filter(
    (t) =>
      t.date <= day.value &&
      (t.endDate || t.date) >= day.value &&
      (!machine.value || t.resourceId === machine.value) &&
      matches(t, orderId.value),
  ),
)
const gantt = computed(() => {
  const rows = new Map()
  for (const task of tasks.value) {
    if (!matches(task, orderId.value)) continue
    const key = JSON.stringify([task.orderId, task.stepId, task.resourceId])
    if (!rows.has(key)) rows.set(key, { ...task, byDay: [], segments: [] })
    rows.get(key).segments.push(task)
  }
  const schedule = new Map(orders.value.map((o) => [o.orderId, o]))
  return Array.from(rows.values()).map((row) => ({
    ...row,
    order: schedule.get(row.orderId),
    byDay: days.value.map((d) => row.segments.filter((t) => t.date <= d && (t.endDate || t.date) >= d)),
  }))
})
function aggregate(plan) {
  const map = new Map()
  for (const t of plan?.result?.tasks || []) {
    const key = JSON.stringify([t.orderId, t.stepId, t.resourceId, t.date, t.endDate || t.date])
    if (!map.has(key)) map.set(key, { ...t, hours: 0, quantity: 0 })
    map.get(key).hours += Number(t.hours || 0)
    map.get(key).quantity += Number(t.quantity || 0)
  }
  return map
}
const changes = computed(() => {
  const a = aggregate(props.base),
    b = aggregate(props.plan)
  return [...new Set([...a.keys(), ...b.keys()])]
    .map((key) => ({ a: a.get(key), b: b.get(key), t: b.get(key) || a.get(key) }))
    .filter((x) => x.a?.quantity !== x.b?.quantity || Math.abs((x.a?.hours || 0) - (x.b?.hours || 0)) > 0.00001)
    .filter((x) => matches(x.t, orderId.value))
    .sort((x, y) => x.t.date.localeCompare(y.t.date) || x.t.orderId.localeCompare(y.t.orderId))
})
const deliveries = computed(() => {
  const a = new Map((props.base?.result?.orders || []).map((o) => [o.orderId, o]))
  const b = new Map(orders.value.map((o) => [o.orderId, o]))
  return [...new Set([...a.keys(), ...b.keys()])]
    .filter((id) => matches({ orderId: id }, orderId.value))
    .map((id) => ({ id, a: a.get(id), b: b.get(id) }))
    .filter(
      (x) => x.a?.finishDate !== x.b?.finishDate || x.a?.lateDays !== x.b?.lateDays || x.a?.dueDate !== x.b?.dueDate,
    )
})
const orderOptions = computed(() => [
  ...new Set(
    [...orders.value, ...(props.view === 'compare' ? props.base?.result?.orders || [] : [])].map((x) => x.orderId),
  ),
])
const totalHours = computed(() =>
  tasks.value.filter((x) => x.type === 'INTERNAL').reduce((s, t) => s + (t.hours || 0), 0),
)
const resourceName = (t) =>
  [...(input.value?.machines || []), ...(input.value?.suppliers || [])].find((m) => m.id === t.resourceId)?.name ||
  t.resourceId
function cellLabel(cell) {
  const units = cell.reduce((n, t) => n + t.quantity, 0)
  return units === 0 && cell.some((t) => t.hours > 0) ? '在制' : num(units)
}
function ganttTitle(cell) {
  return cell
    .map(
      (t) =>
        t.date +
        ' 至 ' +
        (t.endDate || t.date) +
        ' · ' +
        t.stepName +
        ' · ' +
        t.resourceId +
        ' · ' +
        num(t.quantity) +
        ' 件' +
        (t.type === 'INTERNAL' ? ' / ' + num(t.hours) + ' h' : ''),
    )
    .join('\n')
}
</script>
<template>
  <div v-if="!plan" class="panel solo-empty">
    <h2>还没有排程结果</h2>
    <p>可以从工单池开始整批试算。</p>
    <button class="btn primary" @click="emit('run')">前往工单池</button>
  </div>
  <template v-else>
    <div class="result-meta">
      <span class="version-symbol">V{{ plan.id }}</span
      ><strong>{{ planState(plan.status) }}</strong
      ><span>起排日 {{ input.startDate }}</span
      ><span>工单 {{ orders.length }} 笔</span>
    </div>
    <p class="alert error" v-if="plan.result?.issues?.length">{{ plan.result.issues.join('；') }}</p>
    <template v-if="view === 'summary'">
      <div class="metrics">
        <div>
          <small>已排工单</small><strong>{{ orders.length }}<em>笔</em></strong>
        </div>
        <div>
          <small>厂内占用工时</small><strong>{{ num(totalHours) }}<em>h</em></strong>
        </div>
        <div>
          <small>预计延期</small><strong>{{ orders.filter((o) => o.lateDays > 0).length }}<em>笔</em></strong>
        </div>
      </div>
      <section class="panel">
        <div class="panel-head">
          <div>
            <h2>工单交付预测</h2>
            <p>完工日取最后一道工序的结束日期。</p>
          </div>
        </div>
        <div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>工单</th>
                <th>产品</th>
                <th>本次排产量</th>
                <th>工时</th>
                <th>交期</th>
                <th>预计完工</th>
                <th>交付状态</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="o in orders" :key="o.orderId">
                <td class="mono">{{ o.orderId }}</td>
                <td>{{ o.productId }}</td>
                <td>{{ num(o.quantity) }}</td>
                <td>{{ num(o.totalHours) }} h</td>
                <td>{{ o.dueDate }}</td>
                <td>{{ o.finishDate || '—' }}</td>
                <td>
                  <span class="pill" :class="{ warm: o.lateDays > 0 }">{{
                    o.lateDays > 0 ? '延期 ' + o.lateDays + ' 天' : '按期'
                  }}</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>
    <OrderBreakdown v-if="view === 'summary'" :plan="plan" />
    <template v-if="view === 'daily'">
      <div class="filters">
        <label class="inline">计划日期<input aria-label="计划日期" type="date" v-model="day" /></label
        ><select aria-label="设备" v-model="machine">
          <option value="">全部资源</option>
          <option v-for="m in [...input.machines, ...input.suppliers]" :key="m.id" :value="m.id">
            {{ m.name }} · {{ m.id }}
          </option></select
        ><select v-model="orderId" aria-label="工单">
          <option value="">全部工单</option>
          <option v-for="id in orderOptions" :key="id">{{ id }}</option>
        </select>
      </div>
      <section class="panel">
        <div class="panel-head">
          <h2>设备负荷</h2>
          <small>含全部工单</small>
        </div>
        <div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>设备</th>
                <th>可用工时</th>
                <th>占用工时</th>
                <th>剩余工时</th>
                <th>负荷率</th>
                <th>已排件数</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="x in totals" :key="x.m.id">
                <td>
                  {{ x.m.name }} <small>{{ x.m.id }}</small>
                </td>
                <td>{{ num(x.available) }} h</td>
                <td>{{ num(x.used) }} h</td>
                <td>{{ num(Math.max(0, x.available - x.used)) }} h</td>
                <td>
                  <span class="load-track"><i :style="{ width: Math.min(100, x.percent) + '%' }" /></span
                  >{{ x.available ? x.percent + '%' : '休息 / 无可用产能' }}
                </td>
                <td>{{ num(x.qty) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p class="empty" v-if="!totals.length">当前所选资源为外协供应商</p>
      </section>
      <section class="panel">
        <div class="panel-head"><h2>当日任务</h2></div>
        <div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>工单</th>
                <th>工序</th>
                <th>执行资源</th>
                <th>数量</th>
                <th>厂内工时</th>
                <th>执行期间</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(t, i) in dayTasks" :key="i">
                <td class="mono">{{ t.orderId }}</td>
                <td>{{ t.stepId }} · {{ t.stepName }}</td>
                <td>{{ resourceName(t) }}</td>
                <td>{{ num(t.quantity) }}</td>
                <td>{{ t.type === 'INTERNAL' ? num(t.hours) + ' h' : '外协' }}</td>
                <td>{{ t.date }}{{ t.endDate && t.endDate !== t.date ? ' → ' + t.endDate : '' }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p class="empty" v-if="!dayTasks.length">当日没有符合筛选条件的任务</p>
      </section>
    </template>
    <section v-if="view === 'gantt'" class="panel">
      <div class="panel-head">
        <div>
          <h2>订单甘特图</h2>
          <p>按工单、工序和执行资源逐行展示，单元格内为件数。</p>
        </div>
        <div class="legend"><i />厂内 <i class="external" />外协</div>
      </div>
      <div class="filter-strip">
        <div class="actions">
          <select v-model="orderId" aria-label="筛选工单">
            <option value="">全部工单</option>
            <option v-for="id in orderOptions" :key="id">{{ id }}</option></select
          ><button class="btn" aria-label="前两周" @click="shift(-14)">‹</button
          ><input
            type="date"
            aria-label="时间轴起始日"
            :value="pageStart"
            @change="pageStart = $event.target.value || dateRange[0]"
          /><button class="btn" aria-label="后两周" @click="shift(14)">›</button>
        </div>
      </div>
      <div class="table-scroll">
        <table class="gantt">
          <thead>
            <tr>
              <th>工单 / 工序 / 资源</th>
              <th v-for="d in days" :key="d" :class="{ rest: !workday(d, input.calendar) }">
                {{ d.slice(5) }}<small>周{{ '日一二三四五六'[new Date(d + 'T00:00:00Z').getUTCDay()] }}</small>
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in gantt" :key="[r.orderId, r.stepId, r.resourceId].join('|')">
              <td>
                <strong>{{ r.orderId }}</strong
                ><small>{{ r.stepId }} {{ r.stepName }} · {{ r.resourceId }}</small
                ><small v-if="r.order">交期 {{ r.order.dueDate }} · 完工 {{ r.order.finishDate || '—' }}</small
                ><small v-if="r.order" :class="{ invalid: r.order.lateDays > 0 }">{{
                  r.order.lateDays > 0 ? '延期 ' + r.order.lateDays + ' 天' : '按期'
                }}</small>
              </td>
              <td v-for="(cell, i) in r.byDay" :key="days[i]" :class="{ rest: !workday(days[i], input.calendar) }">
                <span
                  v-if="cell.length"
                  :title="ganttTitle(cell)"
                  class="gantt-bar"
                  :class="{ external: r.type === 'OUTSOURCE' }"
                  >{{ cellLabel(cell) }}</span
                >
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <p class="empty" v-if="!gantt.length">没有匹配的排程任务</p>
    </section>
    <template v-if="view === 'compare'">
      <div v-if="!base" class="panel solo-empty">
        <h2>当前版本没有已发布的基线</h2>
        <p>采用首个方案后，后续试算将与其基线版本进行比较。</p>
      </div>
      <template v-else
        ><div class="filters">
          <strong>基线 V{{ base.id }} → 当前 V{{ plan.id }}</strong
          ><select v-model="orderId" aria-label="筛选变更工单">
            <option value="">全部工单</option>
            <option v-for="id in orderOptions" :key="id">{{ id }}</option>
          </select>
        </div>
        <section class="panel">
          <div class="panel-head">
            <h2>交付变化</h2>
            <small>{{ deliveries.length }} 笔</small>
          </div>
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>工单</th>
                  <th>原交期 → 新交期</th>
                  <th>原完工日 → 新完工日</th>
                  <th>延期天数变化</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="d in deliveries" :key="d.id">
                  <td>{{ d.id }}</td>
                  <td>{{ d.a?.dueDate || '—' }} → {{ d.b?.dueDate || '—' }}</td>
                  <td>{{ d.a?.finishDate || '—' }} → {{ d.b?.finishDate || '—' }}</td>
                  <td>{{ d.a?.lateDays ?? '—' }} → {{ d.b?.lateDays ?? '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <p class="empty" v-if="!deliveries.length">工单交付没有变化</p>
        </section>
        <section class="panel">
          <div class="panel-head">
            <h2>资源日任务变化</h2>
            <small>{{ changes.length }} 项</small>
          </div>
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>变化</th>
                  <th>工单 / 工序</th>
                  <th>资源</th>
                  <th>执行期间</th>
                  <th>件数变化</th>
                  <th>工时变化</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(x, i) in changes" :key="i">
                  <td>
                    <span class="pill">{{ !x.a ? '新增' : !x.b ? '移除' : '调整' }}</span>
                  </td>
                  <td>{{ x.t.orderId }} / {{ x.t.stepId }}</td>
                  <td>{{ x.t.resourceId }}</td>
                  <td>{{ x.t.date }}{{ x.t.endDate && x.t.endDate !== x.t.date ? ' → ' + x.t.endDate : '' }}</td>
                  <td>{{ num(x.a?.quantity) }} → {{ num(x.b?.quantity) }}</td>
                  <td>{{ num(x.a?.hours) }} → {{ num(x.b?.hours) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <p class="empty" v-if="!changes.length">资源和日期分配没有变化</p>
        </section></template
      >
    </template>
  </template>
</template>
