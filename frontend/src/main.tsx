import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import App from './App';
import { ErrorBoundary } from './components/ErrorBoundary';
import { normalizePalette } from './theme/palettes';
import './index.css';

try {
  const savedTheme = window.localStorage.getItem('finvault_theme');
  if (savedTheme === 'light') document.documentElement.classList.remove('dark');
  else document.documentElement.classList.add('dark');
  document.documentElement.dataset.palette = normalizePalette(window.localStorage.getItem('finvault_palette'));
} catch {
  // ignore
}

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <ErrorBoundary scope="FinVault">
      <App />
    </ErrorBoundary>
  </StrictMode>
);
