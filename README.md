# MEV Strategy eDSL

**Embedded Domain Specific Language для описания MEV-стратегий на основе конечных автоматов**

Лабораторная работа по функциональному программированию на Clojure.

## Описание

Проект представляет собой eDSL (embedded Domain Specific Language) для описания и симуляции MEV (Maximal Extractable Value) стратегий в DeFi. DSL основан на конечных автоматах и позволяет декларативно описывать:

- Состояния стратегии (idle, monitoring, executing, etc.)
- Переходы между состояниями по событиям
- Условия переходов (guards)
- Действия при переходах (actions)
- **Невозможные переходы** (вызывают исключение)
- **Игнорируемые переходы** (событие пропускается)

## Используемые приёмы функционального программирования

### 1. Макросы (Metaprogramming)
```clojure
(defstrategy sandwich-attack
  "Sandwich attack для DEX swaps"
  
  :states [:idle :analyzing :frontrunning :pending :backrunning :success :failed]
  :initial :idle
  
  :transitions
  [[:idle        :large-swap-detected   :analyzing]
   [:analyzing   :opportunity-found     :frontrunning  :when profitable?]
   ...]
   
  :impossible
  [[:failed :profit "Невозможно получить прибыль после сбоя"]])
```

### 2. Fluent API с Threading Macros
```clojure
(defstrategy-> liquidation-bot
  (with-description "Бот ликвидации для Aave/Compound")
  (with-states :monitoring :evaluating :executing :success :failed)
  (with-initial :monitoring)
  
  (on :monitoring :position-found :evaluating)
  (on :evaluating :critical-hf :executing :when health-factor-critical?)
  
  (ignore :monitoring :small-position)
  (forbid :executing :new-position "Нельзя начать новую ликвидацию"))
```

### 3. Протоколы (Interfaces)
```clojure
(defprotocol IStateMachine
  (current-state [this])
  (transition! [this event])
  (can-transition? [this event])
  (get-transitions [this])
  (get-states [this])
  (get-ignored [this])
  (get-impossible [this]))
```

### 4. Мультиметоды (Multiple Dispatch)
```clojure
(defmulti process-tx :type)

(defmethod process-tx :swap [{:keys [amount-in protocol]}]
  (let [mev-opportunity (calculate-sandwich-opportunity ...)]
    (assoc tx :mev-opportunity mev-opportunity)))

(defmethod process-tx :liquidate [{:keys [health-factor]}]
  ...)
```

### 5. core.async (CSP Concurrency)
```clojure
(defn start-processor! [mempool]
  (go-loop []
    (when @(:running? mempool)
      (when-let [tx (<! (:tx-chan mempool))]
        (let [processed (process-tx tx)]
          (>! (:processed-chan mempool) processed)
          (when-let [mev (:mev-opportunity processed)]
            (>! (:mev-chan mempool) {:tx processed :mev mev})))
        (recur)))))
```

### 6. Трансдьюсеры (Transducers)
```clojure
(def filter-mev-xf
  (comp
   (map process-tx)
   (filter :mev-opportunity)
   (map (fn [tx]
          {:tx tx
           :opportunity (:mev-opportunity tx)
           :priority (case (get-in tx [:mev-opportunity :type])
                       :sandwich 1
                       :liquidation 2
                       10)}))))

;; Использование
(into [] filter-mev-xf transactions)
```

### 7. Ленивые последовательности
```clojure
(defn tx-generator []
  (lazy-seq
   (cons
    (case (rand-nth [:swap :swap :liquidate :transfer])
      :swap (generate-swap-tx)
      :liquidate (generate-liquidation-tx)
      :transfer (generate-transfer-tx))
    (tx-generator))))
```

### 8. Неизменяемые структуры данных
Состояние хранится в атомах, все функции — чистые:
```clojure
(defrecord StateMachine [states initial transitions ignored impossible 
                         state-atom context-atom])

(defn transition! [fsm event]
  ;; Атомарное обновление состояния
  (reset! (:state-atom fsm) new-state)
  (swap! (:context-atom fsm) action))
```

## Реализованные стратегии

1. **Sandwich Attack** — классическая MEV атака на DEX
2. **Liquidation Bot** — бот ликвидации для Aave/Compound
3. **JIT Liquidity** — Just-In-Time предоставление ликвидности
4. **Cross-DEX Arbitrage** — арбитраж между DEX
5. **NFT Sniper** — снайпер для NFT mint/listing

## Генерация DOT-графов

Проект генерирует визуализации конечных автоматов в формате DOT (Graphviz):

```clojure
(dot/fsm->dot (:fsm sandwich-attack)
              {:title "Sandwich Attack Strategy"})
```

Пример сгенерированного графа:
```dot
digraph MEV_Strategy {
  rankdir="LR";
  bgcolor="#1a1a2e";
  
  // States
  idle [label=":idle", fillcolor="#0f3460", color="#00ff88"];
  analyzing [label=":analyzing"];
  success [label=":success", shape=doubleoctagon];
  
  // Transitions
  idle -> analyzing [label=":large-swap-detected", color="#4ecdc4"];
  analyzing -> frontrunning [label=":opportunity-found\n[guard]"];
  
  // Impossible transitions
  failed -> failed [label=":profit\n❌ Cannot profit", style=dotted, color="#ff6b6b"];
}
```

