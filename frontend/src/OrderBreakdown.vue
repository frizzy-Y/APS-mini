<script setup>
import { computed, ref } from 'vue'
import { num } from './shared'
const props = defineProps({ plan: Object })
const selected = ref('')
const orders = computed(() => props.plan.result.orders)
const order = computed(() => orders.value.find((o) => o.orderId === selected.value) || orders.value[0])
const rows = computed(() => props.plan.result.tasks.filter((t) => t.orderId === order.value?.orderId))
const source = computed(() => props.plan.input.orders.find((o) => o.id === order.value?.orderId))
</script>
<template>
  <section v-if="order" class="panel">
    <div class="panel-head">
      <div>
        <h2>工单拆分明细</h2>
        <p>各工序按本次排产量分别安排。</p>
      </div>
      <select :value="order.orderId" aria-label="选择拆分工单" @change="selected = $event.target.value">
        <option v-for="o in orders" :key="o.orderId">{{ o.orderId }}</option>
      </select>
    </div>
    <div v-if="source" class="filter-strip">
      <small
        >工单总量 {{ num(source.quantity) }} 件　·　本次 {{ num(source.planQuantity ?? source.quantity) }} 件　·　待排
        {{ num(source.quantity - (source.planQuantity ?? source.quantity)) }} 件 /
        {{ num(source.totalHours * (1 - (source.planQuantity ?? source.quantity) / source.quantity)) }} h</small
      >
    </div>
    <div class="table-scroll">
      <table>
        <thead>
          <tr>
            <th>工序</th>
            <th>类型</th>
            <th>资源</th>
            <th>分配件数</th>
            <th>分配工时</th>
            <th>开始</th>
            <th>结束</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(r, i) in rows" :key="i">
            <td>{{ r.stepId }} · {{ r.stepName }}</td>
            <td>{{ r.type === 'OUTSOURCE' ? '外协' : '厂内' }}</td>
            <td>{{ r.resourceId }}</td>
            <td>{{ num(r.quantity) }}</td>
            <td>{{ num(r.hours) }} h</td>
            <td>{{ r.date }}</td>
            <td>{{ r.endDate || r.date }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <p class="empty" v-if="!rows.length">本单没有剩余加工任务</p>
  </section>
</template>
