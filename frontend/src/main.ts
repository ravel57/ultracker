import { createApp } from 'vue';
import './styles/app.css';
import './theme';
import App from './App.vue';
import { router } from './router';

createApp(App).use(router).mount('#app');
