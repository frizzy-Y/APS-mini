<script setup>
const props = defineProps({ steps: Array, input: Object })
const resources = (s) =>
  (s.type === 'OUTSOURCE' ? props.input.suppliers : props.input.machines).filter(
    (resource) => resource.active && (!s.capability || resource.capability === s.capability),
  )
const sum = (rows) => rows.reduce((n, r) => n + Number(r.share || 0), 0)
function addStep() {
  let seq = 10
  while (props.steps.some((s) => s.id === 'OP' + seq)) seq += 10
  props.steps.push({
    id: 'OP' + seq,
    name: '',
    type: 'INTERNAL',
    capability: '',
    share: Math.max(0, 100 - sum(props.steps)),
    resources: [],
  })
}
function move(index) {
  props.steps.splice(index - 1, 0, props.steps.splice(index, 1)[0])
}
</script>
<template>
  <div class="section-line">
    <h3>工艺路线</h3>
    <span :class="{ invalid: sum(steps) !== 100 }">工时占比合计 {{ sum(steps) }}%</span>
  </div>
  <section v-for="(s, i) in steps" :key="i" class="route-card">
    <div class="section-line">
      <b>工序 {{ i + 1 }}</b
      ><span
        ><button v-if="i" type="button" class="text" @click="move(i)">上移</button
        ><button type="button" class="text danger" @click="steps.splice(i, 1)">移除</button></span
      >
    </div>
    <div class="form-grid">
      <label>工序编号<input required v-model.trim="s.id" /></label>
      <label>工序名称<input required v-model.trim="s.name" /></label>
      <label
        >加工类型<select v-model="s.type" @change="s.resources = []">
          <option value="INTERNAL">厂内</option>
          <option value="OUTSOURCE">外协</option>
        </select></label
      >
      <label>工艺能力<input required v-model.trim="s.capability" list="capabilities" /></label>
      <label>工时占比（%）<input required type="number" min="0" max="100" step="any" v-model.number="s.share" /></label>
    </div>
    <div class="section-line sub">
      <b>执行资源</b><span :class="{ invalid: sum(s.resources) !== 100 }">件数配比合计 {{ sum(s.resources) }}%</span>
    </div>
    <div class="resource-line" v-for="(r, j) in s.resources" :key="j">
      <select required v-model="r.id" aria-label="执行资源">
        <option disabled value="">选择资源</option>
        <option v-if="r.id && !resources(s).some((x) => x.id === r.id)" :value="r.id" disabled>
          {{ r.id }}（不符合当前条件）
        </option>
        <option v-for="x in resources(s)" :key="x.id" :value="x.id">{{ x.name }} · {{ x.id }}</option>
      </select>
      <label class="inline"
        ><input required type="number" min="0" max="100" step="any" v-model.number="r.share" aria-label="资源占比" />%
      </label>
      <button type="button" class="text danger" @click="s.resources.splice(j, 1)">移除</button>
    </div>
    <button
      type="button"
      class="text"
      @click="s.resources.push({ id: '', share: Math.max(0, 100 - sum(s.resources)) })"
    >
      ＋ 添加资源
    </button>
  </section>
  <button type="button" class="btn" @click="addStep">＋ 添加工序</button>
  <datalist id="capabilities">
    <option
      v-for="c in [...new Set([...input.machines, ...input.suppliers].map((x) => x.capability))]"
      :key="c"
      :value="c"
    />
  </datalist>
</template>
