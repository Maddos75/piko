/*
 * Fork Maddos75/piko — téléchargeur de médias pour la nouvelle app X (12.20+, code com.x.*).
 *
 * Appelé par le patch "Download button (new X)" : bouton de téléchargement ajouté après le
 * signet dans la barre d'actions des posts. Les classes de X sont brouillées : tout passe par la réflexion et par le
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

    private static final class Variant {
        final String url;
        final long bitrate;
        final int height;

        Variant(String url, long bitrate, int height) {
            this.url = url;
            this.bitrate = bitrate;
            this.height = height;
        }
    }

    private static final class MediaItem {
        final String id;
        final boolean isVideo;
        final String url;
        final String label;
        /** Variantes mp4 triées de la meilleure à la moins bonne (vidéos/GIF uniquement). */
        final List<Variant> variants;

        MediaItem(String id, boolean isVideo, String url, String label, List<Variant> variants) {
            this.id = id;
            this.isVideo = isVideo;
            this.url = url;
            this.label = label;
            this.variants = variants;
        }

        MediaItem withUrl(String newUrl) {
            return new MediaItem(id, isVideo, newUrl, label, variants);
        }
    }

    private static final Pattern RESOLUTION = Pattern.compile("/(\\d{2,5})x(\\d{2,5})/");

    private static int heightOf(String url) {
        Matcher m = RESOLUTION.matcher(url);
        if (!m.find()) return 0;
        try {
            int w = Integer.parseInt(m.group(1));
            int h = Integer.parseInt(m.group(2));
            return Math.min(w, h); // 1280x720 et 720x1280 -> 720p
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- bouton dans la barre

    /** Nom de la constante d'action réutilisée pour notre bouton (voir DownloadButtonPatch). */
    private static final String DOWNLOAD_ACTION = "TwitterShare";

    private static WeakReference<Object> pendingPresenter = new WeakReference<>(null);
    private static final Map<Object, Boolean> HAS_MEDIA =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /** Appelé juste avant que le presenter de la barre construise son état. */
    public static void setPendingPresenter(Object presenter) {
        pendingPresenter = new WeakReference<>(presenter);
    }

    /**
     * Ajoute l'entrée « télécharger » après le signet si le post contient des médias.
     * Reçoit et renvoie la liste d'entrées de la barre (une java.util.List).
     */
    public static Object addDownloadEntry(Object entries) {
        try {
            Object presenter = pendingPresenter.get();
            if (presenter == null || !(entries instanceof List)) return entries;
            List<?> list = (List<?>) entries;
            if (list.isEmpty()) return entries;

            Boolean hasMedia = HAS_MEDIA.get(presenter);
            if (hasMedia == null) {
                hasMedia = !collectMedia(presenter).isEmpty();
                HAS_MEDIA.put(presenter, hasMedia);
            }
            if (!hasMedia) return entries;

            Object sample = list.get(0);
            Field actionField = null;
            for (Field f : sample.getClass().getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType().isEnum()) {
                    actionField = f;
                    break;
                }
            }
            if (actionField == null) return entries;
            actionField.setAccessible(true);

            int insertAt = -1;
            int shareIndex = -1;
            for (int i = 0; i < list.size(); i++) {
                Object action = actionField.get(list.get(i));
                String name = action instanceof Enum ? ((Enum<?>) action).name() : "";
                if (DOWNLOAD_ACTION.equals(name)) return entries; // déjà présent
                if (name.equals("AddToBookmarks") || name.equals("RemoveFromBookmarks")) insertAt = i + 1;
                if (name.equals("Share") && shareIndex < 0) shareIndex = i;
            }
            if (insertAt < 0) insertAt = shareIndex >= 0 ? shareIndex : list.size();

            Object entry = newEntry(sample.getClass(), actionField.getType());
            if (entry == null) return entries;

            ArrayList<Object> result = new ArrayList<>(list);
            result.add(insertAt, entry);
            return result;
        } catch (Throwable t) {
            Log.e(TAG, "addDownloadEntry failed", t);
            return entries;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object newEntry(Class<?> entryClass, Class<?> enumClass) throws Exception {
        Object action = Enum.valueOf((Class<Enum>) enumClass, DOWNLOAD_ACTION);
        for (java.lang.reflect.Constructor<?> c : entryClass.getDeclaredConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length == 3 && p[0] == enumClass && p[1] == Long.class && p[2] == boolean.class) {
                c.setAccessible(true);
                return c.newInstance(action, null, true);
            }
        }
        return null;
    }

    /** Clic sur notre bouton dans la barre. */
    public static void onDownloadButtonClicked(Object presenter) {
        try {
            List<MediaItem> items = collectMedia(presenter);
            Context context = findContext(presenter);
            Activity activity = context instanceof Activity ? (Activity) context : currentActivity.get();
            Context toastContext = activity != null ? activity : context;

            if (items.isEmpty()) {
                if (toastContext != null) {
                    Toast.makeText(toastContext, "Aucun média à télécharger", Toast.LENGTH_SHORT).show();
                }
                return;
            }
            if (activity == null || activity.isFinishing()) {
                if (context != null) download(context, items);
                return;
            }
            activity.runOnUiThread(() -> showDialog(activity, items));
        } catch (Throwable t) {
            Log.e(TAG, "onDownloadButtonClicked failed", t);
        }
    }

    // ---------------------------------------------------------------- dialog

    private static void showDialog(Activity activity, List<MediaItem> items) {
        try {
            if (items.size() == 1) {
                askQualityThenDownload(activity, items);
                return;
            }

            String[] labels = new String[items.size()];
            boolean[] checked = new boolean[items.size()];
            for (int i = 0; i < items.size(); i++) {
                labels[i] = items.get(i).label;
                checked[i] = true; // tout est coché par défaut : « Télécharger » = tout
            }

            AlertDialog dialog = new AlertDialog.Builder(activity)
                    .setTitle("Télécharger (" + items.size() + " médias)")
                    .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                    .setPositiveButton("Télécharger", (d, w) -> {
                        List<MediaItem> selected = new ArrayList<>();
                        for (int i = 0; i < items.size(); i++) if (checked[i]) selected.add(items.get(i));
                        if (selected.isEmpty()) {
                            Toast.makeText(activity, "Aucun média sélectionné", Toast.LENGTH_SHORT).show();
                        } else {
                            askQualityThenDownload(activity, selected);
                        }
                    })
                    .setNeutralButton("Tout", (d, w) -> askQualityThenDownload(activity, items))
                    .setNegativeButton("Annuler", null)
                    .create();
            dialog.show();
        } catch (Throwable t) {
            Log.e(TAG, "showDialog failed", t);
            download(activity, items);
        }
    }

    // ---------------------------------------------------------------- qualité vidéo

    /** Si des vidéos ont plusieurs qualités, demande laquelle, puis télécharge. */
    private static void askQualityThenDownload(Activity activity, List<MediaItem> items) {
        java.util.TreeSet<Integer> heights = new java.util.TreeSet<>(java.util.Collections.reverseOrder());
        for (MediaItem item : items) {
            if (!item.isVideo || item.variants.size() < 2) continue;
            for (Variant v : item.variants) if (v.height > 0) heights.add(v.height);
        }
        if (heights.size() < 2) {
            download(activity, items);
            return;
        }

        List<Integer> options = new ArrayList<>(heights);
        String[] labels = new String[options.size()];
        for (int i = 0; i < options.size(); i++) {
            int h = options.get(i);
            labels[i] = h + "p" + (i == 0 ? " (meilleure)" : "");
        }

        try {
            new AlertDialog.Builder(activity)
                    .setTitle("Qualité vidéo")
                    .setItems(labels, (d, which) -> download(activity, withQuality(items, options.get(which))))
                    .setNegativeButton("Annuler", null)
                    .show();
        } catch (Throwable t) {
            Log.e(TAG, "quality dialog failed", t);
            download(activity, items);
        }
    }

    /** Pour chaque vidéo : la meilleure variante dont la hauteur ne dépasse pas [maxHeight]. */
    private static List<MediaItem> withQuality(List<MediaItem> items, int maxHeight) {
        List<MediaItem> result = new ArrayList<>();
        for (MediaItem item : items) {
            if (!item.isVideo || item.variants.isEmpty()) {
                result.add(item);
                continue;
            }
            Variant chosen = null;
            for (Variant v : item.variants) { // triées de la meilleure à la moins bonne
                if (v.height <= maxHeight) {
                    chosen = v;
                    break;
                }
            }
            if (chosen == null) chosen = item.variants.get(item.variants.size() - 1);
            result.add(item.withUrl(chosen.url));
        }
        return result;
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

    private static final Pattern MEDIA_PATH = Pattern.compile("/media/([A-Za-z0-9_-]+)(?:\\.([A-Za-z]+))?");

    /** Version originale (pleine résolution) d'une image pbs.twimg.com/media/... */
    static String originalImageUrl(String url) {
        try {
            Uri uri = Uri.parse(url);
            String path = uri.getPath();
            if (path == null) return url;
            Matcher m = MEDIA_PATH.matcher(path);
            if (!m.find()) return url;
            String id = m.group(1);
            String format = uri.getQueryParameter("format");
            if (format == null || format.isEmpty()) format = m.group(2);
            if (format == null || format.isEmpty() || format.equalsIgnoreCase("webp")) format = "jpg";
            return "https://pbs.twimg.com/media/" + id + "?format=" + format.toLowerCase() + "&name=orig";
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
            List<Variant> variants = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            Matcher m = VARIANT.matcher(str);
            while (m.find()) {
                String url = m.group(1);
                String type = m.group(3);
                if (!type.contains("mp4") && !url.contains(".mp4")) continue;
                if (!seen.add(url)) continue;
                long rate;
                try {
                    rate = Long.parseLong(m.group(2).trim());
                } catch (NumberFormatException e) {
                    rate = 0;
                }
                variants.add(new Variant(url, rate, heightOf(url)));
            }
            if (variants.isEmpty()) return null;
            java.util.Collections.sort(variants, (a, b) -> {
                if (a.height != b.height) return Integer.compare(b.height, a.height);
                return Long.compare(b.bitrate, a.bitrate);
            });
            boolean gif = str.startsWith("MediaContentGif(");
            return new MediaItem(id, true, variants.get(0).url, (gif ? "GIF " : "Vidéo ") + number, variants);
        }

        Matcher m = IMAGE_URL.matcher(str);
        if (!m.find()) return null;
        return new MediaItem(id, false, originalImageUrl(m.group(1)), "Photo " + number, java.util.Collections.emptyList());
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
