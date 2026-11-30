(ns ressit.crawler
  (:require
   [ressit.db :as db]
   [prolefeed :as pf]
   [clojure.string :as str]
   [clojure.pprint :refer [pprint]]))

(defn fix-contents [feed]
  (if (seq? (:entries feed))
    (let [fixed-entries (map #(assoc % :contents (str/join "\n" (:contents %))) (:entries feed))]
      {assoc feed :entries fixed-entries})
    feed))

(defn store-newer-entries [{:keys [last_published id], :as feed-meta} rss]
  (pprint feed-meta)
  (println "looking for entries newer than " last_published)
  (doseq [entry (:entries rss)]
    (let [entryts (.getTime (:publishedDate entry))
          feedts (.toEpochSecond last_published)]
      (when (> entryts feedts)
        (db/save-entry id entry)))))

(defn start-consuming-feeds []
  (doseq [feed (db/get-feeds)]
    (println "getting " (:url feed))
    (->> (pf/fetch (:url feed))
         (fix-contents)
         (store-newer-entries feed))))


