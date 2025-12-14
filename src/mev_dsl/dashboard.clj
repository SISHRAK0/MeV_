(ns mev-dsl.dashboard
  "Real-time MEV Dashboard интегрированный с FSM стратегиями.
   
   Каждая стратегия - это реальный FSM который:
   - Можно включить/выключить
   - Реагирует на транзакции из mempool
   - Переходит между состояниями в реальном времени
   - Показывает статистику и историю переходов"
  (:require [mev-dsl.fsm :as fsm]
            [mev-dsl.dsl :as dsl]
            [mev-dsl.dot :as dot]
            [mev-dsl.strategies :as strategies]
            [mev-dsl.mempool :as mempool]
            [clojure.string :as str]
            [clojure.data.json :as json]
            [clojure.core.async :as async :refer [go go-loop chan <! >! <!! >!! put! close! timeout]])
  (:import [com.sun.net.httpserver HttpServer HttpHandler HttpExchange]
           [java.net InetSocketAddress]))

;; ============================================================================
;; Strategy Bots State - каждая стратегия как отдельный бот
;; ============================================================================

(defrecord StrategyBot [name description fsm enabled? stats history])

(defn create-bot [strategy]
  (->StrategyBot
   (:name strategy)
   (:description strategy)
   (:fsm strategy)
   (atom false)  ; enabled?
   (atom {:transactions-seen 0
          :opportunities-found 0
          :executions 0
          :successful 0
          :failed 0
          :total-profit 0.0
          :total-gas 0.0})
   (atom [])))  ; history of transitions

(def strategy-bots
  "Карта всех ботов"
  (atom {}))

(defn init-bots! []
  (reset! strategy-bots
          (into {} (for [s (strategies/all-strategies)]
                     [(:name s) (create-bot s)]))))

;; ============================================================================
;; Blockchain Simulation State
;; ============================================================================

(def blockchain-state
  (atom {:block-number 19847523
         :gas-price 45
         :eth-price 3847.52
         :pending-txs []
         :running true}))

