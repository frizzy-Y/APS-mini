<script setup>
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import { api, num, planState } from './shared'
import InputTable from './InputTable.vue'
import PlanViews from './PlanViews.vue'
const groups = [
  {
    label: '生产计划',
    items: [
      ['orders', '工单排程', '▤'],
      ['results', '排程看板', '▥'],
      ['versions', '方案版本', '▧'],
      ['events', '异常与反馈', '◷'],
    ],
  },
  {
    label: '基础资料',
    items: [
      ['machines', '设备台账', '▦'],
      ['products', '产品工艺', '≋'],
      ['suppliers', '外协供应商', '◇'],
      ['calendar', '工厂日历', '▦'],
    ],
  },
  { label: '系统', items: [['agent', '智能体集成', '✧']] },
]
groups[1].items.push(['rules', '排程规则', '≡'])
const titles = Object.fromEntries(groups.flatMap((g) => g.items.map(([k, title]) => [k, title])))
const subtitles = {
  orders: '管理待排工单，设置起排日期并试算车间产能。',
  results: '查看工单的预计交付、资源负荷和工序安排。',
  versions: '回溯试算记录，对照基线方案后采用新计划。',
  events: '记录产能变化与实际进度，为下一次试算提供依据。',
  machines: '维护参与厂内加工的设备和可用工时。',
  products: '维护产品的工序顺序、标准工时比例与执行资源。',
  suppliers: '维护外协工艺能力和分档交付周期。',
  calendar: '设置全厂加工与外协周期使用的工作日。',
  agent: '查看预留的模型服务与认证方式。',
}
const viewOptions = [
  ['summary', '交付预测'],
  ['daily', '设备日计划'],
  ['gantt', '订单甘特图'],
  ['compare', '版本对比'],
]
subtitles.rules = '设置试算搜索周期，并维护各产品的工时占比和资源配比。'
const section = ref('orders'),
  view = ref('summary'),
  eventTab = ref('losses'),
  mobileNav = ref(false)
function readHash() {
  const [page, tab] = location.hash.slice(1).split('/')
  section.value = Object.hasOwn(titles, page) ? page : 'orders'
  view.value = viewOptions.some((x) => x[0] === tab) ? tab : 'summary'
  eventTab.value = tab === 'feedback' ? 'feedback' : 'losses'
  mobileNav.value = false
}
function go(page, tab) {
  location.hash = page + (tab ? '/' + tab : '')
  readHash()
}
const input = ref(null),
  saved = ref(''),
  revision = ref(0),
  published = ref(null),
  plans = ref([]),
  plan = ref(null),
  base = ref(null),
  providers = ref([])
const locked = ref([])
const busy = ref(''),
  error = ref(''),
  notice = ref(''),
  confirmPublish = ref(false),
  confirmRefresh = ref(false)
