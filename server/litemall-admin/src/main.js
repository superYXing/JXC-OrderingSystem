import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import './styles/icons.css'
import './styles/prototype.css'
import './styles/app-overrides.css'
import './styles/responsive.css'
import App from './App.vue'
import router from './router'
import store from './store'

import SystemError from './components/SystemError.vue'

const app = createApp(App)
app.component('SystemError', SystemError)
app.use(store)
app.use(router)
app.use(ElementPlus, { locale: zhCn })
app.mount('#app')
