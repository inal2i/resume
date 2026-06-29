<template>
  <div>
    <div class="label">SERVICES</div>
    <h3 class="title">Чем могу помочь</h3>
    <div class="items">
      <div v-for="item in module.items" :key="item.id" class="item">
        <div class="item-head">
          <span class="item-title">{{ item.title }}</span>
        </div>
        <div class="item-desc">{{ item.desc }}</div>
      </div>
    </div>
  </div>
</template>

<script setup>
defineProps(['module'])
</script>

<style scoped>
.label { font-family: 'JetBrains Mono', monospace; font-size: 11px; letter-spacing: .18em; text-transform: uppercase; color: var(--accent); margin: 0 0 8px; }
.title { font-family: 'Big Shoulders Display', sans-serif; font-weight: 800; font-size: 26px; line-height: .95; text-transform: uppercase; letter-spacing: .01em; margin: 2px 0 16px; color: var(--ink); }
.items { display: flex; flex-direction: column; gap: 14px; }
.item { border-left: 2px solid var(--panel-line); padding-left: 12px; transition: border-color .2s; }
.item:hover { border-color: var(--accent); }
.item-head { display: flex; align-items: center; gap: 8px; margin-bottom: 4px; }
.item-title { font-family: 'Big Shoulders Display', sans-serif; font-weight: 800; font-size: 17px; text-transform: uppercase; letter-spacing: .02em; color: var(--ink); line-height: 1; }
.item-desc { color: var(--ink-dim); font-size: 13px; line-height: 1.45; }
</style>
