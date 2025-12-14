(ns mev-dsl.cli
  "Интерактивный CLI для MEV DSL.
   
   Команды:
   - list         : показать все стратегии
   - info <name>  : информация о стратегии
   - dot <name>   : сгенерировать DOT-граф
   - run <name>   : симуляция стратегии
   - mempool      : запустить симуляцию mempool
   - web          : запустить веб-сервер
   - help         : справка
   - quit         : выход"
  (:require [mev-dsl.fsm :as fsm]
            [mev-dsl.dsl :as dsl]
            [mev-dsl.dot :as dot]
            [mev-dsl.mempool :as mempool]
            [mev-dsl.strategies :as strategies]
            [clojure.string :as str]
            [clojure.core.async :as async :refer [<!! timeout]]))

;; ============================================================================
;; Состояние CLI
;; ============================================================================

(def ^:dynamic *running* (atom true))

(def strategy-map
  "Карта доступных стратегий"
  (atom {}))

(defn init-strategies!
  "Инициализация карты стратегий"
  []
  (reset! strategy-map
          {"sandwich" strategies/sandwich-attack
           "sandwich-attack" strategies/sandwich-attack
           "liquidation" strategies/liquidation-bot
           "liquidation-bot" strategies/liquidation-bot
           "jit" strategies/jit-liquidity
           "jit-liquidity" strategies/jit-liquidity
           "arbitrage" strategies/cross-dex-arbitrage
           "cross-dex-arbitrage" strategies/cross-dex-arbitrage
           "nft" strategies/nft-sniper
           "nft-sniper" strategies/nft-sniper}))

;; ============================================================================
;; Вывод
;; ============================================================================

(def colors
  {:reset   "\u001B[0m"
   :red     "\u001B[31m"
   :green   "\u001B[32m"
   :yellow  "\u001B[33m"
   :blue    "\u001B[34m"
   :magenta "\u001B[35m"
   :cyan    "\u001B[36m"
   :white   "\u001B[37m"
   :bold    "\u001B[1m"})

(defn colorize [color text]
  (str (get colors color "") text (:reset colors)))

(defn print-banner []
  (println)
  (println (colorize :cyan "╔══════════════════════════════════════════════════════════════╗"))
  (println (colorize :cyan "║") (colorize :bold "         MEV Strategy DSL - Interactive CLI") "              " (colorize :cyan "║"))
  (println (colorize :cyan "║") "     Введите 'help' для списка команд                      " (colorize :cyan "║"))
  (println (colorize :cyan "╚══════════════════════════════════════════════════════════════╝"))
  (println))

(defn print-prompt []
  (print (str (colorize :green "mev-dsl") (colorize :cyan "> ")))
  (flush))

;; ============================================================================
;; Команды
;; ============================================================================

(defn cmd-help []
  (println)
  (println (colorize :bold "Доступные команды:"))
  (println)
  (println (str "  " (colorize :cyan "list") "              - показать все стратегии"))
  (println (str "  " (colorize :cyan "info") " <name>       - информация о стратегии"))
  (println (str "  " (colorize :cyan "states") " <name>     - показать состояния стратегии"))
  (println (str "  " (colorize :cyan "transitions") " <name> - показать переходы"))
  (println (str "  " (colorize :cyan "dot") " <name>        - сгенерировать DOT-граф"))
  (println (str "  " (colorize :cyan "run") " <name>        - интерактивная симуляция"))
  (println (str "  " (colorize :cyan "reset") " <name>      - сбросить состояние стратегии"))
  (println (str "  " (colorize :cyan "mempool") "           - симуляция mempool"))
  (println (str "  " (colorize :cyan "web") "               - запустить веб-сервер"))
  (println (str "  " (colorize :cyan "demo") "              - запустить полную демонстрацию"))
  (println (str "  " (colorize :cyan "clear") "             - очистить экран"))
  (println (str "  " (colorize :cyan "help") "              - эта справка"))
  (println (str "  " (colorize :cyan "quit") " / " (colorize :cyan "exit") "      - выход"))
  (println))

(defn cmd-list []
  (println)
  (println (colorize :bold "Доступные стратегии:"))
  (println)
  (doseq [[name strategy] (distinct (map (fn [[k v]] [(:name v) v]) @strategy-map))]
    (let [fsm (:fsm strategy)
          state (fsm/current-state fsm)]
      (println (str "  " (colorize :cyan name)))
      (println (str "    📝 " (:description strategy)))
      (println (str "    🔵 Состояние: " (colorize :yellow (str state))))
      (println)))
  (println))

(defn get-strategy [name]
  (or (get @strategy-map name)
      (get @strategy-map (str/lower-case name))))

