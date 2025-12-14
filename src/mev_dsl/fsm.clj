(ns mev-dsl.fsm
  "Конечный автомат для MEV стратегий.
   Поддерживает явное описание невозможных/игнорируемых переходов.")

;; ============================================================================
;; Протоколы и типы данных
;; ============================================================================

(defprotocol IStateMachine
  "Протокол конечного автомата"
  (current-state [this] "Получить текущее состояние")
  (transition! [this event] "Выполнить переход по событию")
  (can-transition? [this event] "Проверить возможность перехода")
  (get-transitions [this] "Получить все переходы")
  (get-states [this] "Получить все состояния")
  (get-ignored [this] "Получить игнорируемые переходы")
  (get-impossible [this] "Получить невозможные переходы"))

;; ============================================================================
;; Конструкторы переходов
;; ============================================================================

(defn ->transition
  "Создать переход между состояниями"
  ([from event to]
   (->transition from event to nil nil))
  ([from event to guard]
   (->transition from event to guard nil))
  ([from event to guard action]
   {:from from
    :event event
    :to to
    :guard guard      ; Функция-предикат (ctx) -> bool
    :action action    ; Функция-действие (ctx) -> ctx'
    :type :allowed}))

(defn ->ignored
  "Создать игнорируемый переход (событие просто пропускается)"
  [from event]
  {:from from
   :event event
   :to from
   :type :ignored})

(defn ->impossible
  "Создать невозможный переход (вызывает ошибку)"
  [from event reason]
  {:from from
   :event event
   :reason reason
   :type :impossible})

;; ============================================================================
;; Реализация конечного автомата
;; ============================================================================

(defrecord StateMachine [states initial transitions ignored impossible state-atom context-atom]
  IStateMachine
  
  (current-state [_]
    @state-atom)
  
  (get-transitions [_]
    transitions)
  
  (get-states [_]
    states)
  
  (get-ignored [_]
    ignored)
  
  (get-impossible [_]
    impossible)
  
  (can-transition? [_ event]
    (let [state @state-atom
          ;; Проверяем невозможные переходы
          is-impossible (some #(and (= (:from %) state)
                                    (= (:event %) event))
                              impossible)]
      (if is-impossible
        false
        ;; Ищем разрешённый переход
        (some #(and (= (:from %) state)
                    (= (:event %) event)
                    (if-let [guard (:guard %)]
                      (guard @context-atom)
                      true))
              transitions))))
  
  (transition! [this event]
    (let [state @state-atom
          ctx @context-atom
          ;; Ищем невозможный переход
          imp-trans (first (filter #(and (= (:from %) state)
                                         (= (:event %) event))
                                   impossible))
          ;; Ищем игнорируемый переход
          ign-trans (first (filter #(and (= (:from %) state)
                                         (= (:event %) event))
                                   ignored))
          ;; Ищем разрешённый переход
          valid-trans (first (filter #(and (= (:from %) state)
                                           (= (:event %) event)
                                           (if-let [guard (:guard %)]
                                             (guard ctx)
                                             true))
                                     transitions))]
      (cond
        ;; Невозможный переход - выбрасываем исключение
        imp-trans
        (throw (ex-info (str "Невозможный переход: " (:reason imp-trans))
                        {:state state :event event :type :impossible}))
        
        ;; Игнорируемый переход - просто возвращаем this
        ign-trans
        (do
          (println (str "⚠️  Игнорируемый переход: " state " --[" event "]--> (ignored)"))
          this)
        
        ;; Валидный переход - выполняем
        valid-trans
        (do
          (println (str "✅ Переход: " state " --[" event "]--> " (:to valid-trans)))
          (reset! state-atom (:to valid-trans))
          (when-let [action (:action valid-trans)]
            (swap! context-atom action))
          this)
        
        ;; Нет подходящего перехода
        :else
        (throw (ex-info (str "Нет перехода для события: " event " из состояния: " state)
                        {:state state :event event :type :no-transition}))))))

;; ============================================================================
;; Построитель FSM
;; ============================================================================

(defn create-fsm
  "Создать конечный автомат из конфигурации"
  [{:keys [states initial transitions ignored impossible context]
    :or {context {}
         ignored []
         impossible []}}]
  {:pre [(contains? (set states) initial)]}
  (->StateMachine
   states
   initial
   transitions
   ignored
   impossible
   (atom initial)
   (atom context)))

(defn reset-fsm!
  "Сбросить автомат в начальное состояние"
  [fsm]
  (reset! (:state-atom fsm) (:initial fsm))
  (reset! (:context-atom fsm) {})
  fsm)

(defn get-context
  "Получить контекст автомата"
  [fsm]
  @(:context-atom fsm))

(defn update-context!
  "Обновить контекст автомата"
  [fsm f & args]
  (apply swap! (:context-atom fsm) f args))

;; ============================================================================
;; Утилиты для работы с FSM
;; ============================================================================

(defn all-events
  "Получить все события автомата"
  [fsm]
  (->> (concat (get-transitions fsm)
               (get-ignored fsm)
               (get-impossible fsm))
       (map :event)
       distinct
       set))

(defn outgoing-transitions
  "Получить все исходящие переходы из состояния"
  [fsm state]
  (->> (get-transitions fsm)
       (filter #(= (:from %) state))))

(defn reachable-states
  "Получить все достижимые состояния из данного"
  [fsm state]
  (loop [visited #{}
         queue [state]]
    (if (empty? queue)
      visited
      (let [current (first queue)
            next-states (->> (outgoing-transitions fsm current)
                             (map :to)
                             (remove visited))]
        (recur (conj visited current)
               (concat (rest queue) next-states))))))

(defn is-terminal?
  "Проверить, является ли состояние терминальным"
  [fsm state]
  (empty? (outgoing-transitions fsm state)))

(defn terminal-states
  "Получить все терминальные состояния"
  [fsm]
  (->> (get-states fsm)
       (filter #(is-terminal? fsm %))
       set))

