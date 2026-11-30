/*
 * Fork Maddos75/piko — patch pour la nouvelle app X (12.20+, code com.x.*).
 *
 * La qualité des vidéos dépend des réglages « Utilisation des données » de X, stockés dans
 * DataSaverSettings(highQualityImagesSetting, highQualityVideosSetting, autoPlaySetting,
 * isDataSaverOn). Ce patch force, à chaque création de ces réglages :
 *  - vidéos et images haute qualité : « Wi-Fi et données mobiles » ;
 *  - économiseur de données : désactivé.
 * Le réglage de lecture automatique n'est pas touché.
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.twitter.xnew

import app.crimera.patches.twitter.utils.Constants.COMPATIBILITY_X_NEW
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val HIGH_QUALITY_ALWAYS = "WifiAndMobileData"

@Suppress("unused")
val forceHdVideosNewXPatch =
    patch(
        name = "Force HD videos (new X)",
        description =
            "Pour la nouvelle app X (12.20+). Vidéos et images toujours en haute qualité, même en " +
                "données mobiles, et économiseur de données désactivé.",
    ) {
        compatibleWith(COMPATIBILITY_X_NEW)

        execute {
            var settingsType: String? = null
            classDefForEach { classDef ->
                if (settingsType != null) return@classDefForEach
                val toString = classDef.methods.firstOrNull { it.name == "toString" && it.parameterTypes.isEmpty() }
                val found =
                    toString?.implementation?.instructions?.any {
                        ((it as? ReferenceInstruction)?.reference as? StringReference)?.string ==
                            "DataSaverSettings(highQualityImagesSetting="
                    } == true
                if (found) settingsType = classDef.type
            }
            val settings = mutableClassDefBy(settingsType ?: throw PatchException("DataSaverSettings not found"))

            var patched = 0
            settings.methods.filter { it.name == "<init>" }.forEach { ctor ->
                val params = ctor.parameterTypes.map { it.toString() }
                // (qualitéImages, qualitéVidéos, lectureAuto, économiseur)
                if (params.size != 4 || params[3] != "Z") return@forEach
                if (params[0] != params[1] || params[1] != params[2]) return@forEach
                val enumType = params[0]
                val enumClass = classDefByOrNull(enumType) ?: return@forEach
                if (enumClass.fields.none { it.name == HIGH_QUALITY_ALWAYS }) return@forEach

                ctor.addInstructions(
                    0,
                    """
                    sget-object p1, $enumType->$HIGH_QUALITY_ALWAYS:$enumType
                    sget-object p2, $enumType->$HIGH_QUALITY_ALWAYS:$enumType
                    const/16 p4, 0x0
                    """.trimIndent(),
                )
                patched++
            }
            if (patched == 0) throw PatchException("DataSaverSettings constructor not found")
        }
    }