(defn cmd-info [name]
  (if-let [strategy (get-strategy name)]
    (do
      (println)
      (strategies/print-strategy-info strategy))
    (println (colorize :red (str "❌ Стратегия не найдена: " name)))))

(defn cmd-states [name]
  (if-let [strategy (get-strategy name)]
    (let [fsm (:fsm strategy)
          current (fsm/current-state fsm)
          terminals (fsm/terminal-states fsm)]
      (println)
      (println (colorize :bold (str "Состояния " (:name strategy) ":")))
      (println)
      (doseq [state (fsm/get-states fsm)]
        (let [is-current (= state current)
              is-terminal (contains? terminals state)
              prefix (cond
                       is-current "▶️ "
                       is-terminal "🏁"
                       :else "  ")]
          (println (str "  " prefix " " 
                        (if is-current 
                          (colorize :green (str state))
                          (str state))
                        (when is-terminal " (terminal)")))))
      (println))
    (println (colorize :red (str "❌ Стратегия не найдена: " name)))))

(defn cmd-transitions [name]
  (if-let [strategy (get-strategy name)]
    (let [fsm (:fsm strategy)]
      (println)
      (println (colorize :bold "Переходы:"))
      (doseq [t (fsm/get-transitions fsm)]
        (println (str "  " (colorize :cyan (str (:from t))) 
                      " --[" (colorize :yellow (str (:event t))) "]--> "
                      (colorize :green (str (:to t)))
                      (when (:guard t) " [guard]"))))
      
      (when (seq (fsm/get-ignored fsm))
        (println)
        (println (colorize :bold "Игнорируемые:"))
        (doseq [t (fsm/get-ignored fsm)]
          (println (str "  ⚠️  " (:from t) " --[" (:event t) "]--> (ignored)"))))
      
      (when (seq (fsm/get-impossible fsm))
        (println)
        (println (colorize :bold "Невозможные:"))
        (doseq [t (fsm/get-impossible fsm)]
          (println (str "  ❌ " (:from t) " --[" (:event t) "]--> " (:reason t)))))
      (println))
    (println (colorize :red (str "❌ Стратегия не найдена: " name)))))

(defn cmd-dot [name]
  (if-let [strategy (get-strategy name)]
    (let [filename (str "output/" (:name strategy) ".dot")]
      (.mkdirs (java.io.File. "output"))
      (dot/save-dot! (:fsm strategy) filename
                     {:title (str (:name strategy) "\\n" (:description strategy))})
      (println (colorize :green (str "✅ Граф сохранён: " filename)))
      (println "💡 Для визуализации: dot -Tpng " filename " -o " 
               (str/replace filename ".dot" ".png")))
    (println (colorize :red (str "❌ Стратегия не найдена: " name)))))

(defn cmd-reset [name]
  (if-let [strategy (get-strategy name)]
    (do
      (fsm/reset-fsm! (:fsm strategy))
      (println (colorize :green (str "✅ Стратегия сброшена в начальное состояние: "
                                     (fsm/current-state (:fsm strategy))))))
    (println (colorize :red (str "❌ Стратегия не найдена: " name)))))

