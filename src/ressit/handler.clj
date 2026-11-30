(ns ressit.handler
  (:require [compojure.core :refer :all]
            [compojure.route :as route]
            [compojure.coercions :refer [as-int]]
            ;[hiccup.middleware :refer [wrap-base-url]]
            [ring.middleware.defaults :refer [api-defaults site-defaults wrap-defaults]]
            [ring.middleware.json :refer [wrap-json-response wrap-json-params]]
            [ring.util.response :as rresp]
            [clojure.string :as str]
            [ressit.views :as view]
            [ressit.user :as user]
            [ressit.crawler :refer [fix-contents]]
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
   (POST "/admin/rss/add" {:keys [anti-forgery-token] {:strs [url name]} :form-params}
     (->> (pf/fetch url)
          (fix-contents)
          (view/preview-rss-feed name url anti-forgery-token)
          (str)))

   (POST "/admin/rss" {{:strs [url name title description]} :form-params}
     (println "saving " url " as " name)
     (db/save-feed! url name title description)
     (rresp/redirect (str "/rss/" name) :see-other))

   (GET "/go" [to :<< as-int fp]
     (if-not to
       (route/not-found "Entry not found")
       (when (not (str/blank? fp))
         (if-let [link (:link (try (db/view-entry! to fp)
                                   (catch Exception e
                                     (println "view record failed:" (.getMessage e))
                                     (db/get-entry to))))]
           (rresp/redirect link)
           (route/not-found "Entry not found")))))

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
       (if-let [fingerprint (get user "fingerprint")]
         (rresp/response {:user (user/get-or-create-user! fingerprint)})
         (rresp/response {:status 400 :body {:error "Invalid fingerprint"}})))
     (route/not-found (rresp/not-found {:error "API route not found"})))))

(def api-handler
  (-> api-routes
      wrap-json-response
      wrap-json-params
      (wrap-defaults api-defaults)))

(def app
  (-> (fn [req]
        (if (str/starts-with? (:uri req) "/api/")
          (api-handler req)
          (site-handler req)))
      wrap-strip-trailing-slash))
