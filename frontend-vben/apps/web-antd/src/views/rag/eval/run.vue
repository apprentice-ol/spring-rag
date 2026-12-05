<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute } from 'vue-router';

import { type EvalDataset, listDatasets } from '#/api/rag/eval';

import EvalRunDetail from './EvalRunDetail.vue';

const route = useRoute();

const runId = computed(() => Number(route.params.id));
const datasets = ref<EvalDataset[]>([]);

onMounted(async () => {
  try {
    datasets.value = await listDatasets();
  } catch {
    /* ignore */
  }
});
</script>

<template>
  <EvalRunDetail :run-id="runId" :datasets="datasets" />
</template>
