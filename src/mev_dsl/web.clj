(ns mev-dsl.web
  "Веб-интерфейс для визуализации MEV стратегий.
   
   Интерактивная симуляция с real-time визуализацией графов."
  (:require [mev-dsl.fsm :as fsm]
            [mev-dsl.dot :as dot]
            [mev-dsl.strategies :as strategies]
            [clojure.string :as str]
            [clojure.data.json :as json])
  (:import [com.sun.net.httpserver HttpServer HttpHandler HttpExchange]
           [java.net InetSocketAddress]))

;; ============================================================================
;; CSS Styles (Dark Theme для трейдинга)
;; ============================================================================

(def css-styles "
:root {
  --bg-primary: #0a0a0f;
  --bg-secondary: #12121a;
  --bg-tertiary: #1a1a25;
  --bg-card: #15151f;
  --text-primary: #e1e1e6;
  --text-secondary: #8b8b9a;
  --accent-cyan: #00d4ff;
  --accent-green: #00ff88;
  --accent-red: #ff4757;
  --accent-yellow: #ffd93d;
  --accent-purple: #a855f7;
  --accent-orange: #ff6b35;
  --border-color: #2a2a3a;
  --glow-cyan: 0 0 20px rgba(0, 212, 255, 0.3);
  --glow-green: 0 0 20px rgba(0, 255, 136, 0.3);
}

* { box-sizing: border-box; margin: 0; padding: 0; }

body {
  font-family: 'SF Mono', 'Fira Code', 'JetBrains Mono', monospace;
  background: var(--bg-primary);
  color: var(--text-primary);
  min-height: 100vh;
  background-image: 
    radial-gradient(ellipse at top, rgba(0, 212, 255, 0.05) 0%, transparent 50%),
    radial-gradient(ellipse at bottom, rgba(168, 85, 247, 0.05) 0%, transparent 50%);
}

.container { max-width: 1600px; margin: 0 auto; padding: 1.5rem; }

/* Header */
header {
  text-align: center;
  margin-bottom: 2rem;
  padding: 2rem;
  background: linear-gradient(135deg, rgba(0, 212, 255, 0.1) 0%, rgba(168, 85, 247, 0.1) 100%);
  border: 1px solid var(--border-color);
  border-radius: 16px;
  position: relative;
  overflow: hidden;
}

header::before {
  content: '';
  position: absolute;
  top: 0; left: 0; right: 0;
  height: 2px;
  background: linear-gradient(90deg, var(--accent-cyan), var(--accent-purple), var(--accent-cyan));
  animation: shimmer 3s infinite;
}

@keyframes shimmer {
  0%, 100% { opacity: 0.5; }
  50% { opacity: 1; }
}

h1 {
  font-size: 2.5rem;
  background: linear-gradient(90deg, var(--accent-cyan), var(--accent-purple));
  -webkit-background-clip: text;
  -webkit-text-fill-color: transparent;
  text-shadow: var(--glow-cyan);
}

.subtitle { color: var(--text-secondary); margin-top: 0.5rem; }

.nav {
  display: flex;
  gap: 1rem;
  justify-content: center;
  margin-top: 1.5rem;
}

.nav-btn {
  padding: 0.75rem 1.5rem;
  background: var(--bg-tertiary);
  border: 1px solid var(--border-color);
  border-radius: 8px;
  color: var(--text-primary);
  text-decoration: none;
  transition: all 0.3s ease;
  cursor: pointer;
  font-family: inherit;
}

.nav-btn:hover, .nav-btn.active {
  background: var(--accent-cyan);
  color: var(--bg-primary);
  box-shadow: var(--glow-cyan);
  transform: translateY(-2px);
}

/* Strategy Grid */
.strategies-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(350px, 1fr));
  gap: 1.5rem;
  margin-bottom: 2rem;
}

.strategy-card {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 12px;
  padding: 1.5rem;
  transition: all 0.3s ease;
  position: relative;
  overflow: hidden;
}

.strategy-card::before {
  content: '';
  position: absolute;
  top: 0; left: 0;
  width: 4px; height: 100%;
  background: linear-gradient(180deg, var(--accent-cyan), var(--accent-purple));
}

