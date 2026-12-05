<script setup>
import { computed, ref } from 'vue'
import { copy, dayNumber, isoDay } from './shared'
import RouteEditor from './RouteEditor.vue'
const props = defineProps({ type: String, initial: Object, input: Object, existing: Boolean, parentError: String })
const emit = defineEmits(['close', 'save'])
const draft = ref(copy(props.initial))
const error = ref('')
const titles = {
  orders: '工单',
  products: '产品与工艺',
  machines: '设备',
  suppliers: '外协供应商',
  losses: '设备损失工时',
  feedback: '累计完成反馈',
}
const product = computed(() => props.input.products.find((p) => p.id === draft.value.productId))
const order = computed(() => props.input.orders.find((o) => o.id === draft.value.orderId))
const steps = computed(
  () => order.value?.steps ?? props.input.products.find((p) => p.id === order.value?.productId)?.steps ?? [],
)
function routeProblem(route) {
  const sum = (rows) => rows.reduce((n, r) => n + Number(r.share), 0)
  if (!route.length) return '请至少添加一道工序。'
  if (new Set(route.map((s) => s.id)).size !== route.length) return '工序编号重复。'
  if (Math.abs(sum(route) - 100) > 1e-6) return '工序工时占比合计为 ' + sum(route) + '%，应为 100%。'
  for (const s of route) {
    if (!s.resources.length || Math.abs(sum(s.resources) - 100) > 1e-6)
      return s.id + ' 资源配比合计为 ' + sum(s.resources) + '%，应为 100%。'
    if (new Set(s.resources.map((r) => r.id)).size !== s.resources.length) return s.id + ' 中的执行资源重复。'
    const options = s.type === 'OUTSOURCE' ? props.input.suppliers : props.input.machines
    if (
      s.resources.some(
        (r) => r.share > 0 && !options.some((x) => x.id === r.id && x.active && x.capability === s.capability),
      )
    )
      return s.id + ' 含停用或能力不匹配的执行资源。'
  }
  return ''
}
function resetRoute() {
  delete draft.value.steps
  draft.value.agreedDays = {}
}
function save() {
  const d = copy(draft.value)
  error.value = ''
  if (d.id && !props.existing && props.input[props.type].some((x) => x.id === d.id)) error.value = '编号已存在。'
  if (Array.isArray(d.steps)) error.value ||= routeProblem(d.steps)
  if (d.planQuantity === '' || d.planQuantity == null) delete d.planQuantity
  if (!d.startDate) delete d.startDate
  if (!d.asOfDate) delete d.asOfDate
  if (d.planQuantity > d.quantity) error.value = '本次排产量超过工单总数量。'
  if (d.bands)
    d.bands = d.bands.map((b) => ({
      ...b,
      maxQty: b.maxQty === '' ? null : b.maxQty,
      days: b.days === '' ? null : b.days,
    }))
  if (d.agreedDays)
    d.agreedDays = Object.fromEntries(Object.entries(d.agreedDays).filter(([, v]) => v !== '' && v != null))
  if (!error.value) emit('save', d)
}
</script>
<template>
  <div class="overlay" @click.self="emit('close')" @keydown.esc="emit('close')">
    <form class="dialog" @submit.prevent="save" role="dialog" aria-modal="true" :aria-label="titles[type]">
      <header>
        <h2>{{ existing ? '编辑' : '新增' }}{{ titles[type] }}</h2>
        <button type="button" class="icon" aria-label="关闭" @click="emit('close')">×</button>
      </header>
      <div class="dialog-body">
        <div class="form-grid">
          <label v-if="['orders', 'products', 'suppliers', 'machines'].includes(type)"
            >编号<input autofocus required v-model.trim="draft.id" :readonly="existing"
          /></label>
          <label v-if="['machines', 'suppliers', 'products'].includes(type)"
            >名称<input required v-model.trim="draft.name"
          /></label>
          <template v-if="type === 'machines' || type === 'suppliers'">
            <label v-if="type === 'machines'"
              >设备类型<input v-model.trim="draft.type" placeholder="如数控车床"
            /></label>
            <label>加工能力<input required v-model.trim="draft.capability" /></label>
            <label
              >状态<select v-model="draft.active">
                <option :value="true">启用</option>
                <option :value="false">停用</option>
              </select></label
            >
            <label v-if="type === 'machines'"
              >日工作时长（h）<input
                required
                type="number"
                min="0.01"
                max="24"
                step="any"
                v-model.number="draft.dailyHours"
            /></label>
          </template>
          <template v-if="type === 'orders'">
            <label
              >产品<select
                required
                v-model="draft.productId"
                @change="resetRoute"
              >
                <option disabled value="">选择产品</option>
                <option v-for="p in input.products" :value="p.id" :key="p.id">{{ p.name }} · {{ p.id }}</option>
              </select></label
            >
            <label
              >工单数量（件）<input required type="number" min="1" step="1" v-model.number="draft.quantity"
            /></label>
            <label
              >整单预计总工时（h）<input
                required
                type="number"
                min="0.000001"
                step="any"
                v-model.number="draft.totalHours"
            /></label>
            <label>交期<input required type="date" v-model="draft.dueDate" /></label>
            <label
              >优先级<select v-model="draft.priority">
                <option value="P1">P1 · 高</option>
                <option value="P2">P2 · 中</option>
                <option value="P3">P3 · 低</option>
              </select></label
            >
            <label
              >本次排产量<input
                type="number"
                min="1"
                :max="draft.quantity"
                placeholder="全部"
                v-model.number="draft.planQuantity"
            /></label>
            <label>指定开工日<input type="date" v-model="draft.startDate" /></label>
            <label v-for="s in (draft.steps || product?.steps || []).filter((x) => x.type === 'OUTSOURCE')" :key="s.id"
              >{{ s.id }} 协商周期（工作日）<input
                min="1"
                step="1"
                type="number"
                :value="draft.agreedDays?.[s.id]"
                @input="
                  (draft.agreedDays ??= {})[s.id] = $event.target.value === '' ? null : Number($event.target.value)
                "
            /></label>
          </template>
          <template v-if="type === 'losses'">
            <label
              >设备<select required v-model="draft.machineId">
                <option disabled value="">选择设备</option>
                <option v-for="m in input.machines" :key="m.id" :value="m.id">{{ m.name }} · {{ m.id }}</option>
              </select></label
            >
            <label>日期<input required type="date" v-model="draft.date" /></label>
            <label
              >损失工时（h）<input required min="0.001" max="24" step="any" type="number" v-model.number="draft.hours"
            /></label>
            <label>故障原因<input v-model.trim="draft.reason" placeholder="如主轴检修" /></label>
          </template>
          <template v-if="type === 'feedback'">
            <label
              >工单<select required v-model="draft.orderId" @change="draft.stepId = ''">
                <option disabled value="">选择工单</option>
                <option v-for="o in input.orders" :key="o.id" :value="o.id">{{ o.id }}</option>
              </select></label
            >
            <label
              >工序<select required v-model="draft.stepId">
                <option disabled value="">选择工序</option>
                <option v-for="s in steps" :key="s.id" :value="s.id">{{ s.id }} · {{ s.name }}</option>
              </select></label
            >
            <label
              >截至起排日前累计完成（件）<input
                required
                type="number"
                min="0"
                step="1"
                :max="order?.quantity"
                v-model.number="draft.quantity"
            /></label>
            <label
              >实绩日期<input
                type="date"
                :max="input.startDate ? isoDay(dayNumber(input.startDate) - 1) : undefined"
                v-model="draft.asOfDate"
            /></label>
          </template>
        </div>
        <template v-if="type === 'suppliers'">
          <h3>数量区间与交付周期</h3>
          <div v-for="(b, i) in draft.bands" :key="i" class="tier">
            <label>最少件数<input required type="number" min="1" v-model.number="b.minQty" /></label
            ><label
              >最多件数<input type="number" :min="b.minQty" placeholder="无上限" v-model.number="b.maxQty" /></label
            ><label>工作日<input type="number" min="1" placeholder="另议" v-model.number="b.days" /></label
            ><button type="button" class="text danger" @click="draft.bands.splice(i, 1)">移除</button>
          </div>
          <button
            type="button"
            class="text"
            @click="draft.bands.push({ minQty: (draft.bands.at(-1)?.maxQty || 0) + 1, maxQty: null, days: 1 })"
          >
            ＋ 添加数量档
          </button>
        </template>
        <template v-if="type === 'orders' && product">
          <div class="section-line">
            <h3>本单工艺调整</h3>
            <button
              type="button"
              class="text"
              @click="draft.steps ? delete draft.steps : (draft.steps = copy(product.steps))"
            >
              {{ draft.steps ? '恢复产品默认' : '调整本单路线' }}
            </button>
          </div>
          <p v-if="!draft.steps" class="muted">
            {{ product.steps.map((s) => s.id + ' ' + s.name + ' ' + s.share + '%').join('　→　') }}
          </p>
        </template>
        <RouteEditor v-if="Array.isArray(draft.steps)" :steps="draft.steps" :input="input" />
        <p class="alert error" v-if="error || parentError">{{ error || parentError }}</p>
      </div>
      <footer>
        <button type="button" class="btn" @click="emit('close')">取消</button
        ><button class="btn primary">应用修改</button>
      </footer>
    </form>
  </div>
</template>
