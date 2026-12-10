import { createApp } from 'vue'
import type { ObjectDirective } from 'vue'
import ActionFeedback from './components/ActionFeedback.vue'
import App from './App.vue'
import { router } from './router'
import './styles.css'

function reveal(panel: HTMLElement) {
  panel.tabIndex = -1
  panel.focus({ preventScroll: true })
  panel.scrollIntoView({ block: 'start', behavior: 'instant' })
}
const revealPanel: ObjectDirective<HTMLElement> = {
  mounted: reveal,
  updated(panel, binding) { if (binding.value !== binding.oldValue) reveal(panel) },
}
createApp(App).component('ActionFeedback', ActionFeedback).directive('reveal', revealPanel).use(router).mount('#app')