let runSignature = ''
const dirty = computed(() => input.value != null && JSON.stringify(input.value) !== saved.value)
const selected = computed(() => plan.value?.id ?? '')
const publishable = computed(
  () =>
    plan.value?.status === 'DRAFT' &&
    plan.value.revision === revision.value &&
    (!dirty.value || runSignature === JSON.stringify(input.value)),
)
const resources = computed(() => input.value?.machines.filter((m) => m.active) || [])
const participating = computed(() => input.value.orders.filter((o) => o.included !== false))
const poolUnits = computed(() => participating.value.reduce((n, o) => n + Number(o.planQuantity ?? o.quantity), 0))
const poolHours = computed(() =>
  participating.value.reduce((n, o) => n + (Number(o.totalHours) * (o.planQuantity ?? o.quantity)) / o.quantity, 0),
)
async function work(label, fn) {
  if (busy.value) return
  busy.value = label
  error.value = ''
  notice.value = ''
  try {
    await fn()
  } catch (e) {
    error.value = e.message || '操作失败，请重试。'
  } finally {
    busy.value = ''
  }
}
function applyWorkspace(ws) {
  input.value = ws.input
  saved.value = JSON.stringify(ws.input)
  revision.value = ws.revision
  published.value = ws.publishedId
}
async function choose(p, signature = '') {
  const baseline = p?.baseId ? await api('/plans/' + p.baseId) : null
  plan.value = p
  base.value = baseline
  runSignature = signature
}
async function load() {
  confirmRefresh.value = false
  await work('加载工作区', async () => {
    const [ws, all, adapters] = await Promise.all([api('/workspace'), api('/plans'), api('/agent/providers')])
    const recent = all.find((p) => p.id === selected.value) || all.find((p) => p.id === ws.publishedId) || all[0]
    await choose(recent ? await api('/plans/' + recent.id) : null)
    const active =
      ws.publishedId === plan.value?.id
        ? plan.value
        : ws.publishedId === base.value?.id
          ? base.value
          : ws.publishedId
            ? await api('/plans/' + ws.publishedId)
            : null
    locked.value = (active?.result?.orders || []).map((o) => o.orderId)
    applyWorkspace(ws)
    plans.value = all
    providers.value = adapters
  })
}
function refresh() {
  if (dirty.value) confirmRefresh.value = true
  else load()
}
function selectPlan(id, page, tab) {
  return work('读取方案', async () => {
    if (Number(id) !== plan.value?.id) await choose(await api('/plans/' + id))
    if (page) go(page, tab)
  })
}
function save() {
  return work('保存输入', async () => {
    applyWorkspace(await api('/workspace', 'PUT', { revision: revision.value, input: input.value }))
    notice.value = '排程输入已保存。'
  })
}
function solve() {
  return work('整批试算', async () => {
    const fingerprint = JSON.stringify(input.value)
    const candidate = await api('/plans', 'POST', { revision: revision.value, input: input.value })
    await choose(candidate, fingerprint)
    plans.value = await api('/plans')
    go('results', 'summary')
    notice.value = '试算已完成，候选方案 V' + candidate.id + ' 可供审核。'
  })
}
function publish() {
  confirmPublish.value = false
  return work('发布方案', async () => {
    const candidate = await api('/plans/' + plan.value.id + '/publish', 'POST')
    await choose(candidate)
    locked.value = candidate.result.orders.map((o) => o.orderId)
    const [ws, all] = await Promise.all([api('/workspace'), api('/plans')])
    applyWorkspace(ws)
    plans.value = all
    notice.value = 'V' + candidate.id + ' 已发布为当前执行计划。'
  })
}
const timeLabel = (s) =>
  s
    ? new Date(s).toLocaleString('zh-CN', {
        hour12: false,
        year: 'numeric',
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
      })
    : '—'
