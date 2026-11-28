(ns ressit.handler
  (:require [compojure.core :refer :all]
            [compojure.route :as route]
            ;[hiccup.middleware :refer [wrap-base-url]]
            [ring.middleware.defaults :refer [api-defaults site-defaults wrap-defaults]]
            [ring.middleware.json :refer [wrap-json-response wrap-json-params]]
            [ring.util.response :as rresp]
            [ring.util.codec :refer [url-decode]]
            [clojure.string :as str]
            [ressit.views :as view]
            [ressit.user :as user]
            [prolefeed :as pf]
            [ressit.db :as db]))

(defn- main-page []
  (view/index-page (db/get-entries)))

(defn- db-to-feed [db-entries]
  (let [e (first db-entries)
        {:keys [feed_title feed_description]} e]
    {:title feed_title :description feed_description :entries db-entries}))

(def app-routes
  (routes
   (GET "/" [] (str (main-page)))
   (GET "/rss/:name" [name]
     (println "showing feed page for" name)
     (->> (db/feed-with-entries name)
          db-to-feed
          (view/feed-page name)
          str))
   (GET  "/admin/rss/new" {token :anti-forgery-token} (str (view/admin-add-rss token)))

  ; these are strings when they come from form-params and keywords when coming as params
  ; also i need the :anti-forgery-token from the request probably to create a new request here...
   (POST "/admin/rss/add" {:keys [anti-forgery-token] {:strs [url name]} :form-params}
     (->> (pf/fetch url)
          (view/preview-rss-feed name url anti-forgery-token)
          (str)))

   (POST "/admin/rss" {{:strs [url name]} :form-params}
     (println "saving " url " as " name)
     (db/save-feed! url name)
     (rresp/redirect (str "/rss/" name)))

   (GET "/go" {{:keys [to id]} :params}
     (println to)
     (let [href (url-decode to)]
       (println id "to" href)
       (rresp/redirect href)))

   (route/not-found "Not Found")))
(defn wrap-strip-trailing-slash [handler]
  (fn [req]
    (let [uri (:uri req)]
      (if (and (> (count uri) 1) (str/ends-with? uri "/"))
        (handler (update req :uri #(str/replace % #"(?<!^)/+$" "")))
        (handler req)))))

(def site-handler
  (wrap-defaults #'app-routes site-defaults))

(def api-routes
  (context "/api" []
    (routes
     (POST "/login" {{:strs [user]} :json-params}
       (println "*****" user)
       (let [fingerprint (get user "fingerprint")]
         (println "fingerprint" fingerprint)
         (rresp/response {:user (user/get-or-create-user! fingerprint)})))
     (route/not-found (rresp/not-found {:error "API route not found"})))))

(def api-handler
  (-> api-routes
      wrap-json-response
      wrap-json-params
      (wrap-defaults api-defaults)))

(def app
  (-> (fn [req]
        (if (str/starts-with? (:uri req) "/api")
          (api-handler req)
          (site-handler req)))
      wrap-strip-trailing-slash))
