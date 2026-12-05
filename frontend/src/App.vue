<script setup lang="ts">
import SelectionCopyBar from './components/SelectionCopyBar.vue'

const theme = {
  token: {
    colorPrimary: '#0064fa',
    // 与 style.css --color-primary-hover/--color-primary-dark 保持同一值（全站仅一组蓝）
    colorPrimaryHover: '#3381ff',
    colorPrimaryActive: '#004fc4',
    borderRadius: 6,
    // antd 预设色板对齐 Semi 语义色（a-tag 跟随）
    colorPurple: '#0064fa',
    colorGreen: '#3fbf4f',
    colorRed: '#f93920',
    colorOrange: '#fbad2d',
    colorGold: '#fbad2d',
    fontFamily:
      "-apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, 'PingFang SC', 'Microsoft YaHei', sans-serif",
  },
}
</script>

<template>
  <a-config-provider :theme="theme">
    <router-view />
    <!-- 划词复制浮条：全局一次（对话回答 / 文档预览正文划选后出现） -->
    <SelectionCopyBar />
  </a-config-provider>
</template>