function dismissConfirmation() {
  confirmPublish.value = false
  confirmRefresh.value = false
}
function guardLeave(e) {
  if (dirty.value) {
    e.preventDefault()
    e.returnValue = ''
  }
}
onMounted(() => {
  readHash()
  window.addEventListener('hashchange', readHash)
  window.addEventListener('beforeunload', guardLeave)
  load()
})
onBeforeUnmount(() => {
  window.removeEventListener('hashchange', readHash)
  window.removeEventListener('beforeunload', guardLeave)
})
</script>
<template>
  <div class="shell">
    <aside class="rail" :class="{ open: mobileNav }">
      <div class="brand">
        <span class="brand-mark"><i /><i /><i /></span>
        <div><b>工序台</b><small>APS WORKSPACE</small></div>
      </div>
      <nav aria-label="主导航">
        <div v-for="g in groups" :key="g.label" class="nav-group">
          <div class="nav-label">{{ g.label }}</div>
          <a
            v-for="[id, label, icon] in g.items"
            :key="id"
            :href="'#' + id"
            :class="{ active: section === id }"
            :aria-current="section === id ? 'page' : undefined"
            @click="mobileNav = false"
            ><span class="nav-icon" aria-hidden="true">{{ icon }}</span
            >{{ label }}</a
          >
        </div>
      </nav>
      <div class="rail-foot"><i /> 车间排程工作区</div>
    </aside>
    <button v-if="mobileNav" class="nav-shade" aria-label="关闭导航" @click="mobileNav = false" />
    <main>
      <div class="top">
        <div class="crumb">
          <button class="icon menu" aria-label="打开导航" @click="mobileNav = true">☰</button><span>车间工作区</span
          ><i>/</i><b>{{ titles[section] }}</b>
        </div>
        <div class="online">
          <i :class="{ off: !input }" /> {{ input ? '服务已连接' : busy ? '正在连接' : '等待连接' }}
        </div>
      </div>
      <div class="content">
        <div class="page-heading">
          <div>
            <h1>{{ titles[section] }}</h1>
            <p>{{ subtitles[section] }}</p>
          </div>
          <button class="btn refresh" @click="refresh" :disabled="!!busy">↻　刷新</button>
        </div>
        <p v-if="error" class="alert error" role="alert">{{ error }}</p>
        <p v-if="notice" class="alert ok" role="status">{{ notice }}</p>
        <p v-if="busy" aria-live="polite" class="alert working">{{ busy }}中…</p>
        <div v-if="!input && !busy" class="panel solo-empty">
          <h2>暂时无法读取工作区</h2>
          <button class="btn primary" @click="load">重新连接</button>
        </div>
        <div v-if="input" class="workspace-data" :inert="!!busy">
          <template v-if="section === 'orders'">
            <div class="metrics">
              <div>
                <small>参与试算工单</small
                ><strong
                  >{{ participating.length }}<em>/ {{ input.orders.length }} 笔</em></strong
                >
              </div>
              <div>
                <small>本次排产量</small><strong>{{ num(poolUnits) }}<em>件</em></strong>
              </div>
              <div>
                <small>预计投入工时</small><strong>{{ num(poolHours) }}<em>h</em></strong>
              </div>
              <div>
                <small>已启用设备</small><strong>{{ resources.length }}<em>台</em></strong>
              </div>
            </div>
            <div class="run-strip">
              <div>
                <h2>排程试算</h2>
                <small>{{ published ? '当前执行方案 V' + published : '尚未发布执行方案' }}</small>
              </div>
              <div class="actions">
                <label class="inline">起排日期<input required type="date" v-model="input.startDate" /></label
                ><button
                  class="btn primary"
                  :disabled="!input.startDate || !participating.length || !!busy"
                  @click="solve"
                >
                  ▷　整批试算
                </button>
              </div>
            </div>
          </template>
          <template v-if="section === 'events'"
            ><div class="tabs">
              <button :class="{ active: eventTab === 'losses' }" @click="go('events', 'losses')">设备故障</button
              ><button :class="{ active: eventTab === 'feedback' }" @click="go('events', 'feedback')">完成反馈</button>
            </div>
            <div class="run-strip">
              <div>
                <h2>异常重排</h2>
                <small>以起排日期为切点，重算已勾选及锁定工单。</small>
              </div>
              <div class="actions">
                <label class="inline">起排日期<input type="date" v-model="input.startDate" /></label
                ><button class="btn primary" :disabled="!input.startDate || !participating.length" @click="solve">
                  ▷　重新试算
                </button>
              </div>
            </div></template
          >
          <div v-if="section === 'rules'" class="run-strip">
            <div>
              <h2>试算搜索周期</h2>
              <small>从起排日期起，最多向后搜索的自然日数。</small>
            </div>
            <label class="inline"
              >搜索天数<input
                type="number"
                min="1"
                placeholder="默认 366"
                :value="input.horizonDays"
                @input="input.horizonDays = $event.target.value === '' ? null : Number($event.target.value)"
            /></label>
          </div>
          <template
            v-if="['orders', 'machines', 'products', 'suppliers', 'calendar', 'events', 'rules'].includes(section)"
          >
            <InputTable
              :type="section === 'events' ? eventTab : section === 'rules' ? 'products' : section"
              :input="input"
              :locked="locked"
              @error="error = $event"
            />
            <div class="save-bar">
              <small
                ><i :class="{ dirty }" />{{ dirty ? '工作区有未保存的输入' : '工作区输入已保存' }} · 修订
                {{ revision }}</small
              ><button class="btn" :disabled="!dirty || !!busy" @click="save">保存输入</button>
            </div></template
          >
          <template v-if="section === 'results'"
            ><div v-if="plans.length" class="result-tools">
              <label class="inline"
                >查看版本<select :value="selected" @change="selectPlan($event.target.value)">
                  <option v-for="p in plans" :key="p.id" :value="p.id">V{{ p.id }} · {{ planState(p.status) }}</option>
                </select></label
              ><button
                v-if="plan?.status === 'DRAFT'"
                class="btn primary"
                :disabled="!publishable"
                @click="confirmPublish = true"
              >
                采用并发布
              </button>
            </div>
            <p class="alert" v-if="plan?.status === 'DRAFT' && !publishable">
              此候选方案与当前工作区修订或本地编辑不一致，请重新试算。
            </p>
            <div v-if="plan" class="tabs">
              <button
                v-for="[id, label] in viewOptions"
                :key="id"
                :class="{ active: view === id }"
                @click="go('results', id)"
              >
                {{ label }}
              </button>
            </div>
            <PlanViews :plan="plan" :base="base" :view="view" @run="go('orders')"
          /></template>
          <section v-if="section === 'versions'" class="panel">
            <div class="panel-head">
              <div>
                <h2>排程版本记录</h2>
                <p>当前执行方案 {{ published ? 'V' + published : '尚未发布' }}。</p>
              </div>
            </div>
            <div class="table-scroll">
              <table>
                <thead>
                  <tr>
                    <th>方案</th>
                    <th>创建时间</th>
                    <th>基线</th>
                    <th>工作区修订</th>
                    <th>状态</th>
                    <th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="p in plans" :key="p.id">
                    <td class="mono">V{{ p.id }}</td>
                    <td>{{ timeLabel(p.createdAt) }}</td>
                    <td>{{ p.baseId ? 'V' + p.baseId : '—' }}</td>
                    <td>{{ p.revision }}</td>
                    <td>
                      <span class="pill" :class="{ neutral: p.status !== 'PUBLISHED' }">{{ planState(p.status) }}</span>
                    </td>
                    <td>
                      <button class="text" @click="selectPlan(p.id, 'results', 'summary')">查看</button
                      ><button v-if="p.baseId" class="text" @click="selectPlan(p.id, 'results', 'compare')">
                        对比
                      </button>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <p v-if="!plans.length" class="empty">试算后可在此查看版本记录</p>
          </section>
          <section v-if="section === 'agent'" class="panel">
            <div class="panel-head">
              <div>
                <h2>模型服务</h2>
                <p>本期预留模型适配接口，排程由 OR-Tools 本地求解。</p>
              </div>
            </div>
            <div class="table-scroll">
              <table>
                <thead>
                  <tr>
                    <th>服务商</th>
                    <th>标识</th>
                    <th>认证方式</th>
                    <th>集成状态</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="p in providers" :key="p.id">
                    <td>{{ p.name }}</td>
                    <td class="mono">{{ p.id }}</td>
                    <td>{{ p.authType === 'API_KEY' ? 'API Key' : p.authType }}</td>
                    <td>
                      <span class="pill neutral">{{ p.status === 'RESERVED' ? '预留' : p.status }}</span>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </section>
        </div>
      </div>
    </main>
  </div>
  <div v-if="confirmPublish || confirmRefresh" class="overlay">
    <section class="dialog small" role="dialog" aria-modal="true">
      <header>
        <h2>{{ confirmPublish ? '发布方案 V' + plan.id : '重新加载工作区' }}</h2>
      </header>
      <div class="dialog-body">
        {{
          confirmPublish ? '本方案的输入快照将替换工作区输入，成为当前执行计划。' : '重新加载将放弃本地尚未保存的编辑。'
        }}
      </div>
      <footer>
        <button
          class="btn"
          @click="dismissConfirmation"
        >
          取消</button
        ><button class="btn primary" @click="confirmPublish ? publish() : load()">
          {{ confirmPublish ? '确认发布' : '重新加载' }}
        </button>
      </footer>
    </section>
  </div>
</template>
