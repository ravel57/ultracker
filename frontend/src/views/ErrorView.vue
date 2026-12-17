<script setup lang="ts">
import { computed } from 'vue';
import { useRoute } from 'vue-router';
import ErrorStateCard from '../components/ErrorStateCard.vue';
import { store } from '../store';

const props = defineProps<{
  code?: number;
}>();

const route = useRoute();

const resolvedCode = computed(() => {
  if (typeof props.code === 'number' && props.code >= 400 && props.code <= 599) {
    return props.code;
  }
  const paramCode = Number(route.params.code);
  if (Number.isFinite(paramCode) && paramCode >= 400 && paramCode <= 599) {
    return Math.trunc(paramCode);
  }
  return 404;
});

const requestedPath = computed(() => {
  const from = typeof route.query.from === 'string' && route.query.from.trim() ? route.query.from : '';
  return from || route.fullPath;
});
</script>

<template>
  <ErrorStateCard
    :code="resolvedCode"
    :path="requestedPath"
    :standalone="!store.authenticated || !store.state"
  />
</template>
