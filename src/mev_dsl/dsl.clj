(ns mev-dsl.dsl
  "eDSL для описания MEV-стратегий на основе конечных автоматов.
   
   Использует идиоматичные приёмы Clojure:
   - Макросы для декларативного описания стратегий
   - Мультиметоды для полиморфной обработки событий
   - Протоколы для абстракций
   - Threading macros для композиции"
  (:require [mev-dsl.fsm :as fsm]))

;; ============================================================================
;; Построитель состояний (State Builder DSL)
;; ============================================================================

(defn- parse-transition-spec
  "Парсит спецификацию перехода из DSL-формы"
  [from spec]
  (let [[arrow event to & opts] spec
        opts-map (apply hash-map opts)]
    (cond
      (= arrow '-->) ; Обычный переход
      (fsm/->transition from event to (:when opts-map) (:do opts-map))
      
      (= arrow '-->!) ; Невозможный переход
      (fsm/->impossible from event (or to "forbidden"))
      
      (= arrow '-->?) ; Игнорируемый переход
      (fsm/->ignored from event)
      
      :else
      (throw (ex-info "Unknown transition type" {:arrow arrow})))))

(defmacro defstate
  "Макрос для определения состояния с переходами.
   
   Пример:
   (defstate :monitoring
     (--> :tx-detected :analyzing)
     (--> :timeout :monitoring)
     (-->? :irrelevant-tx)
     (-->! :invalid-state \"Cannot happen\"))"
  [state-name & transitions]
  `(do
     (def ~(symbol (str "state-" (name state-name)))
       {:name ~state-name
        :transitions (vec (map #(parse-transition-spec ~state-name %)
                               '~transitions))})
     ~state-name))

;; ============================================================================
;; Построитель стратегии (Strategy Builder)
;; ============================================================================

(defrecord StrategyBuilder [name description states initial transitions 
                            ignored impossible guards actions context])

(defn strategy
  "Создать новый построитель стратегии"
  [name]
  (->StrategyBuilder name "" [] nil [] [] [] {} {} {}))

(defn with-description
  "Добавить описание стратегии"
  [builder desc]
  (assoc builder :description desc))

(defn with-states
  "Определить состояния стратегии"
  [builder & states]
  (assoc builder :states (vec states)))

(defn with-initial
  "Установить начальное состояние"
  [builder state]
  (assoc builder :initial state))

(defn with-context
  "Установить начальный контекст"
  [builder ctx]
  (assoc builder :context ctx))

(defn on
  "Добавить переход по событию.
   
   Варианты использования:
   (on builder :state :event :next-state)
   (on builder :state :event :next-state :when pred-fn)
   (on builder :state :event :next-state :when pred-fn :do action-fn)"
  [builder from event to & {:keys [when do]}]
  (update builder :transitions conj
          (fsm/->transition from event to when do)))

(defn ignore
  "Добавить игнорируемый переход"
  [builder from event]
  (update builder :ignored conj
          (fsm/->ignored from event)))

(defn forbid
  "Добавить невозможный переход"
  [builder from event reason]
  (update builder :impossible conj
          (fsm/->impossible from event reason)))

(defn build
  "Построить конечный автомат из построителя"
  [builder]
  (fsm/create-fsm
   {:states (:states builder)
    :initial (:initial builder)
    :transitions (:transitions builder)
    :ignored (:ignored builder)
    :impossible (:impossible builder)
    :context (:context builder)}))

;; ============================================================================
;; Декларативный DSL через макросы
;; ============================================================================

(defmacro defstrategy
  "Макрос для декларативного определения MEV-стратегии.
   
   Пример:
   (defstrategy sandwich-attack
     \"Sandwich attack strategy for DEX swaps\"
     
     :states [:idle :detected :front-running :waiting :back-running :complete :failed]
     :initial :idle
     :context {:profit 0 :gas-spent 0}
     
     :transitions
     [[:idle        :large-swap-detected  :detected]
      [:detected    :profitable?          :front-running :when #(> (:expected-profit %) 0.01)]
      [:detected    :not-profitable       :idle]
      [:front-running :tx-included        :waiting       :do #(update % :gas-spent + (:gas %))]
      [:waiting     :target-tx-included   :back-running]
      [:waiting     :timeout              :failed]
      [:back-running :tx-included         :complete      :do calculate-profit]
      [:back-running :tx-failed           :failed]]
     
     :ignored
     [[:idle :small-swap]
      [:complete :any-event]]
     
     :impossible
     [[:failed :profit \"Cannot profit after failure\"]
      [:complete :front-running \"Already completed\"]])"
  [name docstring & {:keys [states initial context transitions ignored impossible]}]
  (let [trans-forms (for [[from event to & opts] transitions]
                      (let [opts-map (apply hash-map opts)]
                        `(fsm/->transition ~from ~event ~to 
                                           ~(:when opts-map) 
                                           ~(:do opts-map))))
        ign-forms (for [[from event] ignored]
                    `(fsm/->ignored ~from ~event))
        imp-forms (for [[from event reason] impossible]
                    `(fsm/->impossible ~from ~event ~reason))]
    `(def ~name
       {:name ~(str name)
        :description ~docstring
        :fsm (fsm/create-fsm
              {:states ~states
               :initial ~initial
               :context ~(or context {})
               :transitions (vec ~(vec trans-forms))
               :ignored (vec ~(vec ign-forms))
               :impossible (vec ~(vec imp-forms))})})))

;; ============================================================================
;; Fluent API с threading macros
;; ============================================================================

(defmacro defstrategy->
  "Альтернативный макрос с использованием threading для fluent API.
   
   Пример:
   (defstrategy-> my-strategy
     (with-description \"My awesome strategy\")
     (with-states :a :b :c)
     (with-initial :a)
     (on :a :go :b)
     (on :b :go :c)
     (ignore :c :any)
     (forbid :a :back \"Cannot go back\"))"
  [name & forms]
  `(def ~name
     (let [builder# (-> (strategy ~(str name))
                        ~@forms)]
       {:name ~(str name)
        :description (:description builder#)
        :fsm (build builder#)})))

;; ============================================================================
;; Комбинаторы стратегий
;; ============================================================================

(defn compose-strategies
  "Композиция нескольких стратегий в одну (параллельное выполнение)"
  [& strategies]
  {:type :composed
   :strategies (vec strategies)
   :run (fn [event]
          (mapv #(when (fsm/can-transition? (:fsm %) event)
                   (fsm/transition! (:fsm %) event))
                strategies))})

(defn chain-strategies
  "Последовательное соединение стратегий"
  [& strategies]
  {:type :chained
   :strategies (vec strategies)
   :current (atom 0)
   :run (fn [event]
          (let [idx @(:current (chain-strategies))
                strat (nth strategies idx nil)]
            (when strat
              (if (fsm/can-transition? (:fsm strat) event)
                (fsm/transition! (:fsm strat) event)
                ;; Переходим к следующей стратегии
                (do (swap! (:current (chain-strategies)) inc)
                    (recur event))))))})

;; ============================================================================
;; Хелперы для работы со стратегиями
;; ============================================================================

(defn run-strategy!
  "Запустить стратегию с последовательностью событий"
  [strategy events]
  (let [fsm (:fsm strategy)]
    (doseq [event events]
      (try
        (fsm/transition! fsm event)
        (catch Exception e
          (println (str "⚠️  " (.getMessage e))))))
    (fsm/current-state fsm)))

(defn simulate-strategy
  "Симулировать стратегию без изменения состояния (возвращает trace)"
  [strategy events]
  (let [fsm (:fsm strategy)
        initial-state (fsm/current-state fsm)]
    (fsm/reset-fsm! fsm)
    (let [trace (atom [{:state initial-state :event nil}])]
      (doseq [event events]
        (try
          (let [before (fsm/current-state fsm)]
            (fsm/transition! fsm event)
            (swap! trace conj {:state (fsm/current-state fsm)
                               :event event
                               :from before}))
          (catch Exception e
            (swap! trace conj {:error (.getMessage e)
                               :event event
                               :state (fsm/current-state fsm)}))))
      @trace)))

(defn strategy-info
  "Получить информацию о стратегии"
  [strategy]
  (let [fsm (:fsm strategy)]
    {:name (:name strategy)
     :description (:description strategy)
     :current-state (fsm/current-state fsm)
     :states (fsm/get-states fsm)
     :transitions-count (count (fsm/get-transitions fsm))
     :ignored-count (count (fsm/get-ignored fsm))
     :impossible-count (count (fsm/get-impossible fsm))
     :terminal-states (fsm/terminal-states fsm)}))

