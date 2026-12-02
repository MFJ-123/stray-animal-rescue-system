import type { RouteRecordRaw } from 'vue-router'
import '../../views/rescue/workbench.css'

export const rescueRoutes: RouteRecordRaw[] = [
  { path: '/clue', component: () => import('../../views/clue/PublicCluesView.vue'), meta: { title: '救助线索' } },
  { path: '/clue/report', component: () => import('../../views/clue/ReportClueView.vue'), meta: { title: '上报救助线索' } },
  { path: '/clue/mine', component: () => import('../../views/clue/ClueDeskView.vue'), meta: { title: '我的上报' } },
  { path: '/clue/review', component: () => import('../../views/clue/ClueDeskView.vue'), props: { admin: true }, meta: { title: '线索审核' } },
  { path: '/rescue', component: () => import('../../views/rescue/TaskDeskView.vue'), meta: { title: '救助任务' } },
  { path: '/rescue/manage', component: () => import('../../views/rescue/TaskManageView.vue'), meta: { title: '任务管理' } },
  { path: '/rescue/:taskId', component: () => import('../../views/rescue/TaskDetailView.vue'), meta: { title: '任务详情' } },
]
