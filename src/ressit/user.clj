(ns ressit.user
  (:require [ressit.db :as db]))

(defn create-user [fingerprint]
  (println "creating user for fingerprint" fingerprint)
  (let [user {:name fingerprint :fingerprint fingerprint}
        id (db/insert-user user)]
    (assoc user :id id)))

(defn get-or-create-user! [fingerprint]
  (if-let [user (db/user-by-fingerprint fingerprint)]
    (do (println "found user" user) user)
    (create-user fingerprint)))
