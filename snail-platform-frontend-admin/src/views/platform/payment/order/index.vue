<script setup lang="ts">
/** 组件名与路由 meta.viewName 对应,多页签 KeepAlive include 依此缓存。 */
defineOptions({ name: 'PlatformPaymentOrder' });
import PaymentOrderPanel from '@/components/PaymentOrderPanel.vue';
</script>

<template>
  <PaymentOrderPanel scope="platform" />
</template>
