(ns ressit.crawler-test
  (:require [clojure.test :refer [deftest is testing]]
            [ressit.crawler :as crawler]
            [ressit.db :as db])
  (:import [java.time Instant OffsetDateTime ZoneOffset]
           [java.util Date]))

(defn- odt [iso-str]
  (OffsetDateTime/ofInstant (Instant/parse iso-str) ZoneOffset/UTC))

(defn- date [iso-str]
  (Date/from (Instant/parse iso-str)))

(deftest fix-contents-test
  (testing "joins contents sequences while preserving feed metadata"
    (let [feed {:title "Test Feed"
                :description "Desc"
                :entries (map identity [{:title "One" :contents ["a" "b"]}
                                        {:title "Two" :contents ["c"]}])}
          result (crawler/fix-contents feed)]
      (is (= "Test Feed" (:title result)))
      (is (= "Desc" (:description result)))
      (is (= ["a\nb" "c"] (map :contents (:entries result)))))))

(deftest store-newer-entries-test
  (testing "saves only entries strictly newer than last_published and ignores nil dates"
    (let [saved (atom [])
          feed-meta {:id 42 :last_published (odt "2026-11-30T12:00:00Z")}
          rss {:entries [{:title "older" :publishedDate (date "2026-11-30T11:59:59Z")}
                         {:title "same"  :publishedDate (date "2026-11-30T12:00:00Z")}
                         {:title "newer" :publishedDate (date "2026-11-30T12:00:01Z")}
                         {:title "nodate" :publishedDate nil}]}]
      (with-redefs [db/save-entry (fn [feed-id entry]
                                    (swap! saved conj [feed-id (:title entry)]))]
        (crawler/store-newer-entries feed-meta rss)
        (is (= [[42 "newer"]] @saved)))))

  (testing "deduplicates repeated links within the same feed response"
    (let [saved (atom [])
          rss {:entries [{:title "first" :link "https://example.com/a" :publishedDate (date "2026-11-30T12:05:00Z")}
                         {:title "dup"   :link "https://example.com/a" :publishedDate (date "2026-11-30T12:05:00Z")}
                         {:title "other" :link "https://example.com/b" :publishedDate (date "2026-11-30T12:06:00Z")}]}]
      (with-redefs [db/save-entry (fn [_ entry]
                                    (swap! saved conj (:title entry)))]
        (crawler/store-newer-entries {:id 1 :last_published (odt "2026-11-30T12:00:00Z")} rss)
        (is (= ["first" "other"] @saved)))))

  (testing "running twice after advancing last_published saves nothing new"
    (let [saved (atom [])
          rss {:entries [{:title "a" :publishedDate (date "2026-11-30T12:00:00Z")}
                         {:title "b" :publishedDate (date "2026-11-30T12:05:00Z")}]}]
      (with-redefs [db/save-entry (fn [_ entry]
                                    (swap! saved conj (:title entry)))]
        (crawler/store-newer-entries {:id 1 :last_published (odt "2026-11-30T12:00:00Z")} rss)
        (is (= ["b"] @saved))
        (crawler/store-newer-entries {:id 1 :last_published (odt "2026-11-30T12:05:00Z")} rss)
        (is (= ["b"] @saved))))))

(deftest scheduler-lifecycle-test
  (testing "start-scheduler! runs immediately, repeats on interval, and stops cleanly"
    (let [runs (atom 0)]
      (with-redefs [crawler/start-consuming-feeds (fn [] (swap! runs inc))]
        (try
          (crawler/start-scheduler! 50)
          (Thread/sleep 130)
          (crawler/stop-scheduler!)
          (Thread/sleep 20)
          (let [count-after-stop @runs]
            (is (>= count-after-stop 2))
            (Thread/sleep 160)
            (is (= count-after-stop @runs)))
          (finally
            (crawler/stop-scheduler!)))))))