.strategy-card:hover {
  border-color: var(--accent-cyan);
  transform: translateY(-4px);
  box-shadow: var(--glow-cyan);
}

.strategy-name {
  font-size: 1.2rem;
  color: var(--accent-cyan);
  margin-bottom: 0.5rem;
}

.strategy-desc {
  color: var(--text-secondary);
  font-size: 0.85rem;
  margin-bottom: 1rem;
}

.stats {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 0.5rem;
  margin-bottom: 1rem;
}

.stat {
  text-align: center;
  padding: 0.5rem;
  background: var(--bg-tertiary);
  border-radius: 6px;
}

.stat-value {
  font-size: 1.3rem;
  font-weight: bold;
  color: var(--accent-green);
}

.stat-label {
  font-size: 0.65rem;
  color: var(--text-secondary);
  text-transform: uppercase;
}

.current-state {
  display: inline-flex;
  align-items: center;
  gap: 0.5rem;
  padding: 0.5rem 1rem;
  background: linear-gradient(135deg, rgba(0, 255, 136, 0.2), rgba(0, 212, 255, 0.2));
  border: 1px solid var(--accent-green);
  border-radius: 20px;
  font-size: 0.9rem;
  animation: pulse 2s infinite;
}

@keyframes pulse {
  0%, 100% { box-shadow: 0 0 0 0 rgba(0, 255, 136, 0.4); }
  50% { box-shadow: 0 0 0 10px rgba(0, 255, 136, 0); }
}

.actions {
  display: flex;
  gap: 0.5rem;
  margin-top: 1rem;
}

.btn {
  flex: 1;
  padding: 0.75rem;
  border: none;
  border-radius: 8px;
  cursor: pointer;
  font-family: inherit;
  font-size: 0.85rem;
  transition: all 0.2s ease;
  text-decoration: none;
  text-align: center;
}

.btn-primary {
  background: linear-gradient(135deg, var(--accent-cyan), var(--accent-purple));
  color: white;
}

.btn-secondary {
  background: var(--bg-tertiary);
  color: var(--text-primary);
  border: 1px solid var(--border-color);
}

.btn:hover { transform: translateY(-2px); filter: brightness(1.2); }

/* Simulation Page */
.simulation-container {
  display: grid;
  grid-template-columns: 1fr 400px;
  gap: 1.5rem;
  min-height: 70vh;
}

@media (max-width: 1200px) {
  .simulation-container { grid-template-columns: 1fr; }
}

.graph-panel {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 12px;
  padding: 1.5rem;
  position: relative;
}

.graph-panel h2 {
  color: var(--accent-cyan);
  margin-bottom: 1rem;
  display: flex;
  align-items: center;
  gap: 0.5rem;
}

#graph-container {
  background: var(--bg-primary);
  border-radius: 8px;
  min-height: 500px;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: auto;
}

#graph-container svg {
  max-width: 100%;
  height: auto;
}

.control-panel {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 12px;
  padding: 1.5rem;
  display: flex;
  flex-direction: column;
  gap: 1rem;
}

.control-panel h2 {
  color: var(--accent-cyan);
  margin-bottom: 0.5rem;
}

/* State Display */
.state-display {
  background: var(--bg-tertiary);
  border-radius: 8px;
  padding: 1rem;
  text-align: center;
}

.state-label { color: var(--text-secondary); font-size: 0.8rem; margin-bottom: 0.5rem; }

.state-value {
  font-size: 1.5rem;
  color: var(--accent-green);
  font-weight: bold;
  text-shadow: var(--glow-green);
}

.state-value.terminal { color: var(--accent-purple); }
.state-value.error { color: var(--accent-red); }

/* Events List */
.events-section h3 {
  color: var(--text-secondary);
  font-size: 0.9rem;
  margin-bottom: 0.75rem;
}

.events-list {
  display: flex;
  flex-direction: column;
  gap: 0.5rem;
}

.event-btn {
  padding: 0.75rem 1rem;
  background: var(--bg-tertiary);
  border: 1px solid var(--border-color);
  border-radius: 8px;
  color: var(--text-primary);
  cursor: pointer;
  font-family: inherit;
  text-align: left;
  transition: all 0.2s ease;
  display: flex;
  align-items: center;
  gap: 0.5rem;
}

