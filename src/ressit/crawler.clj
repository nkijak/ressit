(ns ressit.crawler
  (:require
   [ressit.db :as db]
   [prolefeed :as pf]
   [clojure.core.async :as async]
   [clojure.string :as str]
   [clojure.pprint :refer [pprint]]))

(def ^:private one-hour-ms (* 60 60 1000))
(defonce ^:private scheduler-stop-ch (atom nil))

(defn fix-contents [feed]
  (if (seq? (:entries feed))
    (let [fixed-entries (map #(assoc % :contents (str/join "\n" (:contents %))) (:entries feed))]
      (assoc feed :entries fixed-entries))
    feed))

(defn store-newer-entries [{:keys [last_published id] :as feed-meta} rss]
  (pprint feed-meta)
  (println "looking for entries newer than" last_published)
  (let [feed-instant (.toInstant last_published)]
    (loop [entries (:entries rss)
           seen #{}]
      (when-let [entry (first entries)]
        (let [link (:link entry)
              pub-date (:publishedDate entry)]
          (if (and pub-date
                   (not (contains? seen link))
                   (.isAfter (.toInstant pub-date) feed-instant))
            (do
              (db/save-entry id entry)
              (recur (rest entries) (conj seen link)))
            (recur (rest entries) seen)))))))

(defn start-consuming-feeds []
  (doseq [feed (db/get-feeds)]
    (println "getting" (:url feed))
    (try
      (->> (pf/fetch (:url feed))
           (fix-contents)
           (store-newer-entries feed))
      (catch Throwable t
        (println "error consuming" (:url feed) "-" (.getMessage t))))))

(defn stop-scheduler!
  "Stops the background feed-consuming scheduler if running."
  []
  (when-let [stop-ch @scheduler-stop-ch]
    (async/close! stop-ch)
    (reset! scheduler-stop-ch nil)
    (println "stopped feed crawler scheduler")))

(defn start-scheduler!
  "Starts a core.async go-loop that runs start-consuming-feeds immediately
   and then every interval-ms (default: 1 hour) until stop-scheduler! is called."
  ([] (start-scheduler! one-hour-ms))
  ([interval-ms]
   (stop-scheduler!)
   (let [stop-ch (async/chan)]
     (reset! scheduler-stop-ch stop-ch)
     (async/go-loop []
       (async/<! (async/thread
                   (try
                     (start-consuming-feeds)
                     (catch Throwable t
                       (println "feed crawler scheduler error:" (.getMessage t))))))
       (let [[_ ch] (async/alts! [stop-ch (async/timeout interval-ms)])]
         (when (not= ch stop-ch)
           (recur))))
     stop-ch)))


