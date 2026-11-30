/*
 * Fork Maddos75/piko — téléchargeur de médias pour la nouvelle app X (12.20+, code com.x.*).
 *
 * Appelé par le patch "Download button (new X)" quand on appuie sur le compteur de vues
 * d'un post. Les classes de X sont brouillées : tout passe par la réflexion et par le
 * toString() des data classes Kotlin ("MediaContentVideo(mediaId=..., ...)"), qui lui
 * n'est pas brouillé.
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.twitter.xnew;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.util.Log;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@SuppressWarnings("unused")
public final class XMediaDownloader {
    private static final String TAG = "PikoXDownloader";
    private static final String FOLDER = "X";
    private static final int MAX_NODES = 4000;

    private static final Pattern MEDIA_ID = Pattern.compile("mediaId=([^,)\\s]+)");
    private static final Pattern IMAGE_URL = Pattern.compile("imageUrl=(https?://[^,\\s)]+)");
    private static final Pattern VARIANT = Pattern.compile(
            "MediaVariant\\(url=(https?://[^,\\s)]+), bitRate=([^,)]*), contentType=([^,)]*)\\)");

    private static WeakReference<Activity> currentActivity = new WeakReference<>(null);

    private XMediaDownloader() {
    }

    /** Appelé depuis MainActivity.onCreate (injecté par le patch). */
    public static void setActivity(Activity activity) {
        currentActivity = new WeakReference<>(activity);
    }

    private static final class MediaItem {
        final String id;
        final boolean isVideo;
        final String url;
        final String label;

        MediaItem(String id, boolean isVideo, String url, String label) {
            this.id = id;
            this.isVideo = isVideo;
            this.url = url;
            this.label = label;
        }
    }

    /**
     * Appelé quand on appuie sur le compteur de vues.
     *
     * @param presenter le presenter de la barre d'actions (contient le post).
     * @return true si on a géré l'appui (le post a des médias), false pour garder le comportement normal.
     */
    public static boolean onViewCountClicked(Object presenter) {
        try {
            List<MediaItem> items = collectMedia(presenter);
            if (items.isEmpty()) return false;

            Context context = findContext(presenter);
            Activity activity = context instanceof Activity ? (Activity) context : currentActivity.get();

            if (activity == null || activity.isFinishing()) {
                if (context != null) download(context, items);
                return context != null;
            }

            activity.runOnUiThread(() -> showDialog(activity, items));
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "onViewCountClicked failed", t);
            return false;
        }
    }

    // ---------------------------------------------------------------- dialog

    private static void showDialog(Activity activity, List<MediaItem> items) {
        try {
            if (items.size() == 1) {
                download(activity, items);
                return;
            }

            String[] labels = new String[items.size()];
            boolean[] checked = new boolean[items.size()];
            for (int i = 0; i < items.size(); i++) {
                labels[i] = items.get(i).label;
            }

            new AlertDialog.Builder(activity)
                    .setTitle("Télécharger les médias")
                    .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                    .setPositiveButton("Sélection", (d, w) -> {
                        List<MediaItem> selected = new ArrayList<>();
                        for (int i = 0; i < items.size(); i++) if (checked[i]) selected.add(items.get(i));
                        if (selected.isEmpty()) {
                            Toast.makeText(activity, "Aucun média sélectionné", Toast.LENGTH_SHORT).show();
                        } else {
                            download(activity, selected);
                        }
                    })
                    .setNeutralButton("Tout télécharger", (d, w) -> download(activity, items))
                    .setNegativeButton("Annuler", null)
                    .show();
        } catch (Throwable t) {
            Log.e(TAG, "showDialog failed", t);
            download(activity, items);
        }
    }

    // ---------------------------------------------------------------- download

    private static void download(Context context, List<MediaItem> items) {
        try {
            DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
            int index = 0;
            for (MediaItem item : items) {
                index++;
                String ext = item.isVideo ? "mp4" : imageExtension(item.url);
                String name = "X_" + sanitize(item.id) + "_" + System.currentTimeMillis() + "_" + index + "." + ext;

                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(item.url))
                        .setTitle(name)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, FOLDER + "/" + name);
                dm.enqueue(request);
            }
            String msg = items.size() == 1
                    ? "Téléchargement lancé (Téléchargements/X)"
                    : items.size() + " téléchargements lancés (Téléchargements/X)";
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Log.e(TAG, "download failed", t);
            try {
                Toast.makeText(context, "Échec du téléchargement : " + t.getMessage(), Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String sanitize(String s) {
        return s.replaceAll("[^A-Za-z0-9_-]", "");
    }

    private static String imageExtension(String url) {
        Matcher m = Pattern.compile("[?&]format=([a-zA-Z]+)").matcher(url);
        if (m.find()) return m.group(1);
        String path = Uri.parse(url).getPath();
        if (path != null) {
            int dot = path.lastIndexOf('.');
            if (dot >= 0 && dot < path.length() - 1) return path.substring(dot + 1);
        }
        return "jpg";
    }

    /** Version originale (pleine résolution) d'une image pbs.twimg.com. */
    static String originalImageUrl(String url) {
        try {
            Uri uri = Uri.parse(url);
            if (uri.getHost() == null || !uri.getHost().contains("twimg.com")) return url;
            String ext = imageExtension(url);
            String path = uri.getPath();
            if (path == null) return url;
            int dot = path.lastIndexOf('.');
            if (dot > path.lastIndexOf('/')) path = path.substring(0, dot);
            return uri.getScheme() + "://" + uri.getHost() + path + "?format=" + ext + "&name=orig";
        } catch (Throwable t) {
            return url;
        }
    }

    // ---------------------------------------------------------------- media lookup

    private static List<MediaItem> collectMedia(Object root) {
        Map<String, MediaItem> found = new LinkedHashMap<>();
        IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<>();
        ArrayDeque<Object> queue = new ArrayDeque<>();
        queue.add(root);
        int photos = 0;
        int videos = 0;

        while (!queue.isEmpty() && visited.size() < MAX_NODES) {
            Object obj = queue.poll();
            if (obj == null || visited.containsKey(obj)) continue;
            visited.put(obj, Boolean.TRUE);

            Class<?> cls = obj.getClass();
            String name = cls.getName();

            if (obj instanceof Collection) {
                for (Object o : (Collection<?>) obj) if (isInteresting(o)) queue.add(o);
                continue;
            }
            if (cls.isArray() && !cls.getComponentType().isPrimitive()) {
                int len = Array.getLength(obj);
                for (int i = 0; i < len; i++) {
                    Object o = Array.get(obj, i);
                    if (isInteresting(o)) queue.add(o);
                }
                continue;
            }

            if (name.startsWith("com.x.models") && isMediaClass(obj)) {
                String str;
                try {
                    str = String.valueOf(obj);
                } catch (Throwable t) {
                    str = "";
                }
                boolean video = str.startsWith("MediaContentVideo(") || str.startsWith("MediaContentGif(");
                boolean image = str.startsWith("MediaContentImage(");
                if (video || image) {
                    MediaItem item = parseMedia(str, video, video ? videos + 1 : photos + 1);
                    if (item != null && !found.containsKey(item.id)) {
                        found.put(item.id, item);
                        if (video) videos++;
                        else photos++;
                    }
                    continue; // ne pas descendre dans le média lui-même
                }
            }

            if (obj != root && !name.startsWith("com.x.models")) continue;

            for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                    try {
                        f.setAccessible(true);
                        Object value = f.get(obj);
                        if (isInteresting(value)) queue.add(value);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return new ArrayList<>(found.values());
    }

    /** Cache par classe : évite d'appeler toString() sur chaque objet (le post entier est énorme). */
    private static final Map<Class<?>, Boolean> MEDIA_CLASS_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    private static boolean isMediaClass(Object obj) {
        Class<?> cls = obj.getClass();
        Boolean cached = MEDIA_CLASS_CACHE.get(cls);
        if (cached != null) return cached;
        boolean result = false;
        // Les modèles de médias sont des data classes avec un champ booléen isDownloadable :
        // on ne teste toString() que pour les classes qui ont au moins un champ booléen et un champ String.
        boolean hasBoolean = false, hasString = false;
        for (Field f : cls.getDeclaredFields()) {
            if (f.getType() == boolean.class) hasBoolean = true;
            if (f.getType() == String.class) hasString = true;
        }
        if (hasBoolean && hasString) {
            try {
                String str = String.valueOf(obj);
                result = str.startsWith("MediaContentVideo(") || str.startsWith("MediaContentGif(")
                        || str.startsWith("MediaContentImage(");
            } catch (Throwable ignored) {
            }
        }
        MEDIA_CLASS_CACHE.put(cls, result);
        return result;
    }

    private static boolean isInteresting(Object o) {
        if (o == null) return false;
        if (o instanceof Collection) return true;
        Class<?> c = o.getClass();
        if (c.isArray()) return !c.getComponentType().isPrimitive();
        return c.getName().startsWith("com.x.models");
    }

    private static MediaItem parseMedia(String str, boolean video, int number) {
        Matcher idMatcher = MEDIA_ID.matcher(str);
        String id = idMatcher.find() ? idMatcher.group(1) : String.valueOf(str.hashCode());

        if (video) {
            String bestUrl = null;
            long bestRate = -1;
            Matcher m = VARIANT.matcher(str);
            while (m.find()) {
                String url = m.group(1);
                String type = m.group(3);
                if (!type.contains("mp4") && !url.contains(".mp4")) continue;
                long rate;
                try {
                    rate = Long.parseLong(m.group(2).trim());
                } catch (NumberFormatException e) {
                    rate = 0;
                }
                if (rate > bestRate) {
                    bestRate = rate;
                    bestUrl = url;
                }
            }
            if (bestUrl == null) return null;
            boolean gif = str.startsWith("MediaContentGif(");
            return new MediaItem(id, true, bestUrl, (gif ? "GIF " : "Vidéo ") + number);
        }

        Matcher m = IMAGE_URL.matcher(str);
        if (!m.find()) return null;
        return new MediaItem(id, false, originalImageUrl(m.group(1)), "Photo " + number);
    }

    private static Context findContext(Object presenter) {
        for (Class<?> c = presenter.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || !Context.class.isAssignableFrom(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(presenter);
                    if (v instanceof Context) return (Context) v;
                } catch (Throwable ignored) {
                }
            }
        }
        Activity a = currentActivity.get();
        return a;
    }
}
