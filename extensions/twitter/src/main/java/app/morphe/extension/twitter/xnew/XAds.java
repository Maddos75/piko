/*
 * Fork Maddos75/piko — blocage des pubs pour la nouvelle app X (12.20+).
 *
 * Appelé sur chaque élément de fil créé à partir de la réponse du serveur. Renvoie null (élément
 * ignoré, comme X le fait déjà pour les éléments inconnus) pour :
 *  - les éléments publicitaires (classes « UrtTimeline…Ad(...) ») ;
 *  - les posts, comptes, etc. sponsorisés (champ TimelinePromotedMetadata non nul) ;
 *  - les tendances et bandeaux sponsorisés de l'onglet Explorer (promotedTrendId non nul).
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.twitter.xnew;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@SuppressWarnings("unused")
public final class XAds {
    private static final String TAG = "PikoXAds";

    /** Nom de data class (début du toString) par classe : calculé une seule fois par classe. */
    private static final Map<Class<?>, String> CLASS_NAMES = new ConcurrentHashMap<>();
    /** Champs objet non statiques par classe. */
    private static final Map<Class<?>, List<Field>> FIELDS = new ConcurrentHashMap<>();

    private XAds() {
    }

    public static Object filter(Object item) {
        if (item == null) return null;
        try {
            String name = dataClassName(item);
            if (name.startsWith("UrtTimeline") && name.endsWith("Ad")) return null;

            if (isPromotedTrend(item, name)) return null;

            for (Field f : objectFields(item.getClass())) {
                Object value = f.get(item);
                if (value == null) continue;
                String valueName = dataClassName(value);
                if (valueName.equals("TimelinePromotedMetadata")) return null;
                if (isPromotedTrend(value, valueName)) return null;
            }
        } catch (Throwable t) {
            Log.e(TAG, "filter failed", t);
        }
        return item;
    }

    /** Tendance / bandeau Explorer sponsorisé : EventSummary(promotedTrendId=…) ou Trend(promotedTrendId=…). */
    private static boolean isPromotedTrend(Object obj, String name) {
        if (!name.equals("EventSummary") && !name.equals("Trend")) return false;
        try {
            String s = String.valueOf(obj);
            String prefix = name + "(promotedTrendId=";
            return s.startsWith(prefix) && !s.startsWith(prefix + "null");
        } catch (Throwable t) {
            return false;
        }
    }

    private static String dataClassName(Object obj) {
        Class<?> cls = obj.getClass();
        String cached = CLASS_NAMES.get(cls);
        if (cached != null) return cached;
        String name = "";
        if (cls.getName().startsWith("com.x.")) {
            try {
                String s = String.valueOf(obj);
                int paren = s.indexOf('(');
                if (paren > 0 && paren < 80) name = s.substring(0, paren);
            } catch (Throwable ignored) {
            }
        }
        CLASS_NAMES.put(cls, name);
        return name;
    }

    private static List<Field> objectFields(Class<?> cls) {
        List<Field> cached = FIELDS.get(cls);
        if (cached != null) return cached;
        List<Field> fields = new ArrayList<>();
        for (Field f : cls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
            if (!f.getType().getName().startsWith("com.x.")) continue;
            try {
                f.setAccessible(true);
                fields.add(f);
            } catch (Throwable ignored) {
            }
        }
        FIELDS.put(cls, fields);
        return fields;
    }
}
