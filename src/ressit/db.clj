(ns ressit.db
  (:require [pg.core :as pg]
            [pg.pool :as pool]
            [clojure.pprint :refer [pprint]]
            [clojure.string :as str :only [join]]))

; TODO get this from .. edn file? 
(def config
  {:host "127.0.0.1",
   :port 5432
   :user "postgres"
   :password (System/getenv "RESSIT_DB_PASSWORD")
   :database "ressit"})

(defn save-feed! [url name title description]
  (pg/with-pool [pool config]
    (pg/execute pool "
          insert into feed (url, name, title, description) values ($1, $2, $3, $4) returning id
              "
                {:params [url name title description]})))

(defn get-feeds
  ([] (get-feeds 0 0))
  ([page limit]
   (let [offset (* page limit)
         limit-clause (when (pos? limit) (str " limit " limit))
         offset-clause (when (pos? offset) (str " offset " offset))
         stmt (str "
                   with last_published as (
                                           select feed_id, max(published_at) as last_published 
                                           from entry 
                                           group by feed_id)
                   select f.id, f.url, COALESCE(lp.last_published, TIMESTAMP '1970-01-01 00:00:00+00') last_published
                    from feed f 
                    left join last_published as lp 
                    on lp.feed_id = f.id
                   "
                   (when (some? limit-clause) limit-clause)
                   (when (some? offset-clause) offset-clause))]
     (println limit-clause)
     (println offset-clause)
     (println stmt)
     (pg/with-pool [pool config]
       (pg/query pool stmt)))))

(defn save-entry
  "expects fixed content aka not a sequence"
  [feed-id entry]
  (pg/with-pool [pool config]
    (pg/execute pool "
            insert into entry (feed_id, link, title, description, contents, published_at, updated_at, viewmap)
            values ($1, $2, $3, $4, $5, $6, $7, repeat('0', 1024)::varbit)
                "
                {:params [feed-id
                          (:link entry)
                          (:title entry)
                          (:description entry)
                          (:contents entry)
                          (:publishedDate entry)
                          (:updatedDate entry)]})))

; :entry {:fields [[:id :serial {:primary-key true}]
;                  [:feed-id :integer {:foreign-key :feed/id}]
;                  [:author-id :integer {:foreign-key :author/id}]
;                  [:link :text {:null false}]
;                  [:title :text {:null false}]
;                  [:description :text]
;                  [:contents :text]
;                  [:published-at :timestamptz {:null false}]
;                  [:updated-at :timestamptz]]
;(:author
; :link
; :publishedDate
; :title
; :updatedDate
; :uri
; :description
; :contents)
(defn get-entry [id]
  (pg/with-pool [pool config]
    (first (pg/execute pool "
      select 
        e.id, 
        e.feed_id,
        e.link,
        e.title,
        e.description,
        e.contents,
        e.published_at,
        e.updated_at,
        bit_count(e.viewmap) as views
      from entry e 
      where e.id = $1
    ", {:params [id]}))))

(defn get-entries []
  (pg/with-pool [pool config]
    (pg/execute pool "
      select 
        e.id, 
        e.feed_id,
        e.link,
        e.title,
        e.description,
        e.contents,
        e.published_at,
        e.updated_at,
        bit_count(e.viewmap) as views, 
        f.url, 
        f.name 
      from entry e 
      join feed f on e.feed_id = f.id 
      where published_at >= date_trunc('day', now()) 
      order by views desc, published_at desc
    ")))

(defn feed-with-entries
  ([name] (feed-with-entries name 20))
  ([name entry-count]
   (println name entry-count)
   (pg/with-pool [pool config]
     (pg/execute pool "
          select f.title as feed_title, f.description as feed_description, 
            e.id, 
            e.feed_id,
            e.link,
            e.title,
            e.description,
            e.contents,
            e.published_at,
            e.updated_at,
            bit_count(e.viewmap) as views 
          from feed f
          join entry e on e.feed_id = f.id
          where f.name = $1
          order by views desc, e.published_at desc
          limit $2
      "
                 {:params [name entry-count]}))))

(defn insert-user [user]
  (println "creating user" user)
  (pg/with-pool [pool config]
    (let [res (pg/execute pool "
      insert into users (name, fingerprint, email) values ($1, $2, $3) 
      on conflict (fingerprint) do update fingerprint=EXCLUDED.fingerprint 
      returning id; 
    " {:params (mapv user [:name :fingerprint :email])})]
      (:id (first res)))))

(defn user-by-fingerprint [fp]
  (pg/with-pool [pool config]
    (let [user (pg/execute pool "
      select * from users where fingerprint = $1 
    ", {:params [fp]})]
      (first user))))

(defn view-entry! [entry-id fingerprint]
  (pg/with-pool [pool config]
    (first (pg/execute pool "
          with userid as (select id from users where fingerprint = $2)
          update entry as e set 
            viewmap=set_bit(e.viewmap, userid.id, 1) 
          from userid
          where e.id = $1
          returning bit_count(viewmap) as views, link;
    ", {:params [entry-id fingerprint]}))))
