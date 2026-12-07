<!--
  ~ Copyright (c) 2020-2026 dzikoysk
  ~
  ~ Licensed under the Apache License, Version 2.0 (the "License");
  ~ you may not use this file except in compliance with the License.
  ~ You may obtain a copy of the License at
  ~
  ~     http://www.apache.org/licenses/LICENSE-2.0
  ~
  ~ Unless required by applicable law or agreed to in writing, software
  ~ distributed under the License is distributed on an "AS IS" BASIS,
  ~ WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  ~ See the License for the specific language governing permissions and
  ~ limitations under the License.
  -->

<script setup>
import { ref, computed, defineAsyncComponent, onUnmounted } from "vue"
import { useSession } from "../../store/session"
import { createErrorToast } from '../../helpers/toast'

const TimeSeriesChart = defineAsyncComponent(() => import('./TimeSeriesChart.vue'))

const props = defineProps({
  instanceStatus: { type: Object, default: null },
  selectedTab: {
    type: String,
    required: true
  }
})

const { client } = useSession()
const statusSnapshots = ref()
const pools = [
  { id: 'web', label: 'Web workers', backlog: 'queued' },
  { id: 'io', label: 'Background I/O', backlog: 'queued' },
  { id: 'database', label: 'Database connections', backlog: 'waiting' }
]
const metrics = [
  { key: 'active', name: 'Active', color: '#427dc8', fill: true },
  { key: 'capacity', name: 'Capacity', color: '#8896a8', dash: [5, 4] },
  { key: 'backlog', name: 'Queued / waiting', color: '#be791e' }
]
let statusTimeout
let stopped = false
let statusFailed = false
const statusSnapshotsSeries = computed(() => {
  return [
    {
      name: 'Used memory (MB)',
      data: statusSnapshots.value.map(record => ({ x: record.at, y: record.memory }))
    },
    {
      name: 'JVM threads',
      data: statusSnapshots.value.map(record => ({ x: record.at, y: record.threads }))
    }
  ]
})

const poolHistory = computed(() => {
  const history = {}
  const snapshots = statusSnapshots.value ?? []
  for (const { id, backlog } of pools) {
    const samples = snapshots.map(record => record.resourcePools?.[id])
    if (!samples.some(Boolean)) continue

    history[id] = {
      peak: Math.max(...samples.map(sample => sample?.[backlog] ?? 0)),
      series: metrics.map(metric => {
        const key = metric.key === 'backlog' ? backlog : metric.key
        return {
          ...metric,
          name: key.charAt(0).toUpperCase() + key.slice(1),
          data: snapshots.map((record, i) => ({ x: record.at, y: samples[i]?.[key] ?? null }))
        }
      })
    }
  }
  return history
})
const lastChart = computed(() => Object.keys(poolHistory.value).at(-1))
const poolRows = computed(() => pools.map(pool => ({
  ...pool,
  usage: props.instanceStatus?.resourcePools?.[pool.id],
  history: poolHistory.value[pool.id]
})))

function requestStatus() {
  if (props.selectedTab == 'Diagnostics' && !stopped) {
    client.value.status.snapshots()
      .then(response => response.data)
      .then(snapshotsData => {
        statusFailed = false
        statusSnapshots.value = snapshotsData
      })
      .catch(error => {
        if (!statusFailed) createErrorToast(`Cannot load status snapshots statistics`)
        statusFailed = true
        console.log(error)
      })
      .finally(() => {
        if (!stopped) statusTimeout = setTimeout(requestStatus, 1000 * 30)
      })
  }
}
requestStatus()
onUnmounted(() => {
  stopped = true
  clearTimeout(statusTimeout)
})
</script>

