(ns mev-dsl.fsm-test
  "Тесты для модуля FSM"
  (:require [clojure.test :refer [deftest testing is are]]
            [mev-dsl.fsm :as fsm]))

;; ============================================================================
;; Тесты создания FSM
;; ============================================================================

(deftest create-fsm-test
  (testing "Создание базового автомата"
    (let [fsm (fsm/create-fsm
               {:states [:a :b :c]
                :initial :a
                :transitions [(fsm/->transition :a :go :b)
                              (fsm/->transition :b :go :c)]})]
      (is (= :a (fsm/current-state fsm)))
      (is (= [:a :b :c] (fsm/get-states fsm)))
      (is (= 2 (count (fsm/get-transitions fsm))))))
  
  (testing "Создание с контекстом"
    (let [fsm (fsm/create-fsm
               {:states [:a :b]
                :initial :a
                :context {:value 42}
                :transitions [(fsm/->transition :a :go :b)]})]
      (is (= {:value 42} (fsm/get-context fsm)))))
  
  (testing "Ошибка при неверном начальном состоянии"
    (is (thrown? AssertionError
                 (fsm/create-fsm
                  {:states [:a :b]
                   :initial :c
                   :transitions []})))))

;; ============================================================================
;; Тесты переходов
;; ============================================================================

(deftest transition-test
  (testing "Успешный переход"
    (let [fsm (fsm/create-fsm
               {:states [:a :b]
                :initial :a
                :transitions [(fsm/->transition :a :go :b)]})]
      (fsm/transition! fsm :go)
      (is (= :b (fsm/current-state fsm)))))
  
  (testing "Переход с guard (успешный)"
    (let [fsm (fsm/create-fsm
               {:states [:a :b]
                :initial :a
                :context {:allowed true}
                :transitions [(fsm/->transition :a :go :b 
                                                #(:allowed %))]})]
      (fsm/transition! fsm :go)
      (is (= :b (fsm/current-state fsm)))))
  
  (testing "Переход с guard (неуспешный)"
    (let [fsm (fsm/create-fsm
               {:states [:a :b]
                :initial :a
                :context {:allowed false}
                :transitions [(fsm/->transition :a :go :b 
                                                #(:allowed %))]})]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo
                            #"Нет перехода для события"
                            (fsm/transition! fsm :go)))))
  
  (testing "Переход с action"
    (let [fsm (fsm/create-fsm
               {:states [:a :b]
                :initial :a
                :context {:count 0}
                :transitions [(fsm/->transition :a :go :b 
                                                nil
                                                #(update % :count inc))]})]
      (fsm/transition! fsm :go)
      (is (= 1 (:count (fsm/get-context fsm)))))))

;; ============================================================================
;; Тесты игнорируемых переходов
;; ============================================================================

(deftest ignored-transition-test
  (testing "Игнорируемый переход не меняет состояние"
    (let [fsm (fsm/create-fsm
               {:states [:a :b]
                :initial :a
                :transitions []
                :ignored [(fsm/->ignored :a :skip)]})]
      (fsm/transition! fsm :skip)
      (is (= :a (fsm/current-state fsm))))))

;; ============================================================================
;; Тесты невозможных переходов
;; ============================================================================

(deftest impossible-transition-test
  (testing "Невозможный переход выбрасывает исключение"
    (let [fsm (fsm/create-fsm
               {:states [:a :b]
                :initial :a
                :transitions []
                :impossible [(fsm/->impossible :a :forbidden "Запрещено!")]})]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo
                            #"Невозможный переход"
                            (fsm/transition! fsm :forbidden))))))

;; ============================================================================
;; Тесты утилит
;; ============================================================================

(deftest utility-functions-test
  (testing "all-events"
    (let [fsm (fsm/create-fsm
               {:states [:a :b :c]
                :initial :a
                :transitions [(fsm/->transition :a :go :b)]
                :ignored [(fsm/->ignored :b :skip)]
                :impossible [(fsm/->impossible :c :forbidden "no")]})]
      (is (= #{:go :skip :forbidden} (fsm/all-events fsm)))))
  
  (testing "terminal-states"
    (let [fsm (fsm/create-fsm
               {:states [:a :b :c]
                :initial :a
                :transitions [(fsm/->transition :a :go :b)
                              (fsm/->transition :b :go :c)]})]
      (is (= #{:c} (fsm/terminal-states fsm)))))
  
  (testing "reachable-states"
    (let [fsm (fsm/create-fsm
               {:states [:a :b :c :d]
                :initial :a
                :transitions [(fsm/->transition :a :go :b)
                              (fsm/->transition :b :go :c)]})]
      (is (= #{:a :b :c} (fsm/reachable-states fsm :a)))
      (is (= #{:c} (fsm/reachable-states fsm :c))))))

(deftest reset-fsm-test
  (testing "Сброс состояния"
    (let [fsm (fsm/create-fsm
               {:states [:a :b]
                :initial :a
                :transitions [(fsm/->transition :a :go :b)]})]
      (fsm/transition! fsm :go)
      (is (= :b (fsm/current-state fsm)))
      (fsm/reset-fsm! fsm)
      (is (= :a (fsm/current-state fsm))))))

