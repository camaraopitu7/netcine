import { createRoot } from 'react-dom/client'
import App from './App'
import './styles.css'

const root = document.getElementById('root')
if (!root) throw new Error('Elemento #root não encontrado')

createRoot(root).render(<App />)
document.getElementById('boot')?.remove()

// PWA: registra o service worker para abrir offline e manter capas em cache.
if ('serviceWorker' in navigator) {
  window.addEventListener('load', () => {
    const url = new URL('sw.js', document.baseURI).toString()
    navigator.serviceWorker
      .register(url, { scope: './' })
      .catch(() => {
        /* em file:// ou navegadores antigos o app segue funcionando online */
      })
  })
}