<template>
  <section
    class="mb-5 bg-white dark:bg-gray-900 rounded-lg p-5"
    aria-labelledby="jvm-usage-heading"
  >
    <h2
      id="jvm-usage-heading"
      class="text-base font-semibold text-gray-800 dark:text-gray-100"
    >
      JVM heap and threads
    </h2>
    <div
      v-if="instanceStatus"
      class="mt-1 flex flex-wrap items-baseline gap-x-6 text-sm text-gray-500 dark:text-gray-400"
    >
      <span>
        <strong class="text-gray-800 dark:text-gray-100 tabular-nums">{{ instanceStatus.usedMemory.toFixed(0) }} MB</strong>
        of {{ instanceStatus.maxMemory }} MB heap
      </span>
      <span title="Includes idle workers and runtime services">{{ instanceStatus.usedThreads }} live platform threads</span>
    </div>
    <TimeSeriesChart
      v-if="statusSnapshots"
      label="Heap memory and JVM platform threads over time"
      :series="statusSnapshotsSeries"
    />
  </section>
  <section
    class="bg-white dark:bg-gray-900 rounded-lg p-5"
    aria-labelledby="pool-usage-heading"
  >
    <header class="flex flex-wrap items-center justify-between gap-3 mb-4">
      <div>
        <h2
          id="pool-usage-heading"
          class="text-base font-semibold text-gray-800 dark:text-gray-100"
        >
          Worker and connection pools
        </h2>
        <p
          v-if="lastChart"
          class="mt-0.5 text-sm text-gray-500 dark:text-gray-400"
        >
          History sampled every 15 seconds
        </p>
      </div>
      <ul
        v-if="lastChart"
        class="flex flex-wrap items-center gap-4 text-xs text-gray-600 dark:text-gray-300"
        aria-label="Pool chart legend"
      >
        <li
          v-for="metric in metrics"
          :key="metric.key"
          class="flex items-center gap-1.5"
        >
          <span
            class="w-5 border-t-2"
            :style="{ borderColor: metric.color, borderStyle: metric.dash ? 'dashed' : 'solid' }"
          />
          {{ metric.name }}
        </li>
      </ul>
    </header>
    <figure
      v-for="{ id, label, backlog, usage, history } in poolRows"
      :key="id"
      class="pool-row border-t border-gray-150 py-3 dark:border-gray-800"
    >
      <figcaption class="text-sm">
        <h3 class="font-semibold text-gray-800 dark:text-gray-100">
          {{ label }}
        </h3>
        <div
          v-if="usage"
          class="mt-1 text-gray-600 dark:text-gray-300 tabular-nums"
        >
          {{ usage.active }} /
          <span
            :title="id === 'web' ? `${usage.capacity} available workers out of ${usage.capacity + usage.reserved} configured, with ${usage.reserved} reserved by the HTTP server` : undefined"
            :class="{ 'underline decoration-dotted underline-offset-3 cursor-help': id === 'web' }"
          >{{ usage.capacity }}</span> active
          <span
            class="block text-xs mt-1"
            :class="usage[backlog] > 0 ? 'text-yellow-700 dark:text-yellow-400' : 'text-gray-500 dark:text-gray-400'"
          >{{ usage[backlog] }} {{ backlog }}<template v-if="history?.peak"> · sampled peak {{ history.peak }}</template></span>
        </div>
        <span
          v-else
          class="text-xs text-gray-500 dark:text-gray-400"
        >Live counts unavailable</span>
      </figcaption>
      <TimeSeriesChart
        v-if="history"
        class="min-w-0"
        :label="`${label} over time`"
        :series="history.series"
        compact
        :show-time-axis="id === lastChart"
      />
      <p
        v-else-if="lastChart"
        class="text-xs text-gray-500 dark:text-gray-400"
      >
        No samples
      </p>
    </figure>
  </section>
</template>

<style scoped>
.pool-row {
  display: grid;
  align-items: center;
  gap: 0.75rem;
}

@media (min-width: 640px) {
  .pool-row {
    grid-template-columns: 11rem minmax(0, 1fr);
  }
}
</style>
