(ns mev-dsl.core
  "MEV Strategy eDSL - Главный модуль
   
   Демонстрация идиоматичного Clojure:
   ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
   • Макросы       - декларативное определение стратегий
   • Протоколы     - абстракция конечного автомата
   • Мультиметоды  - полиморфная обработка транзакций
   • core.async    - асинхронная обработка mempool
   • Трансдьюсеры  - эффективная потоковая обработка
   • Threading     - fluent API через -> и ->>
   • Неизменяемость - состояние в атомах, чистые функции
   ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"
  (:require [mev-dsl.fsm :as fsm]
            [mev-dsl.dsl :as dsl]
            [mev-dsl.dot :as dot]
            [mev-dsl.mempool :as mempool]
            [mev-dsl.strategies :as strategies]
            [clojure.core.async :as async :refer [<!! timeout]])
  (:gen-class))

;; ============================================================================
;; ASCII Banner
;; ============================================================================

(def banner "
╔══════════════════════════════════════════════════════════════════════════════╗
║                                                                              ║
║   ███╗   ███╗███████╗██╗   ██╗    ██████╗ ███████╗██╗                        ║
║   ████╗ ████║██╔════╝██║   ██║    ██╔══██╗██╔════╝██║                        ║
║   ██╔████╔██║█████╗  ██║   ██║    ██║  ██║███████╗██║                        ║
║   ██║╚██╔╝██║██╔══╝  ╚██╗ ██╔╝    ██║  ██║╚════██║██║                        ║
║   ██║ ╚═╝ ██║███████╗ ╚████╔╝     ██████╔╝███████║███████╗                   ║
║   ╚═╝     ╚═╝╚══════╝  ╚═══╝      ╚═════╝ ╚══════╝╚══════╝                   ║
║                                                                              ║
║   Embedded Domain Specific Language для MEV-стратегий                        ║
║   Реализация на Clojure с использованием конечных автоматов                  ║
║                                                                              ║
╚══════════════════════════════════════════════════════════════════════════════╝
")

;; ============================================================================
;; Демонстрация возможностей
;; ============================================================================

(defn demo-fsm-basics
  "Демонстрация базовых возможностей FSM"
  []
  (println "\n" (apply str (repeat 70 "═")))
  (println " 1. БАЗОВЫЕ ВОЗМОЖНОСТИ КОНЕЧНОГО АВТОМАТА")
  (println (apply str (repeat 70 "═")) "\n")
  
  ;; Создаём простой автомат
  (let [simple-fsm (fsm/create-fsm
                    {:states [:start :middle :end]
                     :initial :start
                     :transitions [(fsm/->transition :start :go :middle)
                                   (fsm/->transition :middle :finish :end)]
                     :ignored [(fsm/->ignored :end :any)]
                     :impossible [(fsm/->impossible :start :finish "Нельзя пропустить middle")]})]
    
    (println "📍 Начальное состояние:" (fsm/current-state simple-fsm))
    (println "📋 Все состояния:" (fsm/get-states simple-fsm))
    (println "🔚 Терминальные состояния:" (fsm/terminal-states simple-fsm))
    (println "🎯 Все события:" (fsm/all-events simple-fsm))
    
    (println "\n▶️  Выполняем переходы:")
    (fsm/transition! simple-fsm :go)
    (fsm/transition! simple-fsm :finish)
    
    (println "\n📍 Финальное состояние:" (fsm/current-state simple-fsm))))

(defn demo-dsl-macro
  "Демонстрация макросов DSL"
  []
  (println "\n" (apply str (repeat 70 "═")))
  (println " 2. ДЕКЛАРАТИВНЫЙ DSL ЧЕРЕЗ МАКРОСЫ")
  (println (apply str (repeat 70 "═")) "\n")
  
  (println "📝 Определение стратегии через defstrategy:")
  (println "
  (defstrategy sandwich-attack
    \"Sandwich attack для DEX swaps\"
    
    :states [:idle :analyzing :frontrunning :pending :backrunning :success :failed]
    :initial :idle
    :context {:expected-profit 0}
    
    :transitions
    [[:idle        :large-swap-detected   :analyzing]
     [:analyzing   :opportunity-found     :frontrunning  :when profitable?]
     ...]
    
    :ignored
    [[:idle :small-swap] ...]
    
    :impossible
    [[:failed :profit \"Невозможно получить прибыль после сбоя\"] ...])
")
  
  (strategies/print-strategy-info strategies/sandwich-attack))

(defn demo-fluent-api
  "Демонстрация Fluent API с threading macros"
  []
  (println "\n" (apply str (repeat 70 "═")))
  (println " 3. FLUENT API С THREADING MACROS")
  (println (apply str (repeat 70 "═")) "\n")
  
  (println "📝 Альтернативный способ определения через ->:")
  (println "
  (defstrategy-> liquidation-bot
    (with-description \"Бот ликвидации для Aave/Compound\")
    (with-states :monitoring :evaluating :preparing :executing :success :failed)
    (with-initial :monitoring)
    (with-context {:total-profit 0})
    
    (on :monitoring :position-found :evaluating)
    (on :evaluating :critical-hf :preparing :when health-factor-critical?)
    ...
    
    (ignore :monitoring :small-position)
    (forbid :executing :new-position \"Нельзя начать новую ликвидацию\"))
")
  
  (strategies/print-strategy-info strategies/liquidation-bot))

(defn demo-simulation
  "Демонстрация симуляции стратегии"
  []
  (println "\n" (apply str (repeat 70 "═")))
  (println " 4. СИМУЛЯЦИЯ ВЫПОЛНЕНИЯ СТРАТЕГИИ")
  (println (apply str (repeat 70 "═")) "\n")
  
  ;; Сброс состояния
  (fsm/reset-fsm! (:fsm strategies/sandwich-attack))
  
  ;; Устанавливаем контекст для успешного прохождения guards
  (fsm/update-context! (:fsm strategies/sandwich-attack) 
                       merge 
                       {:expected-profit 0.05
                        :gas-price 50
                        :amount 10})
  
  (println "🎮 Симуляция Sandwich Attack:")
  (println "   Контекст:" (fsm/get-context (:fsm strategies/sandwich-attack)))
  (println "\n   События: [:large-swap-detected :opportunity-found :tx-submitted")
  (println "             :target-tx-included :tx-submitted]\n")
  
  ;; Выполняем переходы напрямую для демонстрации
  (let [events [:large-swap-detected 
                :opportunity-found 
                :tx-submitted
                :target-tx-included 
                :tx-submitted]
        fsm (:fsm strategies/sandwich-attack)]
    (doseq [event events]
      (try
        (fsm/transition! fsm event)
        (catch Exception e
          (println (str "   ❌ " (.getMessage e))))))
    
    (println "\n🏁 Финальное состояние:" (fsm/current-state fsm)))
  
  (println "\n💰 Итоговый контекст:" 
           (select-keys (fsm/get-context (:fsm strategies/sandwich-attack))
                        [:realized-profit :total-gas :frontrun-tx :backrun-tx])))

(defn demo-dot-generation
  "Демонстрация генерации DOT-графов"
  []
  (println "\n" (apply str (repeat 70 "═")))
  (println " 5. ГЕНЕРАЦИЯ DOT-ГРАФОВ ДЛЯ GRAPHVIZ")
  (println (apply str (repeat 70 "═")) "\n")
  
  (let [output-dir "output"]
    ;; Создаём директорию
    (.mkdirs (java.io.File. output-dir))
    
    ;; Генерируем DOT для sandwich-attack
    (let [dot-content (dot/fsm->dot 
                       (:fsm strategies/sandwich-attack)
                       {:title "Sandwich Attack Strategy"})]
      
      (println "📄 Сгенерированный DOT-граф (фрагмент):\n")
      (println (subs dot-content 0 (min 1500 (count dot-content))))
      (println "...")
      
      ;; Сохраняем в файл
      (spit (str output-dir "/sandwich-attack.dot") dot-content)
      (println (str "\n✅ Полный граф сохранён: " output-dir "/sandwich-attack.dot")))
    
    ;; Генерируем все графы
    (println "\n📊 Генерация графов для всех стратегий...")
    (strategies/generate-all-dots! output-dir)
    (println "✅ Все графы сохранены в директории:" output-dir)))

(defn demo-mempool
  "Демонстрация симуляции mempool"
  []
  (println "\n" (apply str (repeat 70 "═")))
  (println " 6. СИМУЛЯЦИЯ MEMPOOL С CORE.ASYNC")
  (println (apply str (repeat 70 "═")) "\n")
  
  (println "🔄 Запуск симуляции mempool...")
  (println "   Используются:")
  (println "   • core.async каналы и go-блоки")
  (println "   • Ленивые последовательности для генерации транзакций")
  (println "   • Мультиметоды для обработки разных типов транзакций")
  (println "   • Трансдьюсеры для потоковой обработки\n")
  
  (let [mp (mempool/create-mempool :buffer-size 100)]
    ;; Запускаем обработчик
    (mempool/start-processor! mp)
    
    ;; Обработчик MEV-возможностей
    (mempool/start-mev-handler! mp 
      (fn [tx mev]
        (println (str "   🎯 MEV найдена: " (:type mev) 
                      " | Прибыль: " (format "%.4f" (:expected-profit mev))
                      " | Уверенность: " (:confidence mev)))))
    
    ;; Генерируем транзакции
    (println "📤 Генерация транзакций (3 секунды, 5 tx/s)...\n")
    (mempool/simulate-mempool! mp :tx-per-second 5 :duration-ms 3000)
    
    ;; Ждём завершения
    (<!! (timeout 3500))
    
    ;; Статистика
    (let [stats (mempool/mempool-stats mp)]
      (println "\n📊 Статистика mempool:")
      (println (str "   Всего транзакций: " (:total stats)))
      (println (str "   Обработано: " (:processed stats)))
      (println (str "   MEV найдено: " (:mev-found stats))))
    
    ;; Останавливаем
    (mempool/stop-mempool! mp)))

(defn demo-transducers
  "Демонстрация использования трансдьюсеров"
  []
  (println "\n" (apply str (repeat 70 "═")))
  (println " 7. ТРАНСДЬЮСЕРЫ ДЛЯ ПОТОКОВОЙ ОБРАБОТКИ")
  (println (apply str (repeat 70 "═")) "\n")
  
  (println "📝 Трансдьюсеры в проекте:\n")
  (println "  ;; Базовый трансдьюсер обработки")
  (println "  (def process-xf (map process-tx))")
  (println "")
  (println "  ;; Композиция трансдьюсеров для MEV-фильтрации")
  (println "  (def filter-mev-xf")
  (println "    (comp")
  (println "      process-xf")
  (println "      (filter :mev-opportunity)")
  (println "      (map #(assoc % :priority ...))))")
  (println "")
  (println "  ;; Использование")
  (println "  (into [] filter-mev-xf transactions)")
  
  ;; Демонстрация
  (println "\n🔄 Анализ 100 транзакций:")
  (let [txs (take 100 (mempool/tx-generator))
        analysis (mempool/analyze-stream txs)]
    (println (str "   Всего: " (:total-count analysis)))
    (println (str "   По типам: " (:by-type analysis)))
    (println (str "   MEV-возможностей: " (:mev-count analysis)))
    (println (str "   Средняя цена газа: " (format "%.1f" (double (:avg-gas-price analysis))) " gwei")))
  
  (println "\n💎 Прибыльные MEV-возможности (profit > 1 ETH):")
  (let [profitable (mempool/profitable-opportunities 
                    (take 500 (mempool/tx-generator)) 
                    1.0)]
    (doseq [{:keys [opportunity]} (take 5 profitable)]
      (println (str "   " (:type opportunity) 
                    " | Прибыль: " (format "%.2f" (:expected-profit opportunity)) " ETH")))))

(defn demo-multimethod
  "Демонстрация мультиметодов"
  []
  (println "\n" (apply str (repeat 70 "═")))
  (println " 8. МУЛЬТИМЕТОДЫ ДЛЯ ПОЛИМОРФИЗМА")
  (println (apply str (repeat 70 "═")) "\n")
  
  (println "📝 Определение мультиметода:\n")
  (println "  (defmulti process-tx :type)")
  (println "")
  (println "  (defmethod process-tx :swap [{:keys [amount-in protocol]}]")
  (println "    (let [mev-opportunity ...]")
  (println "      (assoc tx :mev-opportunity mev-opportunity)))")
  (println "")
  (println "  (defmethod process-tx :liquidate [{:keys [health-factor]}]")
  (println "    ...)")
  (println "")
  (println "  (defmethod process-tx :default [tx]")
  (println "    (assoc tx :unknown-type true))")
  
  (println "\n🔍 Примеры обработки транзакций:")
  
  ;; Swap транзакция
  (let [swap-tx (mempool/generate-swap-tx)
        processed (mempool/process-tx swap-tx)]
    (println "\n   SWAP:")
    (println (str "   Protocol: " (:protocol swap-tx)))
    (println (str "   Amount: " (format "%.2f" (:amount-in swap-tx)) " " (:token-in swap-tx)))
    (println (str "   MEV: " (:mev-opportunity processed))))
  
  ;; Liquidation транзакция
  (let [liq-tx (mempool/generate-liquidation-tx)
        processed (mempool/process-tx liq-tx)]
    (println "\n   LIQUIDATION:")
    (println (str "   Protocol: " (:protocol liq-tx)))
    (println (str "   Health Factor: " (format "%.3f" (:health-factor liq-tx))))
    (println (str "   MEV: " (:mev-opportunity processed)))))

(defn demo-impossible-transitions
  "Демонстрация невозможных переходов"
  []
  (println "\n" (apply str (repeat 70 "═")))
  (println " 9. НЕВОЗМОЖНЫЕ И ИГНОРИРУЕМЫЕ ПЕРЕХОДЫ")
  (println (apply str (repeat 70 "═")) "\n")
  
  (println "📝 Невозможные переходы в sandwich-attack:")
  (doseq [imp (fsm/get-impossible (:fsm strategies/sandwich-attack))]
    (println (str "   ❌ " (:from imp) " --[" (:event imp) "]--> " (:reason imp))))
  
  (println "\n📝 Игнорируемые переходы:")
  (doseq [ign (fsm/get-ignored (:fsm strategies/sandwich-attack))]
    (println (str "   ⚠️  " (:from ign) " --[" (:event ign) "]--> (ignored)")))
  
  ;; Демонстрация невозможного перехода
  (println "\n🧪 Попытка невозможного перехода:")
  (fsm/reset-fsm! (:fsm strategies/sandwich-attack))
  (try
    (fsm/transition! (:fsm strategies/sandwich-attack) :backrun)
    (catch Exception e
      (println (str "   Перехвачено исключение: " (.getMessage e))))))

(defn run-all-demos
  "Запуск всех демонстраций"
  []
  (println banner)
  (demo-fsm-basics)
  (demo-dsl-macro)
  (demo-fluent-api)
  (demo-simulation)
  (demo-dot-generation)
  (demo-mempool)
  (demo-transducers)
  (demo-multimethod)
  (demo-impossible-transitions)
  
  (println "\n" (apply str (repeat 70 "═")))
  (println " ✅ ВСЕ ДЕМОНСТРАЦИИ ЗАВЕРШЕНЫ")
  (println (apply str (repeat 70 "═")) "\n")
  
  (println "📁 Сгенерированные файлы:")
  (println "   • output/sandwich-attack.dot")
  (println "   • output/liquidation-bot.dot")
  (println "   • output/jit-liquidity.dot")
  (println "   • output/cross-dex-arbitrage.dot")
  (println "   • output/nft-sniper.dot")
  (println "\n💡 Для визуализации используйте:")
  (println "   dot -Tpng output/sandwich-attack.dot -o sandwich-attack.png")
  (println "   dot -Tsvg output/sandwich-attack.dot -o sandwich-attack.svg"))

(defn -main
  "Точка входа"
  [& args]
  (run-all-demos)
  (shutdown-agents))

