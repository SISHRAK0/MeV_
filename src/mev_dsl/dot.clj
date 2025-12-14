(ns mev-dsl.dot
  "Генератор DOT-графов для визуализации конечных автоматов"
  (:require [mev-dsl.fsm :as fsm]
            [clojure.string :as str]
            [clojure.java.shell :as shell]))

;; ============================================================================
;; Стили для DOT
;; ============================================================================

(def ^:private default-graph-attrs
  {:rankdir "LR"
   :bgcolor "#1a1a2e"
   :fontname "Helvetica"
   :fontcolor "white"
   :pad "0.5"})

(def ^:private default-node-attrs
  {:shape "box"
   :style "rounded,filled"
   :fillcolor "#16213e"
   :fontcolor "white"
   :fontname "Helvetica"
   :penwidth "2"
   :color "#e94560"})

(def ^:private initial-node-attrs
  {:fillcolor "#0f3460"
   :color "#00ff88"
   :penwidth "3"})

(def ^:private terminal-node-attrs
  {:fillcolor "#533483"
   :color "#ff6b6b"
   :shape "doubleoctagon"})

(def ^:private transition-attrs
  {:color "#4ecdc4"
   :fontcolor "#4ecdc4"
   :fontname "Helvetica"
   :penwidth "1.5"})

(def ^:private ignored-transition-attrs
  {:color "#feca57"
   :fontcolor "#feca57"
   :style "dashed"
   :penwidth "1"})

(def ^:private impossible-transition-attrs
  {:color "#ff6b6b"
   :fontcolor "#ff6b6b"
   :style "dotted"
   :penwidth "2"
   :arrowhead "tee"})

;; ============================================================================
;; Генерация DOT
;; ============================================================================

(defn- format-attrs
  "Форматировать атрибуты в DOT-формат"
  [attrs]
  (when (seq attrs)
    (str "["
         (->> attrs
              (map (fn [[k v]] (str (name k) "=\"" v "\"")))
              (str/join ", "))
         "]")))

(defn- escape-label
  "Экранировать метку для DOT"
  [s]
  (-> (str s)
      (str/replace "\"" "\\\"")
      (str/replace "\n" "\\n")))

(defn- node-id
  "Получить ID узла для DOT"
  [state]
  (-> (str state)
      (str/replace ":" "_")
      (str/replace "/" "_")
      (str/replace " " "_")))

(defn- generate-node
  "Сгенерировать DOT для узла"
  [state fsm & [extra-attrs]]
  (let [is-initial (= state (:initial fsm))
        is-terminal (fsm/is-terminal? fsm state)
        base-attrs (merge default-node-attrs
                          (when is-initial initial-node-attrs)
                          (when is-terminal terminal-node-attrs)
                          extra-attrs)]
    (str "  " (node-id state) " "
         (format-attrs (assoc base-attrs :label (escape-label state)))
         ";")))

(defn- generate-transition
  "Сгенерировать DOT для перехода"
  [{:keys [from event to guard type] :as trans}]
  (let [attrs (case type
                :allowed transition-attrs
                :ignored ignored-transition-attrs
                :impossible impossible-transition-attrs
                transition-attrs)
        label (cond-> (str event)
                guard (str "\\n[guard]")
                (= type :ignored) (str "\\n⚠️ ignored")
                (= type :impossible) (str "\\n❌ " (:reason trans)))
        to-state (if (= type :impossible) from to)]
    (str "  " (node-id from) " -> " (node-id to-state) " "
         (format-attrs (assoc attrs :label (escape-label label)))
         ";")))

(defn- generate-initial-arrow
  "Сгенерировать стрелку к начальному состоянию"
  [initial-state]
  (str "  __start__ [shape=point, width=0.2, color=\"#00ff88\"];\n"
       "  __start__ -> " (node-id initial-state)
       " [color=\"#00ff88\", penwidth=2];"))

(defn fsm->dot
  "Преобразовать конечный автомат в DOT-формат"
  ([fsm] (fsm->dot fsm {}))
  ([fsm {:keys [title show-ignored show-impossible]
         :or {show-ignored true
              show-impossible true}}]
   (let [states (fsm/get-states fsm)
         transitions (fsm/get-transitions fsm)
         ignored (when show-ignored (fsm/get-ignored fsm))
         impossible (when show-impossible (fsm/get-impossible fsm))
         
         graph-attrs (cond-> default-graph-attrs
                       title (assoc :label title :labelloc "t" :fontsize "20"))
         
         ;; Генерируем части графа
         header (str "digraph MEV_Strategy {\n"
                     "  // Graph attributes\n"
                     (str/join "\n"
                               (for [[k v] graph-attrs]
                                 (str "  " (name k) "=\"" v "\";")))
                     "\n\n"
                     "  // Default node attributes\n"
                     "  node " (format-attrs default-node-attrs) ";\n\n")
         
         nodes-section (str "  // States\n"
                            (str/join "\n" (map #(generate-node % fsm) states))
                            "\n\n")
         
         initial-section (str "  // Initial state marker\n"
                              (generate-initial-arrow (:initial fsm))
                              "\n\n")
         
         transitions-section (str "  // Transitions\n"
                                  (str/join "\n" (map generate-transition transitions))
                                  "\n")
         
         ignored-section (when (seq ignored)
                           (str "\n  // Ignored transitions\n"
                                (str/join "\n" (map generate-transition ignored))
                                "\n"))
         
         impossible-section (when (seq impossible)
                              (str "\n  // Impossible transitions\n"
                                   (str/join "\n" (map generate-transition impossible))
                                   "\n"))
         
         footer "}"]
     
     (str header nodes-section initial-section 
          transitions-section ignored-section impossible-section 
          footer))))

(defn save-dot!
  "Сохранить DOT-граф в файл"
  [fsm filepath & [opts]]
  (spit filepath (fsm->dot fsm opts))
  (println (str "📊 Граф сохранён: " filepath))
  filepath)

(defn render-svg!
  "Отрендерить DOT в SVG (требуется graphviz)"
  [fsm filepath & [opts]]
  (let [dot-content (fsm->dot fsm opts)
        dot-file (str filepath ".dot")
        svg-file (str filepath ".svg")]
    (spit dot-file dot-content)
    (try
      (let [result (shell/sh "dot" "-Tsvg" "-o" svg-file dot-file)]
        (if (zero? (:exit result))
          (do
            (println (str "🖼️  SVG сохранён: " svg-file))
            svg-file)
          (println (str "❌ Ошибка рендеринга: " (:err result)))))
      (catch Exception e
        (println "⚠️  Graphviz не установлен. Сохранён только .dot файл.")
        dot-file))))

;; ============================================================================
;; Генерация DOT для стратегии (с дополнительной информацией)
;; ============================================================================

(defn strategy->dot
  "Преобразовать стратегию с контекстом в DOT"
  [fsm strategy-info]
  (let [{:keys [name description profit-model]} strategy-info
        title (str name "\\n" description)]
    (fsm->dot fsm {:title title})))

