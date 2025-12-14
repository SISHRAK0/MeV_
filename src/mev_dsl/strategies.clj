(ns mev-dsl.strategies
  "Примеры MEV-стратегий, реализованных с помощью eDSL.
   
   Демонстрирует использование:
   - Декларативного DSL для описания стратегий
   - Fluent API с threading macros
   - Функций высшего порядка для guards и actions"
  (:require [mev-dsl.dsl :as dsl]
            [mev-dsl.fsm :as fsm]
            [mev-dsl.dot :as dot]))

;; ============================================================================
;; Sandwich Attack Strategy
;; ============================================================================
;; 
;; Sandwich атака - классическая MEV стратегия:
;; 1. Обнаружение крупного swap в mempool
;; 2. Front-run: покупка токена до целевой транзакции
;; 3. Ожидание включения целевой транзакции
;; 4. Back-run: продажа токена после целевой транзакции
;; 5. Получение прибыли от разницы цен

(def min-profit-threshold 0.01) ; ETH

(defn profitable?
  "Guard: проверяет, что ожидаемая прибыль выше порога"
  [ctx]
  (> (get ctx :expected-profit 0) min-profit-threshold))

(defn has-frontrun-tx?
  "Guard: проверяет наличие frontrun транзакции"
  [ctx]
  (some? (:frontrun-tx ctx)))

(defn calculate-profit
  "Action: рассчитывает итоговую прибыль"
  [ctx]
  (let [bought-price (get ctx :bought-at 0)
        sold-price (get ctx :sold-at 0)
        amount (get ctx :amount 0)
        gas-spent (get ctx :total-gas 0)]
    (assoc ctx :realized-profit 
           (- (* amount (- sold-price bought-price)) gas-spent))))

(defn record-frontrun
  "Action: записывает данные frontrun транзакции"
  [ctx]
  (-> ctx
      (assoc :frontrun-tx {:hash (str "0x" (System/currentTimeMillis))
                           :timestamp (System/currentTimeMillis)})
      (update :total-gas (fnil + 0) (get ctx :gas-price 50))))

(defn record-backrun
  "Action: записывает данные backrun транзакции"
  [ctx]
  (-> ctx
      (assoc :backrun-tx {:hash (str "0x" (System/currentTimeMillis))
                          :timestamp (System/currentTimeMillis)})
      (update :total-gas (fnil + 0) (get ctx :gas-price 50))
      calculate-profit))

(dsl/defstrategy sandwich-attack
  "Sandwich attack для DEX swaps на Uniswap/Sushiswap"
  
  :states [:idle :analyzing :frontrunning :pending :backrunning :success :failed :cancelled]
  :initial :idle
  :context {:expected-profit 0
            :realized-profit 0
            :total-gas 0
            :target-tx nil}
  
  :transitions
  [;; Обнаружение возможности
   [:idle        :large-swap-detected   :analyzing]
   [:analyzing   :opportunity-found     :frontrunning  :when profitable?]
   [:analyzing   :not-profitable        :idle]
   [:analyzing   :timeout               :idle]
   
   ;; Выполнение front-run
   [:frontrunning :tx-submitted         :pending       :do record-frontrun]
   [:frontrunning :submission-failed    :failed]
   
   ;; Ожидание целевой транзакции
   [:pending     :target-tx-included    :backrunning]
   [:pending     :target-tx-failed      :failed]
   [:pending     :frontrun-reverted     :failed]
   [:pending     :timeout               :cancelled]
   
   ;; Выполнение back-run
   [:backrunning :tx-submitted          :success       :do record-backrun]
   [:backrunning :submission-failed     :failed]
   [:backrunning :slippage-exceeded     :failed]]
  
  :ignored
  [[:idle :small-swap]
   [:idle :irrelevant-protocol]
   [:success :any-event]
   [:failed :any-event]]
  
  :impossible
  [[:failed :profit "Невозможно получить прибыль после сбоя"]
   [:cancelled :continue "Нельзя продолжить отменённую операцию"]
   [:success :frontrun "Нельзя делать frontrun после успеха"]
   [:idle :backrun "Нельзя делать backrun без frontrun"]])

;; ============================================================================
;; Liquidation Bot Strategy
;; ============================================================================
;;
;; Ликвидационный бот для протоколов кредитования (Aave, Compound):
;; 1. Мониторинг позиций с низким health factor
;; 2. Расчёт прибыльности ликвидации
;; 3. Выполнение ликвидации
;; 4. Получение ликвидационного бонуса