## Запуск

### Требования
- Java 11+
- Clojure CLI tools

### Режимы запуска

```bash
cd mev-dsl

# 🖥️ Интерактивный CLI (рекомендуется)
clj -M:cli

# 🌐 Веб-интерфейс с визуализацией
clj -M:web 8080
# Откройте http://localhost:8080 в браузере

# 📊 Демонстрация всех возможностей
clj -M:run

# 🧪 Запуск тестов
clj -M:test
```

### CLI команды

```
list              - показать все стратегии
info <name>       - информация о стратегии
states <name>     - показать состояния стратегии
transitions <name> - показать переходы
dot <name>        - сгенерировать DOT-граф
run <name>        - интерактивная симуляция
reset <name>      - сбросить состояние стратегии
mempool           - симуляция mempool
web               - информация о веб-сервере
demo              - запустить полную демонстрацию
help              - справка
quit              - выход
```

### Веб-интерфейс

Веб-интерфейс предоставляет:
- 📋 Обзор всех стратегий с текущим состоянием
- 📊 Визуализация графов (рендеринг DOT в браузере через viz.js)
- ➡️ Таблицы переходов, игнорируемых и невозможных переходов
- 📄 Скачивание DOT-файлов

### Генерация графов вручную

```bash
# Установка Graphviz
brew install graphviz  # macOS
apt install graphviz   # Ubuntu

# Генерация изображений
dot -Tpng output/sandwich-attack.dot -o sandwich-attack.png
dot -Tsvg output/sandwich-attack.dot -o sandwich-attack.svg
```

Или используйте онлайн-сервис: https://dreampuf.github.io/GraphvizOnline/

## Структура проекта

```
mev-dsl/
├── deps.edn                    # Зависимости
├── README.md                   # Документация
├── src/mev_dsl/
│   ├── core.clj               # Главный модуль, демонстрации
│   ├── cli.clj                # Интерактивный CLI
│   ├── web.clj                # Веб-сервер с визуализацией
│   ├── fsm.clj                # Конечный автомат (протоколы, records)
│   ├── dsl.clj                # Макросы DSL
│   ├── dot.clj                # Генератор DOT-графов
│   ├── mempool.clj            # Симуляция mempool (core.async)
│   └── strategies.clj         # Примеры MEV-стратегий
├── test/mev_dsl/
│   └── fsm_test.clj           # Тесты
└── output/                    # Сгенерированные DOT-файлы
```

## Пример вывода программы

```
╔══════════════════════════════════════════════════════════════════════════════╗
║   ███╗   ███╗███████╗██╗   ██╗    ██████╗ ███████╗██╗                        ║
║   ████╗ ████║██╔════╝██║   ██║    ██╔══██╗██╔════╝██║                        ║
║   ██╔████╔██║█████╗  ██║   ██║    ██║  ██║███████╗██║                        ║
║   ██║╚██╔╝██║██╔══╝  ╚██╗ ██╔╝    ██║  ██║╚════██║██║                        ║
║   ██║ ╚═╝ ██║███████╗ ╚████╔╝     ██████╔╝███████║███████╗                   ║
║   ╚═╝     ╚═╝╚══════╝  ╚═══╝      ╚═════╝ ╚══════╝╚══════╝                   ║
╚══════════════════════════════════════════════════════════════════════════════╝

══════════════════════════════════════════════════════════════════════
 4. СИМУЛЯЦИЯ ВЫПОЛНЕНИЯ СТРАТЕГИИ
══════════════════════════════════════════════════════════════════════

🎮 Симуляция Sandwich Attack:
   Контекст: {:expected-profit 0.05, :gas-price 50}

✅ Переход: :idle --[:large-swap-detected]--> :analyzing
✅ Переход: :analyzing --[:opportunity-found]--> :frontrunning
✅ Переход: :frontrunning --[:tx-submitted]--> :pending
✅ Переход: :pending --[:target-tx-included]--> :backrunning
✅ Переход: :backrunning --[:tx-submitted]--> :success

🏁 Финальное состояние: :success
💰 Контекст: {:realized-profit 0.0, :total-gas 100, :frontrun-tx {...}, :backrun-tx {...}}
```

## Выводы

Проект демонстрирует идиоматичное использование Clojure для создания eDSL:

1. **Макросы** позволяют создать декларативный синтаксис, скрывающий сложность реализации
2. **Протоколы и Records** обеспечивают полиморфизм и эффективность
3. **Мультиметоды** дают гибкость при обработке разных типов данных
4. **core.async** упрощает работу с асинхронными потоками данных
5. **Трансдьюсеры** обеспечивают эффективную потоковую обработку без промежуточных коллекций
6. **Неизменяемость** упрощает рассуждения о коде и делает его безопасным для многопоточности
7. **Threading macros** (-> и ->>) делают код читаемым и выразительным

Функциональный подход особенно хорошо подходит для финансовых/трейдинговых систем, где важны:
- Предсказуемость поведения
- Тестируемость
- Безопасность для конкурентного доступа
- Возможность композиции и переиспользования

## Автор

Лабораторная работа по функциональному программированию