.event-btn:hover {
  background: var(--accent-cyan);
  color: var(--bg-primary);
  border-color: var(--accent-cyan);
}

.event-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.event-btn .arrow { margin-left: auto; opacity: 0.5; }

/* History */
.history-section {
  flex: 1;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.history-section h3 {
  color: var(--text-secondary);
  font-size: 0.9rem;
  margin-bottom: 0.75rem;
}

.history-list {
  flex: 1;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 0.5rem;
  max-height: 300px;
}

.history-item {
  padding: 0.5rem 0.75rem;
  background: var(--bg-tertiary);
  border-radius: 6px;
  font-size: 0.8rem;
  display: flex;
  align-items: center;
  gap: 0.5rem;
  animation: slideIn 0.3s ease;
}

@keyframes slideIn {
  from { opacity: 0; transform: translateX(-10px); }
  to { opacity: 1; transform: translateX(0); }
}

.history-item .from { color: var(--accent-yellow); }
.history-item .event { color: var(--accent-cyan); }
.history-item .to { color: var(--accent-green); }
.history-item.error { border-left: 3px solid var(--accent-red); }
.history-item.error .event { color: var(--accent-red); }

/* Reset Button */
.reset-btn {
  width: 100%;
  padding: 0.75rem;
  background: var(--bg-tertiary);
  border: 1px solid var(--accent-red);
  border-radius: 8px;
  color: var(--accent-red);
  cursor: pointer;
  font-family: inherit;
  transition: all 0.2s ease;
}

.reset-btn:hover {
  background: var(--accent-red);
  color: white;
}

/* Context Display */
.context-section {
  background: var(--bg-tertiary);
  border-radius: 8px;
  padding: 1rem;
}

.context-section h3 {
  color: var(--text-secondary);
  font-size: 0.8rem;
  margin-bottom: 0.5rem;
}

.context-json {
  font-size: 0.75rem;
  color: var(--accent-cyan);
  white-space: pre-wrap;
  word-break: break-all;
}

/* Footer */
.footer {
  text-align: center;
  padding: 2rem;
  color: var(--text-secondary);
  font-size: 0.8rem;
}

/* Loading */
.loading {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 0.5rem;
  color: var(--text-secondary);
}

.loading-spinner {
  width: 20px;
  height: 20px;
  border: 2px solid var(--border-color);
  border-top-color: var(--accent-cyan);
  border-radius: 50%;
  animation: spin 1s linear infinite;
}

@keyframes spin {
  to { transform: rotate(360deg); }
}

/* Transitions Table */
.table-container {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 12px;
  padding: 1.5rem;
  margin-top: 1.5rem;
  overflow-x: auto;
}

table {
  width: 100%;
  border-collapse: collapse;
}

th, td {
  padding: 0.75rem;
  text-align: left;
  border-bottom: 1px solid var(--border-color);
}

th {
  background: var(--bg-tertiary);
  color: var(--accent-cyan);
  font-weight: 600;
}

tr:hover { background: rgba(0, 212, 255, 0.05); }

.type-allowed { color: var(--accent-green); }
.type-ignored { color: var(--accent-yellow); }
.type-impossible { color: var(--accent-red); }
")

;; ============================================================================
;; JavaScript для интерактивной симуляции
;; ============================================================================

(def simulation-js "
let currentStrategy = null;
let history = [];

async function initSimulation(strategyName) {
  currentStrategy = strategyName;
  history = [];
  document.getElementById('history-list').innerHTML = '';
  await updateState();
  await renderGraph();
}

async function updateState() {
  try {
    const response = await fetch(`/api/state/${currentStrategy}`);
    const data = await response.json();
    
    // Update state display
    const stateValue = document.getElementById('current-state-value');
    stateValue.textContent = data.currentState;
    stateValue.className = 'state-value' + (data.isTerminal ? ' terminal' : '');
    
    // Update context
    document.getElementById('context-json').textContent = 
      JSON.stringify(data.context, null, 2);
    
    // Update available events
    const eventsList = document.getElementById('events-list');
    eventsList.innerHTML = '';
    
    if (data.isTerminal) {
      eventsList.innerHTML = '<div class=\"loading\">🏁 Терминальное состояние</div>';
    } else {
      data.availableEvents.forEach(event => {
        const btn = document.createElement('button');
        btn.className = 'event-btn';
        btn.innerHTML = `<span>:${event}</span><span class=\"arrow\">→</span>`;
        btn.onclick = () => triggerEvent(event);
        eventsList.appendChild(btn);
      });
    }
    
    return data;
  } catch (error) {
    console.error('Error updating state:', error);
  }
}

async function triggerEvent(event) {
  try {
    const response = await fetch(`/api/transition/${currentStrategy}/${event}`, {
      method: 'POST'
    });
    const data = await response.json();
    
    // Add to history
    addToHistory(data);
    
    // Update state and graph
    await updateState();
    await renderGraph();
    
  } catch (error) {
    console.error('Error triggering event:', error);
    addToHistory({ success: false, error: error.message, event: event });
  }
}

function addToHistory(data) {
  const historyList = document.getElementById('history-list');
  const item = document.createElement('div');
  item.className = 'history-item' + (data.success ? '' : ' error');
  
  if (data.success) {
    item.innerHTML = `
      <span class=\"from\">${data.from}</span>
      <span>→</span>
      <span class=\"event\">:${data.event}</span>
      <span>→</span>
      <span class=\"to\">${data.to}</span>
    `;
  } else {
    item.innerHTML = `
      <span class=\"event\">❌ :${data.event}</span>
      <span style=\"color: var(--text-secondary); font-size: 0.75rem;\">${data.error}</span>
    `;
  }
  
  historyList.insertBefore(item, historyList.firstChild);
  history.push(data);
}

async function resetStrategy() {
  try {
    await fetch(`/api/reset/${currentStrategy}`, { method: 'POST' });
    history = [];
    document.getElementById('history-list').innerHTML = '';
    await updateState();
    await renderGraph();
  } catch (error) {
    console.error('Error resetting:', error);
  }
}

async function renderGraph() {
  const container = document.getElementById('graph-container');
  container.innerHTML = '<div class=\"loading\"><div class=\"loading-spinner\"></div>Рендеринг графа...</div>';
  
  try {
    const response = await fetch(`/api/dot/${currentStrategy}`);
    const dotSource = await response.text();
    
    console.log('DOT source:', dotSource.substring(0, 200));
    
    if (!dotSource.startsWith('digraph')) {
      throw new Error('Invalid DOT format: ' + dotSource.substring(0, 50));
    }
    
    // Use viz.js v3 API
    const viz = await Viz.instance();
    const svg = viz.renderSVGElement(dotSource);
    
    container.innerHTML = '';
    container.appendChild(svg);
    
    // Style the SVG
    svg.style.width = '100%';
    svg.style.height = 'auto';
    svg.style.maxHeight = '600px';
    
    // Highlight current state
    highlightCurrentState();
    
  } catch (error) {
    console.error('Render error:', error);
    container.innerHTML = `<div style=\"color: var(--accent-red); padding: 1rem;\">
      <p>Ошибка рендеринга: ${error.message || error}</p>
      <p style=\"margin-top: 0.5rem; font-size: 0.8rem;\">Попробуйте <a href=\"/api/dot/${currentStrategy}\" target=\"_blank\" style=\"color: var(--accent-cyan);\">открыть DOT-файл</a> и вставить в <a href=\"https://dreampuf.github.io/GraphvizOnline/\" target=\"_blank\" style=\"color: var(--accent-cyan);\">Graphviz Online</a></p>
    </div>`;
  }
}

function highlightCurrentState() {
  const stateValue = document.getElementById('current-state-value').textContent;
  const nodeId = stateValue.replace(':', '_');
  
  // Find and highlight the current state node
  const svg = document.querySelector('#graph-container svg');
  if (!svg) return;
  
  // Reset all nodes
  svg.querySelectorAll('.node').forEach(node => {
    node.style.filter = '';
  });
  
  // Find current node and highlight
  svg.querySelectorAll('.node title').forEach(title => {
    if (title.textContent === nodeId) {
      const node = title.parentElement;
      node.style.filter = 'drop-shadow(0 0 10px #00ff88)';
    }
  });
}

// Initialize on page load
document.addEventListener('DOMContentLoaded', () => {
  const strategyName = document.body.dataset.strategy;
  if (strategyName) {
    initSimulation(strategyName);
  }
});
")

;; ============================================================================
;; HTML Templates
;; ============================================================================

(defn strategy-card-html [strategy]
  (let [fsm (:fsm strategy)
        states (fsm/get-states fsm)
        transitions (fsm/get-transitions fsm)
        ignored (fsm/get-ignored fsm)
        impossible (fsm/get-impossible fsm)
        current (fsm/current-state fsm)
        terminals (fsm/terminal-states fsm)]
    (str "
    <div class='strategy-card'>
      <div class='strategy-name'>🤖 " (:name strategy) "</div>
      <div class='strategy-desc'>" (:description strategy) "</div>
      
      <div class='stats'>
        <div class='stat'>
          <div class='stat-value'>" (count states) "</div>
          <div class='stat-label'>States</div>
        </div>
        <div class='stat'>
          <div class='stat-value'>" (count transitions) "</div>
          <div class='stat-label'>Trans</div>
        </div>
        <div class='stat'>
          <div class='stat-value'>" (count ignored) "</div>
          <div class='stat-label'>Ignored</div>
        </div>
        <div class='stat'>
          <div class='stat-value'>" (count impossible) "</div>
          <div class='stat-label'>Forbid</div>
        </div>
      </div>
      
      <div class='current-state'>
        <span>▶</span>
        <span>" current "</span>
      </div>
      
      <div class='actions'>
        <a href='/simulate/" (:name strategy) "' class='btn btn-primary'>🎮 Симуляция</a>
        <a href='/transitions/" (:name strategy) "' class='btn btn-secondary'>📋 Переходы</a>
      </div>
    </div>")))

(defn index-html []
  (let [all-strategies (strategies/all-strategies)]
    (str "<!DOCTYPE html>
<html lang='ru'>
<head>
  <meta charset='UTF-8'>
  <meta name='viewport' content='width=device-width, initial-scale=1.0'>
  <title>MEV Strategy DSL</title>
  <link href='https://fonts.googleapis.com/css2?family=JetBrains+Mono:wght@400;600&display=swap' rel='stylesheet'>
  <style>" css-styles "</style>
</head>
<body>
  <div class='container'>
    <header>
      <h1>⚡ MEV Strategy DSL</h1>
      <p class='subtitle'>Интерактивная визуализация конечных автоматов MEV-стратегий</p>
      <nav class='nav'>
        <a href='/' class='nav-btn active'>📋 Стратегии</a>
        <a href='/about' class='nav-btn'>ℹ️ О проекте</a>
      </nav>
    </header>
    
    <div class='strategies-grid'>
      " (str/join "\n" (map strategy-card-html all-strategies)) "
    </div>
    
    <footer class='footer'>
      MEV Strategy DSL | Clojure | Functional Programming
    </footer>
  </div>
</body>
</html>")))

(defn simulation-html [strategy-name]
  (let [strategy (first (filter #(= (:name %) strategy-name) (strategies/all-strategies)))]
    (if strategy
      (str "<!DOCTYPE html>
<html lang='ru'>
<head>
  <meta charset='UTF-8'>
  <meta name='viewport' content='width=device-width, initial-scale=1.0'>
  <title>" strategy-name " - Симуляция</title>
  <link href='https://fonts.googleapis.com/css2?family=JetBrains+Mono:wght@400;600&display=swap' rel='stylesheet'>
  <style>" css-styles "</style>
  <script src='https://unpkg.com/@viz-js/viz@3.2.4/lib/viz-standalone.js'></script>
</head>
<body data-strategy='" strategy-name "'>
  <div class='container'>
    <header>
      <h1>🎮 " strategy-name "</h1>
      <p class='subtitle'>" (:description strategy) "</p>
      <nav class='nav'>
        <a href='/' class='nav-btn'>← Назад</a>
        <a href='/transitions/" strategy-name "' class='nav-btn'>📋 Переходы</a>
      </nav>
    </header>
    
    <div class='simulation-container'>
      <!-- Graph Panel -->
      <div class='graph-panel'>
        <h2>📊 Граф состояний</h2>
        <div id='graph-container'>
          <div class='loading'>
            <div class='loading-spinner'></div>
            Загрузка графа...
          </div>
        </div>
      </div>
      
      <!-- Control Panel -->
      <div class='control-panel'>
        <div class='state-display'>
          <div class='state-label'>ТЕКУЩЕЕ СОСТОЯНИЕ</div>
          <div id='current-state-value' class='state-value'>loading...</div>
        </div>
        
        <div class='events-section'>
          <h3>⚡ Доступные события</h3>
          <div id='events-list' class='events-list'>
            <div class='loading'><div class='loading-spinner'></div></div>
          </div>
        </div>
        
        <div class='history-section'>
          <h3>📜 История переходов</h3>
          <div id='history-list' class='history-list'></div>
        </div>
        
        <div class='context-section'>
          <h3>📦 Контекст</h3>
          <pre id='context-json' class='context-json'>{}</pre>
        </div>
        
        <button onclick='resetStrategy()' class='reset-btn'>🔄 Сбросить состояние</button>
      </div>
    </div>
  </div>
  
  <script>" simulation-js "</script>
</body>
</html>")
      "<!DOCTYPE html><html><body><h1>Стратегия не найдена</h1></body></html>")))

(defn transitions-html [strategy-name]
  (let [strategy (first (filter #(= (:name %) strategy-name) (strategies/all-strategies)))]
    (if strategy
      (let [fsm (:fsm strategy)
            transitions (fsm/get-transitions fsm)
            ignored (fsm/get-ignored fsm)
            impossible (fsm/get-impossible fsm)]
        (str "<!DOCTYPE html>
<html lang='ru'>
<head>
  <meta charset='UTF-8'>
  <title>" strategy-name " - Переходы</title>
  <link href='https://fonts.googleapis.com/css2?family=JetBrains+Mono:wght@400;600&display=swap' rel='stylesheet'>
  <style>" css-styles "</style>
</head>
<body>
  <div class='container'>
    <header>
      <h1>📋 " strategy-name "</h1>
      <p class='subtitle'>Таблица переходов конечного автомата</p>
      <nav class='nav'>
        <a href='/' class='nav-btn'>← Назад</a>
        <a href='/simulate/" strategy-name "' class='nav-btn'>🎮 Симуляция</a>
      </nav>
    </header>
    
    <div class='table-container'>
      <h2 style='color: var(--accent-green); margin-bottom: 1rem;'>✅ Разрешённые переходы</h2>
      <table>
        <tr><th>Из состояния</th><th>Событие</th><th>В состояние</th><th>Guard</th></tr>
        " (str/join "\n" 
            (for [t transitions]
              (str "<tr class='type-allowed'>"
                   "<td>" (:from t) "</td>"
                   "<td>" (:event t) "</td>"
                   "<td>" (:to t) "</td>"
                   "<td>" (if (:guard t) "✓" "-") "</td>"
                   "</tr>"))) "
      </table>
    </div>
    
    " (when (seq ignored)
        (str "<div class='table-container'>
          <h2 style='color: var(--accent-yellow); margin-bottom: 1rem;'>⚠️ Игнорируемые переходы</h2>
          <table>
            <tr><th>Из состояния</th><th>Событие</th></tr>
            " (str/join "\n"
                (for [t ignored]
                  (str "<tr class='type-ignored'>"
                       "<td>" (:from t) "</td>"
                       "<td>" (:event t) "</td>"
                       "</tr>"))) "
          </table>
        </div>")) "
    
    " (when (seq impossible)
        (str "<div class='table-container'>
          <h2 style='color: var(--accent-red); margin-bottom: 1rem;'>❌ Невозможные переходы</h2>
          <table>
            <tr><th>Из состояния</th><th>Событие</th><th>Причина</th></tr>
            " (str/join "\n"
                (for [t impossible]
                  (str "<tr class='type-impossible'>"
                       "<td>" (:from t) "</td>"
                       "<td>" (:event t) "</td>"
                       "<td>" (:reason t) "</td>"
                       "</tr>"))) "
          </table>
        </div>")) "
  </div>
</body>
</html>"))
      "<!DOCTYPE html><html><body><h1>Стратегия не найдена</h1></body></html>")))

(defn about-html []
  (str "<!DOCTYPE html>
<html lang='ru'>
<head>
  <meta charset='UTF-8'>
  <title>О проекте - MEV DSL</title>
  <link href='https://fonts.googleapis.com/css2?family=JetBrains+Mono:wght@400;600&display=swap' rel='stylesheet'>
  <style>" css-styles "</style>
</head>
<body>
  <div class='container'>
    <header>
      <h1>ℹ️ О проекте</h1>
      <p class='subtitle'>MEV Strategy DSL на Clojure</p>
      <nav class='nav'>
        <a href='/' class='nav-btn'>← Назад</a>
      </nav>
    </header>
    
    <div class='table-container'>
      <h2 style='color: var(--accent-cyan); margin-bottom: 1rem;'>🔧 Используемые приёмы Clojure</h2>
      <table>
        <tr><th>Приём</th><th>Применение</th></tr>
        <tr><td>Макросы</td><td>defstrategy, defstrategy-> — декларативный DSL</td></tr>
        <tr><td>Протоколы</td><td>IStateMachine — абстракция конечного автомата</td></tr>
        <tr><td>Records</td><td>StateMachine — эффективные типы данных</td></tr>
        <tr><td>Мультиметоды</td><td>process-tx — полиморфная обработка транзакций</td></tr>
        <tr><td>core.async</td><td>Каналы и go-блоки для симуляции mempool</td></tr>
        <tr><td>Трансдьюсеры</td><td>Потоковая обработка транзакций без промежуточных коллекций</td></tr>
        <tr><td>Lazy Sequences</td><td>Бесконечная генерация транзакций</td></tr>
        <tr><td>Threading Macros</td><td>Fluent API через -> и ->></td></tr>
        <tr><td>Atoms</td><td>Управляемое состояние автомата</td></tr>
      </table>
    </div>
  </div>
</body>
</html>"))

;; ============================================================================
;; API Endpoints
;; ============================================================================

(defn get-strategy-by-name [name]
  (let [name-lower (str/lower-case (or name ""))]
    (first (filter #(or (= (:name %) name)
                        (= (str/lower-case (:name %)) name-lower))
                   (strategies/all-strategies)))))

(defn api-state [strategy-name]
  (if-let [strategy (get-strategy-by-name strategy-name)]
    (let [fsm (:fsm strategy)
          current (fsm/current-state fsm)
          terminals (fsm/terminal-states fsm)
          available (->> (fsm/get-transitions fsm)
                         (filter #(= (:from %) current))
                         (map :event)
                         distinct)]
      {:status 200
       :body (json/write-str
              {:currentState (str current)
               :isTerminal (contains? terminals current)
               :availableEvents (map name available)
               :context (fsm/get-context fsm)})})
    {:status 404 :body "{\"error\": \"Strategy not found\"}"}))

(defn api-transition [strategy-name event-name]
  (if-let [strategy (get-strategy-by-name strategy-name)]
    (let [fsm (:fsm strategy)
          from (fsm/current-state fsm)
          event (keyword event-name)]
      (try
        (fsm/transition! fsm event)
        {:status 200
         :body (json/write-str
                {:success true
                 :from (str from)
                 :event event-name
                 :to (str (fsm/current-state fsm))})}
        (catch Exception e
          {:status 200
           :body (json/write-str
                  {:success false
                   :from (str from)
                   :event event-name
                   :error (.getMessage e)})})))
    {:status 404 :body "{\"error\": \"Strategy not found\"}"}))

(defn api-reset [strategy-name]
  (if-let [strategy (get-strategy-by-name strategy-name)]
    (do
      (fsm/reset-fsm! (:fsm strategy))
      {:status 200 :body "{\"success\": true}"})
    {:status 404 :body "{\"error\": \"Strategy not found\"}"}))

(defn api-dot [strategy-name]
  (if-let [strategy (get-strategy-by-name strategy-name)]
    (let [dot-content (dot/fsm->dot (:fsm strategy)
                                     {:title (str (:name strategy) "\\n" (:description strategy))})]
      (println "Generating DOT for:" strategy-name "length:" (count dot-content))
      {:status 200
       :content-type "text/plain"
       :body dot-content})
    (do
      (println "Strategy not found:" strategy-name)
      {:status 404 
       :content-type "text/plain"
       :body (str "digraph Error { error [label=\"Strategy not found: " strategy-name "\"]; }")})))

;; ============================================================================
;; HTTP Handler
;; ============================================================================

(defn send-response [exchange {:keys [status content-type body]
                               :or {status 200 content-type "text/html"}}]
  (let [bytes (.getBytes (str body) "UTF-8")]
    (doto (.getResponseHeaders exchange)
      (.set "Content-Type" (str content-type "; charset=utf-8"))
      (.set "Access-Control-Allow-Origin" "*")
      (.set "Access-Control-Allow-Methods" "GET, POST, OPTIONS"))
    (.sendResponseHeaders exchange status (count bytes))
    (with-open [os (.getResponseBody exchange)]
      (.write os bytes))))

(defn create-handler []
  (reify HttpHandler
    (handle [_ exchange]
      (let [path (.getPath (.getRequestURI exchange))
            method (.getRequestMethod exchange)]
        (try
          (cond
            ;; OPTIONS for CORS
            (= method "OPTIONS")
            (send-response exchange {:status 200 :body ""})
            
            ;; Main page
            (= path "/")
            (send-response exchange {:body (index-html)})
            
            ;; Simulation page
            (str/starts-with? path "/simulate/")
            (let [name (subs path 10)]
              (send-response exchange {:body (simulation-html name)}))
            
            ;; Transitions page
            (str/starts-with? path "/transitions/")
            (let [name (subs path 13)]
              (send-response exchange {:body (transitions-html name)}))
            
            ;; About page
            (= path "/about")
            (send-response exchange {:body (about-html)})
            
            ;; API: Get state
            (str/starts-with? path "/api/state/")
            (let [name (subs path 11)]
              (send-response exchange 
                             (merge {:content-type "application/json"} 
                                    (api-state name))))
            
            ;; API: Transition
            (and (= method "POST") (str/starts-with? path "/api/transition/"))
            (let [parts (str/split (subs path 16) #"/")
                  name (first parts)
                  event (second parts)]
              (send-response exchange
                             (merge {:content-type "application/json"}
                                    (api-transition name event))))
            
            ;; API: Reset
            (and (= method "POST") (str/starts-with? path "/api/reset/"))
            (let [name (subs path 11)]
              (send-response exchange
                             (merge {:content-type "application/json"}
                                    (api-reset name))))
            
            ;; API: DOT
            (str/starts-with? path "/api/dot/")
            (let [name (subs path 9)]
              (send-response exchange (api-dot name)))
            
            ;; 404
            :else
            (send-response exchange {:status 404 :body "404 Not Found"}))
          
          (catch Exception e
            (send-response exchange 
                           {:status 500 
                            :content-type "text/plain"
                            :body (str "Error: " (.getMessage e))})))))))

;; ============================================================================
;; Server
;; ============================================================================

(defn start-server [& {:keys [port] :or {port 8080}}]
  (let [server (HttpServer/create (InetSocketAddress. port) 0)]
    (.createContext server "/" (create-handler))
    (.setExecutor server nil)
    (.start server)
    (println)
    (println "╔════════════════════════════════════════════════════════════╗")
    (println "║  🌐 MEV Strategy DSL - Web Interface                       ║")
    (println (str "║  📍 http://localhost:" port (apply str (repeat (- 40 (count (str port))) " ")) "║"))
    (println "║  ⌨️  Нажмите Ctrl+C для остановки                          ║")
    (println "╚════════════════════════════════════════════════════════════╝")
    (println)
    server))

(defn -main [& args]
  (let [port (if (seq args) (Integer/parseInt (first args)) 8080)]
    (start-server :port port)
    (Thread/sleep Long/MAX_VALUE)))
