<script setup lang="ts">
import { hasRole } from '../../api/access'
</script>
<template>
  <section class="page-heading"><div><p class="eyebrow">消息与运营</p><h1>运营工作台</h1><p class="lead">消息、举报、统计与审计追溯入口。</p></div></section>
  <section class="form-panel">
    <h2>我的消息</h2>
    <p class="field-help"><RouterLink to="/operations/messages" class="text-link">查看站内消息与未读提醒 →</RouterLink></p>
    <h2>公开内容举报</h2>
    <p class="field-help"><RouterLink to="/operations/reports" class="text-link">提交举报与查看处置结果 →</RouterLink></p>
    <h2>业务统计</h2>
    <p class="field-help"><RouterLink to="/operations/statistics" class="text-link">按区间统计救助、领养与回访 →</RouterLink></p>
  </section>
  <section class="form-panel">
    <h2>管理功能</h2>
    <p v-if="['SYSTEM_ADMIN','RESCUE_ADMIN','ADOPTION_ADMIN'].some(hasRole)" class="field-help"><RouterLink to="/operations/audit" class="text-link">查看操作审计与纠错说明 →</RouterLink></p>
    <p v-if="hasRole('SYSTEM_ADMIN')" class="field-help"><RouterLink to="/operations/events" class="text-link">查看事件投递监控 →</RouterLink></p>
    <p v-if="!['SYSTEM_ADMIN','RESCUE_ADMIN','ADOPTION_ADMIN'].some(hasRole)" class="field-help">管理入口按账户职责开放，请使用相应管理账户登录。</p>
  </section>
</template>
