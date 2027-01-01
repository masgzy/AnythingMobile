<script setup lang="ts">
import { computed } from 'vue'
const props = defineProps<{ text: string; query: string }>()
const match = computed(() => props.query ? props.text.toLowerCase().indexOf(props.query.toLowerCase()) : -1)
</script>

<template>
  <template v-if="match >= 0">{{ text.slice(0, match) }}<mark>{{ text.slice(match, match + query.length) }}</mark>{{ text.slice(match + query.length) }}</template>
  <template v-else>{{ text }}</template>
</template>
