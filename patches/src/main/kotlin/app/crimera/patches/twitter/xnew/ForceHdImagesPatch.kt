/*
 * Fork Maddos75/piko — patch pour la nouvelle app X (12.20+, code com.x.*).
 *
 * La nouvelle app choisit la taille des images pbs.twimg.com/media selon la place à l'écran
 * et le réglage « économie de données » (tiny, 240x240, ..., small, medium, large), et la
 * visionneuse s'arrête à « large ». Ce patch force toujours la meilleure qualité :
 *  - visionneuse plein écran : « 4096x4096 » (quasi original) au lieu de « large » ;
 *  - dans le fil, X choisit selon la place à l'écran, sans dégradation « économie de données »
 *    (réglage forcé par « Force HD videos »).
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.twitter.xnew

import app.crimera.patches.twitter.utils.Constants.COMPATIBILITY_X_NEW
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private fun com.android.tools.smali.dexlib2.iface.instruction.Instruction.stringOrNull(): String? =
    ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

@Suppress("unused")
val forceHdImagesNewXPatch =
    patch(
        name = "Force HD images (new X)",
        description =
            "Pour la nouvelle app X (12.20+). Affiche toujours les images en haute définition " +
                "(plein écran : 4096x4096, quasi original).",
    ) {
        compatibleWith(COMPATIBILITY_X_NEW)

        execute {
            // Classe qui contient la table des tailles d'image ("900x900", "4096x4096", ...).
            var sizeClass: String? = null
            classDefForEach { classDef ->
                if (sizeClass != null) return@classDefForEach
                val strings =
                    classDef.methods.flatMap { m ->
                        m.implementation?.instructions?.mapNotNull { it.stringOrNull() } ?: emptyList()
                    }.toSet()
                if ("900x900" in strings && "4096x4096" in strings && "https://pbs.twimg.com/media/" in strings) {
                    sizeClass = classDef.type
                }
            }
            val mutableClass = mutableClassDefBy(sizeClass ?: throw PatchException("Image size class not found"))

            var viewerPatched = 0

            mutableClass.methods.forEach { method ->
                val params = method.parameterTypes.map { it.toString() }

                // 1. Fil : on laisse X choisir la taille selon la place à l'écran. Avec « Force HD videos »,
                //    le réglage haute qualité est forcé, donc X ne dégrade plus. Forcer « large » partout
                //    consommait trop de mémoire (Android fermait l'app en arrière-plan).

                // 2. URL plein écran d'un modèle d'image : static (Image) -> String avec "large".
                if (AccessFlags.STATIC.isSet(method.accessFlags) &&
                    method.returnType == "Ljava/lang/String;" &&
                    params.size == 1 && params[0].startsWith("L") && params[0] != "Ljava/lang/String;"
                ) {
                    val index = method.instructions.indexOfFirst { it.opcode == Opcode.CONST_STRING && it.stringOrNull() == "large" }
                    if (index >= 0) {
                        val register = method.getInstruction<OneRegisterInstruction>(index).registerA
                        method.replaceInstruction(index, "const-string v$register, \"4096x4096\"")
                        viewerPatched++
                    }
                }
            }

            if (viewerPatched == 0) throw PatchException("Full screen image size not found")
        }
    }
