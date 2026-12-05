<script setup lang="ts">
import { ref, watch, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { listDatasets, type EvalDataset } from '#/api/rag/eval'
import EvalOverviewTab from './EvalOverviewTab.vue'
import EvalDatasetTab from './EvalDatasetTab.vue'
import EvalRunTab from './EvalRunTab.vue'

const route = useRoute()

// 运行详情是独立路由（/admin/eval/runs/{id}），从详情返回时带 ?tab=runs（见 EvalRunDetail.goBack），
// 列表页重新挂载后据此直接落在「运行记录」；没有这个参数就是正常进入，落在「概览」
const activeTab = ref('overview')
if (route.query.tab === 'runs') {
  activeTab.value = 'runs'
}
const datasets = ref<EvalDataset[]>([])

/** 运行记录 tab 的 reload 句柄：tab 面板保活（首次激活后不重新挂载），
 * 别的 tab 触发的新 run 靠这里在切回时刷新，否则列表发现不了 RUNNING 任务、轮询永远不起 */
const runTabRef = ref<InstanceType<typeof EvalRunTab> | null>(null)
watch(activeTab, (tab) => {
  if (tab === 'runs') {
    runTabRef.value?.reload()
  }
})

async function loadDatasets() {
  try {
    datasets.value = await listDatasets()
  } catch {
    /* ignore */
  }
}

onMounted(() => {
  loadDatasets()
})
</script>

<template>
  <div class="eval-dashboard">
    <!-- Tab 列表：页头 + 下划线式 Tab -->
    <div class="page-scroll">
      <div class="page-header">
        <div class="page-header-text">
          <h1 class="page-title">评测看板</h1>
          <p class="page-desc">黄金集 · 检索指标（Recall@k / Precision@k / MRR / nDCG）</p>
        </div>
      </div>

      <a-tabs v-model:activeKey="activeTab" class="eval-tabs">
        <a-tab-pane key="overview" tab="概览">
          <EvalOverviewTab :datasets="datasets" />
        </a-tab-pane>
        <a-tab-pane key="datasets" tab="数据集">
          <EvalDatasetTab :datasets="datasets" @need-reload-datasets="loadDatasets" />
        </a-tab-pane>
        <a-tab-pane key="runs" tab="运行记录">
          <EvalRunTab ref="runTabRef" :datasets="datasets" />
        </a-tab-pane>
      </a-tabs>
    </div>
  </div>
</template>

<style scoped>
.eval-dashboard {
  height: 100%;
}
/* Semi 下划线式 Tab：细 ink-bar、内容区与页头留出间距 */
.eval-tabs :deep(.ant-tabs-nav) {
  margin: 0 0 4px;
}
.eval-tabs :deep(.ant-tabs-content-holder) {
  padding-top: 12px;
}
</style>