(def sse-clients (atom #{}))

;; ============================================================================
;; Event Broadcasting
;; ============================================================================

(defn broadcast-event! [event-type data]
  (let [event-str (str "event: " event-type "\ndata: " (json/write-str data) "\n\n")]
    (doseq [client @sse-clients]
      (try
        (.write client (.getBytes event-str))
        (.flush client)
        (catch Exception _
          (swap! sse-clients disj client))))))

;; ============================================================================
;; FSM Integration - реальная обработка транзакций стратегиями
;; ============================================================================

(defn record-transition! [bot from-state event to-state success? profit]
  (let [transition {:timestamp (System/currentTimeMillis)
                    :from from-state
                    :event event
                    :to to-state
                    :success success?
                    :profit profit}]
    (swap! (:history bot) #(take 50 (conj % transition)))
    (broadcast-event! "fsm-transition" 
                      {:strategy (:name bot)
                       :transition transition})))

(defn try-fsm-transition! [bot event context]
  "Попытка выполнить переход FSM и записать результат"
  (let [fsm (:fsm bot)
        from-state (fsm/current-state fsm)]
    (try
      ;; Устанавливаем контекст если нужно
      (when context
        (fsm/update-context! fsm merge context))
      
      ;; Проверяем можно ли сделать переход
      (when (fsm/can-transition? fsm event)
        (fsm/transition! fsm event)
        (let [to-state (fsm/current-state fsm)]
          (record-transition! bot from-state event to-state true 0)
          {:success true :from from-state :to to-state}))
      
      (catch Exception e
        (record-transition! bot from-state event from-state false 0)
        {:success false :error (.getMessage e)}))))

(defn process-tx-with-strategy! [bot tx]
  "Обработка транзакции конкретной стратегией"
  (when @(:enabled? bot)
    (swap! (:stats bot) update :transactions-seen inc)
    
    (let [fsm (:fsm bot)
          current-state (fsm/current-state fsm)
          strategy-name (:name bot)]
      
      ;; Логика для каждой стратегии
      (case strategy-name
        "sandwich-attack"
        (cond
          ;; В idle - ищем крупные swap
          (and (= current-state :idle)
               (= (:type tx) :swap)
               (> (:value tx) 10))
          (do
            (try-fsm-transition! bot :large-swap-detected {:target-tx tx})
            (swap! (:stats bot) update :opportunities-found inc)
            (broadcast-event! "opportunity" {:strategy strategy-name :tx tx}))
          
          ;; В analyzing - проверяем прибыльность
          (= current-state :analyzing)
          (let [profitable? (> (:value tx) 20)
                ctx {:expected-profit (* (:value tx) 0.003)
                     :gas-price (:gas-price tx)}]
            (fsm/update-context! fsm merge ctx)
            (if profitable?
              (try-fsm-transition! bot :opportunity-found ctx)
              (try-fsm-transition! bot :not-profitable nil)))
          
          ;; В frontrunning - отправляем транзакцию
          (= current-state :frontrunning)
          (when (> (rand) 0.1) ; 90% успех
            (try-fsm-transition! bot :tx-submitted nil)
            (swap! (:stats bot) update :executions inc))
          
          ;; В pending - ждём целевую транзакцию
          (= current-state :pending)
          (when (> (rand) 0.2) ; 80% целевая транзакция прошла
            (try-fsm-transition! bot :target-tx-included nil))
          
          ;; В backrunning - завершаем
          (= current-state :backrunning)
          (let [profit (- (* (:value tx) 0.003) 0.01)]
            (when (try-fsm-transition! bot :tx-submitted nil)
              (swap! (:stats bot) update :successful inc)
              (swap! (:stats bot) update :total-profit + profit)
              (broadcast-event! "execution" 
                                {:strategy strategy-name 
                                 :success true 
                                 :profit profit}))))
        
        "liquidation-bot"
        (cond
          (and (= current-state :monitoring)
               (= (:type tx) :liquidation))
          (do
            (try-fsm-transition! bot :position-found {:health-factor 0.95})
            (swap! (:stats bot) update :opportunities-found inc))
          
          (= current-state :evaluating)
          (let [ctx {:health-factor 0.9 :liquidation-bonus (* (:value tx) 0.05)}]
            (fsm/update-context! fsm merge ctx)
            (try-fsm-transition! bot :critical-hf ctx))
          
          (= current-state :preparing)
          (try-fsm-transition! bot :profitable nil)
          
          (= current-state :executing)
          (let [profit (* (:value tx) 0.05)]
            (when (try-fsm-transition! bot :tx-confirmed nil)
              (swap! (:stats bot) update :successful inc)
              (swap! (:stats bot) update :total-profit + profit)
              (broadcast-event! "execution"
                                {:strategy strategy-name
                                 :success true
                                 :profit profit})))
          
          (#{:success :failed} current-state)
          (try-fsm-transition! bot :continue nil))
        
        "cross-dex-arbitrage"
        (cond
          (and (= current-state :scanning)
               (= (:type tx) :swap)
               (> (:value tx) 5))
          (do
            (try-fsm-transition! bot :price-divergence {:price-dex-a (:value tx)
                                                         :price-dex-b (* (:value tx) 1.01)})
            (swap! (:stats bot) update :opportunities-found inc))
          
          (= current-state :opportunity)
          (try-fsm-transition! bot :execute nil)
          
          (= current-state :buying)
          (try-fsm-transition! bot :buy-confirmed nil)
          
          (= current-state :selling)
          (let [profit (* (:value tx) 0.005)]
            (when (try-fsm-transition! bot :sell-confirmed nil)
              (swap! (:stats bot) update :successful inc)
              (swap! (:stats bot) update :total-profit + profit)))
          
          (#{:settled :error} current-state)
          (try-fsm-transition! bot (if (= current-state :settled) :continue :recover) nil))
        
        ;; Другие стратегии
        nil))))

;; ============================================================================
;; Blockchain Simulation
;; ============================================================================

(defn generate-pending-tx []
  (let [tx-type (rand-nth [:swap :swap :swap :liquidation :transfer])
        protocols {:swap [:uniswap :sushiswap :curve]
                   :liquidation [:aave :compound]
                   :transfer [:erc20]}]
    {:hash (str "0x" (apply str (repeatedly 8 #(rand-nth "0123456789abcdef"))) "...")
     :type tx-type
     :protocol (rand-nth (get protocols tx-type [:unknown]))
     :from (str "0x" (apply str (repeatedly 6 #(rand-nth "0123456789abcdef"))) "...")
     :value (case tx-type
              :swap (+ 0.5 (rand 100))
              :liquidation (+ 5000 (rand 50000))
              :transfer (+ 0.01 (rand 5))
              0)
     :gas-price (+ 30 (rand-int 100))
     :timestamp (System/currentTimeMillis)}))

(defn start-simulation! []
  (init-bots!)
  (reset! blockchain-state (assoc @blockchain-state :running true))
  
  ;; Block producer
  (go-loop [block-num (:block-number @blockchain-state)]
    (when (:running @blockchain-state)
      (let [block {:number block-num
                   :timestamp (System/currentTimeMillis)
                   :gas-used (+ 12000000 (rand-int 3000000))
                   :tx-count (+ 100 (rand-int 150))
                   :base-fee (+ 30 (rand-int 40))}]
        (swap! blockchain-state assoc :block-number block-num)
        (broadcast-event! "block" block))
      (<! (timeout (+ 3000 (rand-int 2000))))
      (recur (inc block-num))))
  
  ;; Transaction generator + strategy processing
  (go-loop []
    (when (:running @blockchain-state)
      (let [tx (generate-pending-tx)]
        (swap! blockchain-state update :pending-txs #(take 20 (conj % tx)))
        (broadcast-event! "transaction" tx)
        
        ;; Process transaction with all enabled strategies
        (doseq [[_ bot] @strategy-bots]
          (process-tx-with-strategy! bot tx)))
      (<! (timeout (+ 300 (rand-int 700))))
      (recur)))
  
  ;; Price updates
  (go-loop []
    (when (:running @blockchain-state)
      (swap! blockchain-state update :eth-price #(+ % (* % (- (rand 0.002) 0.001))))
      (swap! blockchain-state update :gas-price #(max 20 (min 200 (+ % (- (rand-int 10) 5)))))
      (broadcast-event! "price" {:eth (:eth-price @blockchain-state)
                                  :gas (:gas-price @blockchain-state)})
      (<! (timeout 2000))
      (recur)))
  
  ;; Strategy state broadcaster
  (go-loop []
    (when (:running @blockchain-state)
      (doseq [[name bot] @strategy-bots]
        (broadcast-event! "strategy-state"
                          {:name name
                           :enabled @(:enabled? bot)
                           :state (str (fsm/current-state (:fsm bot)))
                           :stats @(:stats bot)}))
      (<! (timeout 1000))
      (recur))))

(defn stop-simulation! []
  (swap! blockchain-state assoc :running false))

;; ============================================================================
;; Strategy Control API
;; ============================================================================

(defn enable-strategy! [name]
  (when-let [bot (get @strategy-bots name)]
    (reset! (:enabled? bot) true)
    (fsm/reset-fsm! (:fsm bot))
    (broadcast-event! "strategy-enabled" {:name name})
    true))

(defn disable-strategy! [name]
  (when-let [bot (get @strategy-bots name)]
    (reset! (:enabled? bot) false)
    (broadcast-event! "strategy-disabled" {:name name})
    true))

(defn reset-strategy! [name]
  (when-let [bot (get @strategy-bots name)]
    (fsm/reset-fsm! (:fsm bot))
    (reset! (:stats bot) {:transactions-seen 0
                          :opportunities-found 0
                          :executions 0
                          :successful 0
                          :failed 0
                          :total-profit 0.0
                          :total-gas 0.0})
    (reset! (:history bot) [])
    (broadcast-event! "strategy-reset" {:name name})
    true))

(defn get-strategy-data [name]
  (when-let [bot (get @strategy-bots name)]
    {:name name
     :description (:description bot)
     :enabled @(:enabled? bot)
     :current-state (str (fsm/current-state (:fsm bot)))
     :stats @(:stats bot)
     :history (take 20 @(:history bot))
     :states (vec (fsm/get-states (:fsm bot)))
     :terminal-states (vec (fsm/terminal-states (:fsm bot)))}))

;; ============================================================================
;; HTML Templates
;; ============================================================================

(def dashboard-css "
:root {
  --bg: #0f0f14;
  --bg-card: #16161d;
  --bg-hover: #1e1e28;
  --border: #2a2a3a;
  --text: #e4e4ed;
  --text-dim: #6b6b80;
  --green: #22c55e;
  --green-bg: rgba(34, 197, 94, 0.15);
  --red: #ef4444;
  --red-bg: rgba(239, 68, 68, 0.15);
  --blue: #3b82f6;
  --blue-bg: rgba(59, 130, 246, 0.15);
  --purple: #a855f7;
  --yellow: #eab308;
  --cyan: #06b6d4;
}

* { box-sizing: border-box; margin: 0; padding: 0; }

body {
  font-family: 'JetBrains Mono', 'SF Mono', monospace;
  background: var(--bg);
  color: var(--text);
  line-height: 1.5;
}

.app {
  display: grid;
  grid-template-columns: 300px 1fr 350px;
  grid-template-rows: auto 1fr;
  min-height: 100vh;
  gap: 1px;
  background: var(--border);
}

@media (max-width: 1400px) {
  .app { grid-template-columns: 250px 1fr 300px; }
}

/* Header */
.header {
  grid-column: 1 / -1;
  background: var(--bg-card);
  padding: 1rem 1.5rem;
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.logo {
  display: flex;
  align-items: center;
  gap: 1rem;
}

.logo h1 {
  font-size: 1.3rem;
  background: linear-gradient(90deg, var(--cyan), var(--purple));
  -webkit-background-clip: text;
  -webkit-text-fill-color: transparent;
}

.live-badge {
  display: flex;
  align-items: center;
  gap: 0.5rem;
  padding: 0.25rem 0.75rem;
  background: var(--green-bg);
  border: 1px solid var(--green);
  border-radius: 20px;
  font-size: 0.75rem;
  color: var(--green);
}

.live-dot {
  width: 8px;
  height: 8px;
  background: var(--green);
  border-radius: 50%;
  animation: pulse 2s infinite;
}

@keyframes pulse {
  0%, 100% { opacity: 1; box-shadow: 0 0 0 0 rgba(34, 197, 94, 0.5); }
  50% { opacity: 0.8; box-shadow: 0 0 0 8px rgba(34, 197, 94, 0); }
}

.metrics {
  display: flex;
  gap: 2rem;
}

.metric {
  text-align: right;
}

.metric-label {
  font-size: 0.65rem;
  color: var(--text-dim);
  text-transform: uppercase;
  letter-spacing: 0.05em;
}

.metric-value {
  font-size: 1.1rem;
  font-weight: 600;
}

.metric-value.green { color: var(--green); }
.metric-value.red { color: var(--red); }
.metric-value.blue { color: var(--blue); }

/* Sidebar - Strategies */
.sidebar {
  background: var(--bg-card);
  padding: 1rem;
  overflow-y: auto;
}

.sidebar-title {
  font-size: 0.75rem;
  color: var(--text-dim);
  text-transform: uppercase;
  letter-spacing: 0.1em;
  margin-bottom: 1rem;
  padding-bottom: 0.5rem;
  border-bottom: 1px solid var(--border);
}

.strategy-card {
  background: var(--bg);
  border: 1px solid var(--border);
  border-radius: 8px;
  padding: 1rem;
  margin-bottom: 0.75rem;
  cursor: pointer;
  transition: all 0.2s;
}

.strategy-card:hover {
  border-color: var(--cyan);
  background: var(--bg-hover);
}

.strategy-card.active {
  border-color: var(--green);
  background: var(--green-bg);
}

.strategy-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 0.75rem;
}

.strategy-name {
  font-size: 0.9rem;
  font-weight: 600;
  color: var(--cyan);
}

.strategy-toggle {
  position: relative;
  width: 40px;
  height: 20px;
  background: var(--border);
  border-radius: 10px;
  cursor: pointer;
  transition: background 0.2s;
}

.strategy-toggle.on {
  background: var(--green);
}

.strategy-toggle::after {
  content: '';
  position: absolute;
  width: 16px;
  height: 16px;
  background: white;
  border-radius: 50%;
  top: 2px;
  left: 2px;
  transition: transform 0.2s;
}

.strategy-toggle.on::after {
  transform: translateX(20px);
}

.strategy-state {
  display: inline-block;
  padding: 0.2rem 0.5rem;
  background: var(--blue-bg);
  color: var(--blue);
  border-radius: 4px;
  font-size: 0.7rem;
  margin-bottom: 0.5rem;
}

.strategy-state.terminal {
  background: var(--purple);
  color: white;
}

.strategy-stats {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0.5rem;
  font-size: 0.75rem;
}

.strategy-stat {
  display: flex;
  justify-content: space-between;
}

.strategy-stat-label { color: var(--text-dim); }
.strategy-stat-value { font-weight: 600; }
.strategy-stat-value.profit { color: var(--green); }

/* Main Content */
.main {
  background: var(--bg-card);
  padding: 1rem;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 1rem;
}

.panel {
  background: var(--bg);
  border: 1px solid var(--border);
  border-radius: 8px;
  overflow: hidden;
}

.panel-header {
  padding: 0.75rem 1rem;
  border-bottom: 1px solid var(--border);
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.panel-title {
  font-size: 0.8rem;
  color: var(--text-dim);
  display: flex;
  align-items: center;
  gap: 0.5rem;
}

.panel-badge {
  background: var(--blue-bg);
  color: var(--blue);
  padding: 0.15rem 0.4rem;
  border-radius: 4px;
  font-size: 0.7rem;
}

.panel-content {
  padding: 0.5rem;
  max-height: 250px;
  overflow-y: auto;
}

/* Transaction Items */
.tx-item {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  padding: 0.6rem;
  border-radius: 6px;
  margin-bottom: 0.4rem;
  background: var(--bg-card);
  animation: slideIn 0.3s ease;
}

@keyframes slideIn {
  from { opacity: 0; transform: translateY(-10px); }
  to { opacity: 1; transform: translateY(0); }
}

.tx-type {
  font-size: 0.65rem;
  font-weight: 600;
  padding: 0.2rem 0.4rem;
  border-radius: 3px;
  min-width: 70px;
  text-align: center;
  text-transform: uppercase;
}

.tx-type.swap { background: var(--blue-bg); color: var(--blue); }
.tx-type.liquidation { background: var(--purple); color: white; }
.tx-type.transfer { background: var(--border); color: var(--text-dim); }

.tx-info { flex: 1; }
.tx-hash { font-size: 0.75rem; color: var(--cyan); }
.tx-protocol { font-size: 0.65rem; color: var(--text-dim); }
.tx-value { font-size: 0.85rem; font-weight: 600; }

/* FSM Transitions */
.fsm-item {
  display: flex;
  align-items: center;
  gap: 0.5rem;
  padding: 0.5rem;
  background: var(--bg-card);
  border-radius: 6px;
  margin-bottom: 0.4rem;
  font-size: 0.75rem;
  animation: slideIn 0.3s ease;
}

.fsm-strategy {
  color: var(--cyan);
  min-width: 100px;
}

.fsm-from { color: var(--yellow); }
.fsm-event { color: var(--purple); }
.fsm-to { color: var(--green); }
.fsm-arrow { color: var(--text-dim); }

/* Executions */
.exec-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 0.6rem;
  border-radius: 6px;
  margin-bottom: 0.4rem;
  animation: slideIn 0.3s ease;
}

.exec-item.success {
  background: var(--green-bg);
  border-left: 3px solid var(--green);
}

.exec-item.failed {
  background: var(--red-bg);
  border-left: 3px solid var(--red);
}

.exec-strategy { font-weight: 600; }
.exec-profit { font-weight: 600; }
.exec-profit.positive { color: var(--green); }
.exec-profit.negative { color: var(--red); }

/* Right Panel */
.right-panel {
  background: var(--bg-card);
  padding: 1rem;
  overflow-y: auto;
}

.block-info {
  background: var(--bg);
  border: 1px solid var(--border);
  border-radius: 8px;
  padding: 1rem;
  margin-bottom: 1rem;
}

.block-title {
  font-size: 0.75rem;
  color: var(--text-dim);
  margin-bottom: 0.75rem;
}

.block-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0.75rem;
}

.block-stat {
  text-align: center;
  padding: 0.5rem;
  background: var(--bg-card);
  border-radius: 6px;
}

.block-value {
  font-size: 1.1rem;
  font-weight: 600;
  color: var(--cyan);
}

.block-label {
  font-size: 0.6rem;
  color: var(--text-dim);
  text-transform: uppercase;
}

/* Strategy Detail Modal */
.modal {
  display: none;
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  bottom: 0;
  background: rgba(0,0,0,0.8);
  z-index: 1000;
  align-items: center;
  justify-content: center;
}

.modal.open { display: flex; }

.modal-content {
  background: var(--bg-card);
  border: 1px solid var(--border);
  border-radius: 12px;
  width: 90%;
  max-width: 1000px;
  max-height: 90vh;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.modal-header {
  padding: 1.5rem;
  border-bottom: 1px solid var(--border);
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.modal-title {
  font-size: 1.2rem;
  color: var(--cyan);
}

.modal-close {
  background: none;
  border: none;
  color: var(--text-dim);
  font-size: 1.5rem;
  cursor: pointer;
}

.modal-close:hover { color: var(--text); }

.modal-body {
  padding: 1.5rem;
  overflow-y: auto;
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 1.5rem;
}

.detail-section {
  background: var(--bg);
  border: 1px solid var(--border);
  border-radius: 8px;
  padding: 1rem;
}

.detail-title {
  font-size: 0.8rem;
  color: var(--text-dim);
  margin-bottom: 1rem;
  padding-bottom: 0.5rem;
  border-bottom: 1px solid var(--border);
}

.stats-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 1rem;
}

.stat-box {
  text-align: center;
  padding: 1rem;
  background: var(--bg-card);
  border-radius: 8px;
}

.stat-value {
  font-size: 1.5rem;
  font-weight: bold;
}

.stat-label {
  font-size: 0.7rem;
  color: var(--text-dim);
  margin-top: 0.25rem;
}

.history-list {
  max-height: 300px;
  overflow-y: auto;
}

.history-item {
  padding: 0.5rem;
  border-bottom: 1px solid var(--border);
  font-size: 0.75rem;
}

.graph-container {
  grid-column: span 2;
  min-height: 300px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.graph-container svg {
  max-width: 100%;
  max-height: 300px;
}
")

(def dashboard-js "
let totalProfit = 0;
let selectedStrategy = null;

function formatNum(n, d=2) {
  return n.toLocaleString('en-US', {minimumFractionDigits: d, maximumFractionDigits: d});
}

// Strategy Cards
function updateStrategyCard(data) {
  const card = document.querySelector(`[data-strategy='${data.name}']`);
  if (!card) return;
  
  const toggle = card.querySelector('.strategy-toggle');
  const state = card.querySelector('.strategy-state');
  const profit = card.querySelector('.profit-value');
  const opps = card.querySelector('.opps-value');
  
  toggle.className = 'strategy-toggle' + (data.enabled ? ' on' : '');
  state.textContent = data.state;
  state.className = 'strategy-state' + (data.stats.successful > 0 ? '' : '');
  profit.textContent = formatNum(data.stats.total_profit || data.stats.totalProfit || 0);
  opps.textContent = data.stats.opportunities_found || data.stats.opportunitiesFound || 0;
}

// Toggle Strategy
async function toggleStrategy(name) {
  const card = document.querySelector(`[data-strategy='${name}']`);
  const toggle = card.querySelector('.strategy-toggle');
  const isOn = toggle.classList.contains('on');
  
  await fetch(`/api/strategy/${name}/${isOn ? 'disable' : 'enable'}`, { method: 'POST' });
}

// Open Strategy Detail
async function openStrategyDetail(name) {
  selectedStrategy = name;
  const modal = document.getElementById('strategy-modal');
  modal.classList.add('open');
  
  const res = await fetch(`/api/strategy/${name}`);
  const data = await res.json();
  
  document.getElementById('modal-title').textContent = '📊 ' + name;
  document.getElementById('detail-state').textContent = data.current_state || data.currentState;
  document.getElementById('detail-enabled').textContent = data.enabled ? 'ACTIVE' : 'INACTIVE';
  document.getElementById('detail-enabled').style.color = data.enabled ? 'var(--green)' : 'var(--red)';
  
  const stats = data.stats;
  document.getElementById('stat-txs').textContent = stats.transactions_seen || stats.transactionsSeen || 0;
  document.getElementById('stat-opps').textContent = stats.opportunities_found || stats.opportunitiesFound || 0;
  document.getElementById('stat-execs').textContent = stats.executions || 0;
  document.getElementById('stat-success').textContent = stats.successful || 0;
  document.getElementById('stat-failed').textContent = stats.failed || 0;
  document.getElementById('stat-profit').textContent = formatNum(stats.total_profit || stats.totalProfit || 0) + ' ETH';
  document.getElementById('stat-profit').style.color = (stats.total_profit || stats.totalProfit || 0) >= 0 ? 'var(--green)' : 'var(--red)';
  
  // History
  const historyList = document.getElementById('history-list');
  historyList.innerHTML = '';
  (data.history || []).forEach(h => {
    const item = document.createElement('div');
    item.className = 'history-item';
    item.innerHTML = `<span style='color:var(--yellow)'>${h.from}</span> → 
      <span style='color:var(--purple)'>${h.event}</span> → 
      <span style='color:var(--green)'>${h.to}</span>`;
    historyList.appendChild(item);
  });
  
  // Load graph
  loadStrategyGraph(name);
}

async function loadStrategyGraph(name) {
  const container = document.getElementById('graph-container');
  try {
    const res = await fetch(`/api/dot/${name}`);
    const dot = await res.text();
    const viz = await Viz.instance();
    const svg = viz.renderSVGElement(dot);
    container.innerHTML = '';
    container.appendChild(svg);
  } catch (e) {
    container.innerHTML = '<p style=\"color:var(--text-dim)\">Graph loading...</p>';
  }
}

function closeModal() {
  document.getElementById('strategy-modal').classList.remove('open');
  selectedStrategy = null;
}

// Add items to lists
function addTransaction(tx) {
  const list = document.getElementById('tx-list');
  const item = document.createElement('div');
  item.className = 'tx-item';
  item.innerHTML = `
    <span class='tx-type ${tx.type}'>${tx.type}</span>
    <div class='tx-info'>
      <div class='tx-hash'>${tx.hash}</div>
      <div class='tx-protocol'>${tx.protocol} • ${tx.gas_price || tx.gasPrice}gwei</div>
    </div>
    <div class='tx-value'>${formatNum(tx.value)} ${tx.type === 'liquidation' ? 'USD' : 'ETH'}</div>
  `;
  list.insertBefore(item, list.firstChild);
  if (list.children.length > 15) list.removeChild(list.lastChild);
  document.getElementById('tx-count').textContent = list.children.length;
}

function addFsmTransition(data) {
  const list = document.getElementById('fsm-list');
  const t = data.transition;
  const item = document.createElement('div');
  item.className = 'fsm-item';
  item.innerHTML = `
    <span class='fsm-strategy'>${data.strategy}</span>
    <span class='fsm-from'>${t.from}</span>
    <span class='fsm-arrow'>→</span>
    <span class='fsm-event'>${t.event}</span>
    <span class='fsm-arrow'>→</span>
    <span class='fsm-to'>${t.to}</span>
  `;
  list.insertBefore(item, list.firstChild);
  if (list.children.length > 20) list.removeChild(list.lastChild);
  document.getElementById('fsm-count').textContent = list.children.length;
}

function addExecution(data) {
  const list = document.getElementById('exec-list');
  const item = document.createElement('div');
  item.className = 'exec-item ' + (data.success ? 'success' : 'failed');
  item.innerHTML = `
    <span class='exec-strategy'>${data.success ? '✅' : '❌'} ${data.strategy}</span>
    <span class='exec-profit ${data.profit >= 0 ? 'positive' : 'negative'}'>
      ${data.profit >= 0 ? '+' : ''}${formatNum(data.profit)} ETH
    </span>
  `;
  list.insertBefore(item, list.firstChild);
  if (list.children.length > 10) list.removeChild(list.lastChild);
  
  totalProfit += data.profit;
  const el = document.getElementById('total-profit');
  el.textContent = formatNum(totalProfit);
  el.className = 'metric-value ' + (totalProfit >= 0 ? 'green' : 'red');
}

function updateBlock(block) {
  document.getElementById('block-num').textContent = block.number.toLocaleString();
  document.getElementById('block-txs').textContent = block.tx_count || block.txCount;
  document.getElementById('block-gas').textContent = formatNum((block.gas_used || block.gasUsed) / 1e6, 1) + 'M';
  document.getElementById('base-fee').textContent = (block.base_fee || block.baseFee) + ' gwei';
}

function updatePrices(data) {
  document.getElementById('eth-price').textContent = '$' + formatNum(data.eth);
  document.getElementById('gas-price').textContent = Math.round(data.gas) + ' gwei';
}

// SSE Connection
function connectSSE() {
  const es = new EventSource('/events');
  
  es.addEventListener('transaction', e => addTransaction(JSON.parse(e.data)));
  es.addEventListener('fsm-transition', e => addFsmTransition(JSON.parse(e.data)));
  es.addEventListener('execution', e => addExecution(JSON.parse(e.data)));
  es.addEventListener('block', e => updateBlock(JSON.parse(e.data)));
  es.addEventListener('price', e => updatePrices(JSON.parse(e.data)));
  es.addEventListener('strategy-state', e => updateStrategyCard(JSON.parse(e.data)));
  
  es.onerror = () => setTimeout(connectSSE, 2000);
}

document.addEventListener('DOMContentLoaded', connectSSE);
")

(defn strategy-card-html [bot]
  (let [stats @(:stats bot)
        enabled? @(:enabled? bot)
        state (fsm/current-state (:fsm bot))]
    (str "
    <div class='strategy-card" (when enabled? " active") "' data-strategy='" (:name bot) "' onclick='openStrategyDetail(\"" (:name bot) "\")'>
      <div class='strategy-header'>
        <span class='strategy-name'>" (:name bot) "</span>
        <div class='strategy-toggle" (when enabled? " on") "' onclick='event.stopPropagation(); toggleStrategy(\"" (:name bot) "\")'></div>
      </div>
      <div class='strategy-state'>" state "</div>
      <div class='strategy-stats'>
        <div class='strategy-stat'>
          <span class='strategy-stat-label'>Profit</span>
          <span class='strategy-stat-value profit profit-value'>" (format "%.2f" (:total-profit stats)) "</span>
        </div>
        <div class='strategy-stat'>
          <span class='strategy-stat-label'>Opps</span>
          <span class='strategy-stat-value opps-value'>" (:opportunities-found stats) "</span>
        </div>
      </div>
    </div>")))

(defn dashboard-html []
  (str "<!DOCTYPE html>
<html>
<head>
  <meta charset='UTF-8'>
  <title>MEV Bot - Live Dashboard</title>
  <link href='https://fonts.googleapis.com/css2?family=JetBrains+Mono:wght@400;600&display=swap' rel='stylesheet'>
  <script src='https://unpkg.com/@viz-js/viz@3.2.4/lib/viz-standalone.js'></script>
  <style>" dashboard-css "</style>
</head>
<body>
<div class='app'>
  <div class='header'>
    <div class='logo'>
      <h1>⚡ MEV Bot</h1>
      <div class='live-badge'><div class='live-dot'></div>LIVE</div>
    </div>
    <div class='metrics'>
      <div class='metric'>
        <div class='metric-label'>ETH</div>
        <div class='metric-value blue' id='eth-price'>$3,847</div>
      </div>
      <div class='metric'>
        <div class='metric-label'>Gas</div>
        <div class='metric-value' id='gas-price'>45 gwei</div>
      </div>
      <div class='metric'>
        <div class='metric-label'>Total Profit</div>
        <div class='metric-value green' id='total-profit'>0.00</div>
      </div>
    </div>
  </div>
  
  <div class='sidebar'>
    <div class='sidebar-title'>🤖 Strategies</div>
    " (str/join "\n" (map strategy-card-html (vals @strategy-bots))) "
  </div>
  
  <div class='main'>
    <div class='panel'>
      <div class='panel-header'>
        <span class='panel-title'>📨 Mempool</span>
        <span class='panel-badge' id='tx-count'>0</span>
      </div>
      <div class='panel-content' id='tx-list'></div>
    </div>
    
    <div class='panel'>
      <div class='panel-header'>
        <span class='panel-title'>🔄 FSM Transitions</span>
        <span class='panel-badge' id='fsm-count'>0</span>
      </div>
      <div class='panel-content' id='fsm-list'></div>
    </div>
    
    <div class='panel'>
      <div class='panel-header'>
        <span class='panel-title'>⚡ Executions</span>
      </div>
      <div class='panel-content' id='exec-list'></div>
    </div>
  </div>
  
  <div class='right-panel'>
    <div class='block-info'>
      <div class='block-title'>📦 Latest Block</div>
      <div class='block-grid'>
        <div class='block-stat'>
          <div class='block-value' id='block-num'>19847523</div>
          <div class='block-label'>Block</div>
        </div>
        <div class='block-stat'>
          <div class='block-value' id='block-txs'>0</div>
          <div class='block-label'>TXs</div>
        </div>
        <div class='block-stat'>
          <div class='block-value' id='block-gas'>0M</div>
          <div class='block-label'>Gas Used</div>
        </div>
        <div class='block-stat'>
          <div class='block-value' id='base-fee'>0</div>
          <div class='block-label'>Base Fee</div>
        </div>
      </div>
    </div>
    
    <div class='sidebar-title' style='margin-top:1rem'>📊 Quick Stats</div>
    <p style='color:var(--text-dim);font-size:0.8rem'>
      Enable strategies using toggles on the left. Click on a strategy card to see detailed statistics and FSM graph.
    </p>
  </div>
</div>

<!-- Strategy Detail Modal -->
<div class='modal' id='strategy-modal'>
  <div class='modal-content'>
    <div class='modal-header'>
      <h2 class='modal-title' id='modal-title'>Strategy</h2>
      <button class='modal-close' onclick='closeModal()'>×</button>
    </div>
    <div class='modal-body'>
      <div class='detail-section'>
        <div class='detail-title'>Status</div>
        <p><strong>State:</strong> <span id='detail-state'>-</span></p>
        <p><strong>Status:</strong> <span id='detail-enabled'>-</span></p>
      </div>
      
      <div class='detail-section'>
        <div class='detail-title'>Statistics</div>
        <div class='stats-grid'>
          <div class='stat-box'>
            <div class='stat-value' id='stat-txs'>0</div>
            <div class='stat-label'>TXs Seen</div>
          </div>
          <div class='stat-box'>
            <div class='stat-value' id='stat-opps'>0</div>
            <div class='stat-label'>Opportunities</div>
          </div>
          <div class='stat-box'>
            <div class='stat-value' id='stat-execs'>0</div>
            <div class='stat-label'>Executions</div>
          </div>
          <div class='stat-box'>
            <div class='stat-value' style='color:var(--green)' id='stat-success'>0</div>
            <div class='stat-label'>Successful</div>
          </div>
          <div class='stat-box'>
            <div class='stat-value' style='color:var(--red)' id='stat-failed'>0</div>
            <div class='stat-label'>Failed</div>
          </div>
          <div class='stat-box'>
            <div class='stat-value' id='stat-profit'>0 ETH</div>
            <div class='stat-label'>Profit</div>
          </div>
        </div>
      </div>
      
      <div class='detail-section'>
        <div class='detail-title'>Transition History</div>
        <div class='history-list' id='history-list'></div>
      </div>
      
      <div class='detail-section'>
        <div class='detail-title'>FSM Graph</div>
        <div class='graph-container' id='graph-container'>Loading...</div>
      </div>
    </div>
  </div>
</div>

<script>" dashboard-js "</script>
</body>
</html>"))

;; ============================================================================
;; HTTP Handler
;; ============================================================================

(defn handle-sse [exchange]
  (let [headers (.getResponseHeaders exchange)]
    (.set headers "Content-Type" "text/event-stream")
    (.set headers "Cache-Control" "no-cache")
    (.set headers "Connection" "keep-alive")
    (.set headers "Access-Control-Allow-Origin" "*")
    (.sendResponseHeaders exchange 200 0)
    (let [os (.getResponseBody exchange)]
      (swap! sse-clients conj os)
      (.write os (.getBytes "event: connected\ndata: {}\n\n"))
      (.flush os))))

(defn send-response [exchange status content-type body]
  (let [bytes (.getBytes (str body) "UTF-8")]
    (doto (.getResponseHeaders exchange)
      (.set "Content-Type" (str content-type "; charset=utf-8"))
      (.set "Access-Control-Allow-Origin" "*"))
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
            (= path "/")
            (send-response exchange 200 "text/html" (dashboard-html))
            
            (= path "/events")
            (handle-sse exchange)
            
            ;; API: Enable strategy (POST must come first!)
            (and (= method "POST") (str/ends-with? path "/enable"))
            (let [name (second (re-find #"/api/strategy/([^/]+)/enable" path))]
              (println "API: Enable" name)
              (enable-strategy! name)
              (send-response exchange 200 "application/json" "{\"ok\":true}"))
            
            ;; API: Disable strategy
            (and (= method "POST") (str/ends-with? path "/disable"))
            (let [name (second (re-find #"/api/strategy/([^/]+)/disable" path))]
              (println "API: Disable" name)
              (disable-strategy! name)
              (send-response exchange 200 "application/json" "{\"ok\":true}"))
            
            ;; API: Reset strategy
            (and (= method "POST") (str/ends-with? path "/reset"))
            (let [name (second (re-find #"/api/strategy/([^/]+)/reset" path))]
              (println "API: Reset" name)
              (reset-strategy! name)
              (send-response exchange 200 "application/json" "{\"ok\":true}"))
            
            ;; API: Get strategy data (GET comes after POST routes)
            (and (= method "GET") (str/starts-with? path "/api/strategy/"))
            (let [name (subs path 14)] ; Strip "/api/strategy/"
              (println "API: Get strategy" name)
              (if-let [data (get-strategy-data name)]
                (send-response exchange 200 "application/json" (json/write-str data))
                (send-response exchange 404 "application/json" "{\"error\":\"not found\"}")))
            
            ;; API: DOT graph
            (str/starts-with? path "/api/dot/")
            (let [name (subs path 9)
                  bot (get @strategy-bots name)]
              (if bot
                (send-response exchange 200 "text/plain"
                               (dot/fsm->dot (:fsm bot) {:title name}))
                (send-response exchange 404 "text/plain" "digraph{}")))
            
            :else
            (send-response exchange 404 "text/plain" "Not Found"))
          
          (catch Exception e
            (.printStackTrace e)
            (send-response exchange 500 "text/plain" (str "Error: " (.getMessage e)))))))))

;; ============================================================================
;; Server
;; ============================================================================

(defn start-dashboard! [& {:keys [port] :or {port 8080}}]
  (start-simulation!)
  (let [server (HttpServer/create (InetSocketAddress. port) 0)]
    (.createContext server "/" (create-handler))
    (.setExecutor server nil)
    (.start server)
    (println)
    (println "╔═══════════════════════════════════════════════════════════════════╗")
    (println "║  ⚡ MEV Bot Dashboard - LIVE                                      ║")
    (println (str "║  🌐 http://localhost:" port (apply str (repeat (- 50 (count (str port))) " ")) "║"))
    (println "║                                                                   ║")
    (println "║  Features:                                                        ║")
    (println "║  • Toggle strategies ON/OFF                                       ║")
    (println "║  • Real-time FSM state transitions                                ║")
    (println "║  • Click strategy for detailed stats & graph                      ║")
    (println "║  • Live mempool simulation                                        ║")
    (println "║                                                                   ║")
    (println "║  Press Ctrl+C to stop                                             ║")
    (println "╚═══════════════════════════════════════════════════════════════════╝")
    (println)
    server))

(defn -main [& args]
  (let [port (if (seq args) (Integer/parseInt (first args)) 8080)]
    (start-dashboard! :port port)
    (Thread/sleep Long/MAX_VALUE)))