(defn health-factor-critical?
  "Guard: health factor ниже 1.0"
  [ctx]
  (< (get ctx :health-factor 2.0) 1.0))

(defn liquidation-profitable?
  "Guard: ликвидация прибыльна с учётом газа"
  [ctx]
  (let [bonus (get ctx :liquidation-bonus 0)
        gas-cost (get ctx :estimated-gas-cost 0)]
    (> bonus (* 1.5 gas-cost))))

(defn record-liquidation
  "Action: записать результат ликвидации"
  [ctx]
  (-> ctx
      (assoc :liquidated-at (System/currentTimeMillis))
      (update :total-liquidations (fnil inc 0))
      (update :total-profit + (- (get ctx :liquidation-bonus 0)
                                  (get ctx :gas-spent 0)))))

(dsl/defstrategy-> liquidation-bot
  (dsl/with-description "Бот ликвидации для Aave/Compound")
  (dsl/with-states :monitoring :evaluating :preparing :executing :success :failed)
  (dsl/with-initial :monitoring)
  (dsl/with-context {:total-profit 0
                     :total-liquidations 0
                     :health-factor 2.0})
  
  ;; Мониторинг позиций
  (dsl/on :monitoring :position-found :evaluating)
  (dsl/on :monitoring :block-update :monitoring)
  
  ;; Оценка позиции
  (dsl/on :evaluating :critical-hf :preparing 
          :when health-factor-critical?)
  (dsl/on :evaluating :safe-position :monitoring)
  (dsl/on :evaluating :already-liquidated :monitoring)
  
  ;; Подготовка транзакции
  (dsl/on :preparing :profitable :executing 
          :when liquidation-profitable?)
  (dsl/on :preparing :not-profitable :monitoring)
  (dsl/on :preparing :flash-loan-ready :executing)
  
  ;; Выполнение
  (dsl/on :executing :tx-confirmed :success 
          :do record-liquidation)
  (dsl/on :executing :tx-reverted :failed)
  (dsl/on :executing :frontrun-detected :failed)
  
  ;; Возврат к мониторингу
  (dsl/on :success :continue :monitoring)
  (dsl/on :failed :retry :monitoring)
  
  ;; Игнорируемые переходы
  (dsl/ignore :monitoring :small-position)
  (dsl/ignore :monitoring :whitelisted-address)
  
  ;; Невозможные переходы
  (dsl/forbid :executing :new-position "Нельзя начать новую ликвидацию во время выполнения")
  (dsl/forbid :monitoring :tx-confirmed "Нет активной транзакции"))

;; ============================================================================
;; JIT Liquidity Strategy
;; ============================================================================
;;
;; Just-In-Time Liquidity - предоставление ликвидности непосредственно
;; перед крупным swap для получения комиссий

(dsl/defstrategy jit-liquidity
  "JIT Liquidity для получения комиссий на DEX"
  
  :states [:watching :detected :adding :active :removing :complete :aborted]
  :initial :watching
  :context {:lp-tokens 0
            :fees-earned 0
            :position-value 0}
  
  :transitions
  [[:watching   :large-swap-pending    :detected]
   [:detected   :pool-selected         :adding      :when profitable?]
   [:detected   :not-profitable        :watching]
   [:adding     :liquidity-added       :active]
   [:adding     :tx-failed             :aborted]
   [:active     :target-swap-executed  :removing]
   [:active     :timeout               :removing]
   [:removing   :liquidity-removed     :complete]
   [:removing   :removal-failed        :aborted]
   [:complete   :reset                 :watching]
   [:aborted    :reset                 :watching]]
  
  :ignored
  [[:watching :small-swap]
   [:complete :swap-detected]
   [:aborted :swap-detected]]
  
  :impossible
  [[:watching :remove-liquidity "Нет активной позиции"]
   [:adding :remove-liquidity "Ликвидность ещё не добавлена"]])

;; ============================================================================
;; Arbitrage Strategy
;; ============================================================================

(defn price-diff-profitable?
  "Guard: разница цен достаточна для арбитража"
  [ctx]
  (let [price-a (get ctx :price-dex-a 0)
        price-b (get ctx :price-dex-b 0)
        diff (abs (- price-a price-b))]
    (> (/ diff (max price-a price-b 1)) 0.005))) ; 0.5% минимум

(defn record-arb
  "Action: записать результат арбитража"
  [ctx]
  (let [profit (- (get ctx :sell-amount 0)
                  (get ctx :buy-amount 0)
                  (get ctx :gas-cost 0))]
    (-> ctx
        (assoc :last-profit profit)
        (update :total-profit + profit)
        (update :arb-count (fnil inc 0)))))

