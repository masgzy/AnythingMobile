<script setup lang="ts">
withDefaults(defineProps<{ name: string; size?: number }>(), { size: 22 })

const paths: Record<string, string[]> = {
  search: ['M17.5 10.5a7 7 0 1 1-14 0 7 7 0 0 1 14 0Z', 'm16 16 5 5'],
  arrow: ['M4 12h16m-6-6 6 6-6 6'],
  external: ['M6 18 18 6M6 6h12v12'],
  download: ['M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4'],
  check: ['m5 12 4 4L19 6'],
  close: ['m6 6 12 12M6 18 18 6'],
  file: ['M14 3H5v18h14V8l-5-5Zm0 0v5h5M8 13h8m-8 4h5'],
  folder: ['M3 6V5h6l3 3h9v12H3V6Zm0 2h9'],
  shield: ['m12 3 8 3v6c0 5-8 9-8 9s-8-4-8-9V6l8-3Z', 'm8 12 3 3 5-6'],
  zap: ['m13 2-9 12h7l-1 8L20 9h-8l1-7Z'],
  phone: ['M9 2h6a3 3 0 0 1 3 3v14a3 3 0 0 1-3 3H9a3 3 0 0 1-3-3V5a3 3 0 0 1 3-3Zm1 3h4m-3 14h2'],
  settings: ['M4 7h16M4 17h16', 'M12 7a3 3 0 1 1-6 0 3 3 0 0 1 6 0Zm7 10a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z'],
  grid: ['M4 4h6v6H4Zm10 0h6v6h-6ZM4 14h6v6H4Zm10 0h6v6h-6Z'],
  github: ['M9 20c-4 1-4-2-6-2m12 4v-3.5c0-1 .1-1.4-.5-2 3.1-.3 6.5-1.5 6.5-6.5 0-1.5-.5-2.7-1.5-3.7.2-.9.1-2.2-.3-3.3 0 0-1.2-.4-3.7 1.4a13 13 0 0 0-7 0C6 2.6 4.8 3 4.8 3c-.4 1.1-.5 2.4-.3 3.3C3.5 7.3 3 8.5 3 10c0 5 3.4 6.2 6.5 6.5-.6.6-.5 1.2-.5 2V22']
}
</script>

<template>
  <svg class="am-icon" :width="size" :height="size" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <path v-for="(path, index) in paths[name] || paths.file" :key="index" :d="path" />
  </svg>
</template>
