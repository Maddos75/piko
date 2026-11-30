/*
 * Fork Maddos75/piko — liens de partage propres pour la nouvelle app X (12.20+).
 *
 * Transforme les liens de posts copiés ou partagés :
 *   https://x.com/user/status/123?s=20&t=abc  ->  https://fxtwitter.com/user/status/123
 * Les paramètres de pistage sont retirés et le domaine remplacé par fxtwitter.com, qui affiche
 * correctement images et vidéos dans Discord, Telegram, WhatsApp, etc.
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.twitter.xnew;

import android.content.ClipData;
import android.content.Intent;
import android.util.Log;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@SuppressWarnings("unused")
public final class XLinks {
    private static final String TAG = "PikoXLinks";
    private static final String DOMAIN = "fxtwitter.com";

    private static final Pattern STATUS_LINK = Pattern.compile(
            "https?://(?:www\\.|mobile\\.)?(?:x|twitter)\\.com/([A-Za-z0-9_]+|i(?:/web)?)/status/(\\d+)"
                    + "((?:/(?:photo|video)/\\d+)?)"
                    + "(?:[?#][^\\s]*)?");

    private XLinks() {
    }

    public static String cleanString(String text) {
        if (text == null || text.isEmpty()) return text;
        try {
            if (!text.contains("x.com/") && !text.contains("twitter.com/")) return text;
            Matcher m = STATUS_LINK.matcher(text);
            StringBuffer out = new StringBuffer();
            while (m.find()) {
                String user = m.group(1);
                if (user.equals("i/web")) user = "i"; // i/web/status -> i/status
                String replacement = "https://" + DOMAIN + "/" + user + "/status/" + m.group(2) + m.group(3);
                m.appendReplacement(out, Matcher.quoteReplacement(replacement));
            }
            m.appendTail(out);
            return out.toString();
        } catch (Throwable t) {
            Log.e(TAG, "cleanString failed", t);
            return text;
        }
    }

    public static CharSequence cleanText(CharSequence text) {
        if (text == null) return null;
        String original = text.toString();
        String cleaned = cleanString(original);
        return original.equals(cleaned) ? text : cleaned;
    }

    // Remplaçants des appels de X (même signature, receveur en 1er paramètre).

    public static ClipData newPlainText(CharSequence label, CharSequence text) {
        return ClipData.newPlainText(label, cleanText(text));
    }

    public static Intent putExtra(Intent intent, String name, String value) {
        return intent.putExtra(name, cleanString(value));
    }

    public static Intent putExtra(Intent intent, String name, CharSequence value) {
        return intent.putExtra(name, cleanText(value));
    }
}