(dsl/defstrategy-> cross-dex-arbitrage
  (dsl/with-description "Арбитраж между DEX (Uniswap <-> Sushiswap)")
  (dsl/with-states :scanning :opportunity :buying :selling :settled :error)
  (dsl/with-initial :scanning)
  (dsl/with-context {:total-profit 0 :arb-count 0})
  
  (dsl/on :scanning :price-divergence :opportunity)
  (dsl/on :opportunity :execute :buying :when price-diff-profitable?)
  (dsl/on :opportunity :spread-too-small :scanning)
  (dsl/on :buying :buy-confirmed :selling)
  (dsl/on :buying :buy-failed :error)
  (dsl/on :selling :sell-confirmed :settled :do record-arb)
  (dsl/on :selling :sell-failed :error)
  (dsl/on :settled :continue :scanning)
  (dsl/on :error :recover :scanning)
  
  (dsl/ignore :scanning :same-price)
  (dsl/forbid :selling :new-arb "Завершите текущий арбитраж"))

;; ============================================================================
;; NFT Sniping Strategy
;; ============================================================================

(dsl/defstrategy nft-sniper
  "Снайпер для NFT mint/listing"
  
  :states [:idle :monitoring :evaluating :bidding :pending :won :lost :timeout-state]
  :initial :idle
  :context {:budget 0 :won-nfts [] :total-spent 0}
  
  :transitions
  [[:idle       :start-monitoring  :monitoring]
   [:monitoring :new-listing       :evaluating]
   [:monitoring :mint-started      :evaluating]
   [:evaluating :good-deal         :bidding]
   [:evaluating :overpriced        :monitoring]
   [:bidding    :bid-submitted     :pending]
   [:bidding    :outbid            :evaluating]
   [:pending    :won               :won]
   [:pending    :lost              :lost]
   [:pending    :timed-out         :timeout-state]
   [:won        :continue          :monitoring]
   [:lost       :continue          :monitoring]
   [:timeout-state :continue       :monitoring]]
  
  :ignored
  [[:idle :new-listing]
   [:evaluating :unrelated-collection]]
  
  :impossible
  [[:idle :bid "Мониторинг не запущен"]
   [:won :bid "Уже выиграли этот NFT"]])

;; ============================================================================
;; Утилиты для работы со стратегиями
;; ============================================================================

(defn all-strategies
  "Получить список всех определённых стратегий"
  []
  [sandwich-attack liquidation-bot jit-liquidity cross-dex-arbitrage nft-sniper])

(defn generate-all-dots!
  "Сгенерировать DOT-файлы для всех стратегий"
  [output-dir]
  (doseq [strategy (all-strategies)]
    (let [name (:name strategy)
          filepath (str output-dir "/" name ".dot")]
      (dot/save-dot! (:fsm strategy) filepath 
                     {:title (str name "\\n" (:description strategy))}))))

(defn print-strategy-info
  "Вывести информацию о стратегии"
  [strategy]
  (let [info (dsl/strategy-info strategy)]
    (println "\n═══════════════════════════════════════════")
    (println (str "📋 " (:name info)))
    (println "═══════════════════════════════════════════")
    (println (str "📝 " (:description info)))
    (println (str "🔵 Текущее состояние: " (:current-state info)))
    (println (str "📊 Состояний: " (count (:states info))))
    (println (str "➡️  Переходов: " (:transitions-count info)))
    (println (str "⚠️  Игнорируемых: " (:ignored-count info)))
    (println (str "❌ Невозможных: " (:impossible-count info)))
    (println (str "🏁 Терминальных: " (:terminal-states info)))
    (println "═══════════════════════════════════════════\n")))

(defn demo-sandwich-attack!
  "Демонстрация работы sandwich attack стратегии"
  []
  (println "\n🥪 Демонстрация Sandwich Attack\n")
  
  ;; Сброс состояния
  (fsm/reset-fsm! (:fsm sandwich-attack))
  
  ;; Устанавливаем контекст
  (fsm/update-context! (:fsm sandwich-attack) 
                       assoc 
                       :expected-profit 0.05
                       :gas-price 50)
  
  ;; Симуляция событий
  (let [events [:large-swap-detected
                :opportunity-found
                :tx-submitted
                :target-tx-included
                :tx-submitted]
        final-state (dsl/run-strategy! sandwich-attack events)]
    (println (str "\n🏁 Финальное состояние: " final-state))
    (println (str "💰 Контекст: " (fsm/get-context (:fsm sandwich-attack))))))