(defn cmd-run [name]
  (if-let [strategy (get-strategy name)]
    (let [fsm (:fsm strategy)]
      (println)
      (println (colorize :bold (str "🎮 Интерактивная симуляция: " (:name strategy))))
      (println "   Введите событие для перехода, 'back' для выхода")
      (println)
      
      ;; Показываем доступные события
      (loop [continue? true]
        (when continue?
          (let [current (fsm/current-state fsm)
                available-events (->> (fsm/get-transitions fsm)
                                      (filter #(= (:from %) current))
                                      (map :event))]
            (println (str "   📍 Состояние: " (colorize :green (str current))))
            (println (str "   📋 Доступные события: " 
                          (str/join ", " (map #(colorize :cyan (str %)) available-events))))
            (print "   ➡️  Событие: ")
            (flush)
            (let [input (str/trim (or (read-line) "back"))
                  should-continue (cond
                                    (= input "back")
                                    (do (println "\n   ↩️  Выход из симуляции\n") false)
                                    
                                    (empty? input)
                                    true
                                    
                                    :else
                                    (let [event (keyword input)
                                          result (try
                                                   (fsm/transition! fsm event)
                                                   (println)
                                                   (if (contains? (fsm/terminal-states fsm) (fsm/current-state fsm))
                                                     (do 
                                                       (println (str "   🏁 Достигнуто терминальное состояние: " 
                                                                     (colorize :magenta (str (fsm/current-state fsm))) "\n"))
                                                       false)
                                                     true)
                                                   (catch Exception e
                                                     (println (str "   " (colorize :red (str "❌ " (.getMessage e)))))
                                                     (println)
                                                     true))]
                                      result))]
              (recur should-continue))))))
    (println (colorize :red (str "❌ Стратегия не найдена: " name)))))

(defn cmd-mempool []
  (println)
  (println (colorize :bold "🔄 Симуляция Mempool"))
  (println "   Генерация транзакций (5 секунд)...")
  (println)
  
  (let [mp (mempool/create-mempool :buffer-size 100)]
    (mempool/start-processor! mp)
    (mempool/start-mev-handler! mp 
      (fn [tx mev]
        (println (str "   🎯 " (colorize :cyan (name (:type mev)))
                      " | Прибыль: " (colorize :green (format "%.2f" (:expected-profit mev)))
                      " | Уверенность: " (:confidence mev)))))
    
    (mempool/simulate-mempool! mp :tx-per-second 10 :duration-ms 5000)
    (<!! (timeout 5500))
    
    (let [stats (mempool/mempool-stats mp)]
      (println)
      (println (colorize :bold "📊 Статистика:"))
      (println (str "   Транзакций: " (:total stats)))
      (println (str "   Обработано: " (:processed stats)))
      (println (str "   MEV найдено: " (colorize :green (:mev-found stats)))))
    
    (mempool/stop-mempool! mp))
  (println))

(defn cmd-clear []
  (print "\033[H\033[2J")
  (flush))

;; ============================================================================
;; Web-сервер
;; ============================================================================

(defn start-web-server []
  (println)
  (println (colorize :bold "🌐 Запуск веб-сервера..."))
  (println "   Используйте 'lein run -m mev-dsl.web' или добавьте зависимость ring")
  (println "   Или откройте output/*.dot файлы в Graphviz Online:")
  (println "   " (colorize :cyan "https://dreampuf.github.io/GraphvizOnline/"))
  (println))

;; ============================================================================
;; Парсер команд
;; ============================================================================

(defn parse-command [input]
  (let [parts (str/split (str/trim input) #"\s+")
        cmd (first parts)
        args (rest parts)]
    {:command (str/lower-case (or cmd ""))
     :args args}))

(defn execute-command [{:keys [command args]}]
  (case command
    "" nil
    "help" (cmd-help)
    "h" (cmd-help)
    "?" (cmd-help)
    
    "list" (cmd-list)
    "ls" (cmd-list)
    
    "info" (if (seq args)
             (cmd-info (first args))
             (println (colorize :yellow "Использование: info <strategy-name>")))
    
    "states" (if (seq args)
               (cmd-states (first args))
               (println (colorize :yellow "Использование: states <strategy-name>")))
    
    "transitions" (if (seq args)
                    (cmd-transitions (first args))
                    (println (colorize :yellow "Использование: transitions <strategy-name>")))
    "trans" (if (seq args)
              (cmd-transitions (first args))
              (println (colorize :yellow "Использование: trans <strategy-name>")))
    
    "dot" (if (seq args)
            (cmd-dot (first args))
            (do
              (println "Генерация всех графов...")
              (strategies/generate-all-dots! "output")
              (println (colorize :green "✅ Все графы сохранены в output/"))))
    
    "run" (if (seq args)
            (cmd-run (first args))
            (println (colorize :yellow "Использование: run <strategy-name>")))
    
    "reset" (if (seq args)
              (cmd-reset (first args))
              (println (colorize :yellow "Использование: reset <strategy-name>")))
    
    "mempool" (cmd-mempool)
    "mp" (cmd-mempool)
    
    "web" (start-web-server)
    
    "demo" (do
             (require '[mev-dsl.core :as core])
             ((resolve 'mev-dsl.core/run-all-demos)))
    
    "clear" (cmd-clear)
    "cls" (cmd-clear)
    
    "quit" (reset! *running* false)
    "exit" (reset! *running* false)
    "q" (reset! *running* false)
    
    (println (colorize :red (str "❌ Неизвестная команда: " command ". Введите 'help' для справки.")))))

;; ============================================================================
;; Главный цикл
;; ============================================================================

(defn repl-loop []
  (init-strategies!)
  (print-banner)
  (cmd-help)
  
  (while @*running*
    (print-prompt)
    (when-let [input (read-line)]
      (try
        (execute-command (parse-command input))
        (catch Exception e
          (println (colorize :red (str "❌ Ошибка: " (.getMessage e))))))))
  
  (println)
  (println (colorize :cyan "👋 До свидания!"))
  (println))

(defn -main [& args]
  (repl-loop))
