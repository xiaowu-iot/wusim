<script setup lang="ts">
import { useI18n } from 'vue-i18n'
defineProps<{ what: string }>()
const { t } = useI18n()
</script>

<template>
  <div class="coming">
    <svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 3" /></svg>
    <h3>{{ t('coming.title', { what }) }}</h3>
    <p>{{ t('coming.desc') }}</p>
  </div>
</template>
