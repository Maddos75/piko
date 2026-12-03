/*
 * Fork Maddos75/piko — patch pour la nouvelle app X (12.20+, code com.x.*).
 *
 * Quand on revient dans X après quelques minutes en arrière-plan, l'app ferme ce qui était ouvert
 * (post, vidéo, résultats de recherche…) et renvoie à l'écran principal ou à l'accueil. C'est
 * piloté par des « feature switches » envoyés par le serveur. Ce patch force leur valeur :
 *  - android_home_back_reset_to_home_screen_on_app_restart_enabled      -> false
 *  - android_home_back_reset_to_home_screen_on_app_restart_min_background_minutes -> 0 (désactivé)
 *  - android_home_back_open_for_you_on_app_restart_enabled              -> false
 *  - home_timeline_navigation_min_background_minutes                    -> jamais
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.twitter.xnew

import app.crimera.patches.twitter.utils.Constants.COMPATIBILITY_X_NEW
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

/** Valeur forcée pour chaque feature switch (booléens : 0 = false). */
private val OVERRIDES =
    mapOf(
        "android_home_back_reset_to_home_screen_on_app_restart_enabled" to 0,
        "android_home_back_reset_to_home_screen_on_app_restart_min_background_minutes" to 0,
        "android_home_back_open_for_you_on_app_restart_enabled" to 0,
        "home_timeline_navigation_min_background_minutes" to Int.MAX_VALUE,
    )

private val GETTERS = setOf("getBoolean", "getInt", "peekBoolean", "peekInt")

@Suppress("unused")
val keepScreenOnReturnNewXPatch =
    patch(
        name = "Keep screen on return (new X)",
        description =
            "Pour la nouvelle app X (12.20+). En revenant dans l'app après quelques minutes, on reste là " +
                "où on était (post, vidéo, recherche…) au lieu d'être renvoyé à l'accueil.",
    ) {
        compatibleWith(COMPATIBILITY_X_NEW)

        execute {
            fun Any?.string() = ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

            val classes = mutableSetOf<String>()
            classDefForEach { classDef ->
                if (!classDef.type.startsWith("Lcom/x/")) return@classDefForEach
                val uses =
                    classDef.methods.any { m ->
                        m.implementation?.instructions?.any { it.string() in OVERRIDES } == true
                    }
                if (uses) classes += classDef.type
            }

            var patched = 0
            classes.forEach { type ->
                mutableClassDefBy(type).methods.filter { it.implementation != null }.forEach { method ->
                    val instructions = method.instructions
                    val hits = mutableListOf<Pair<Int, Int>>() // (index du move-result, valeur)

                    instructions.forEachIndexed { index, ins ->
                        if (ins.opcode != Opcode.INVOKE_INTERFACE && ins.opcode != Opcode.INVOKE_VIRTUAL) return@forEachIndexed
                        val ref = (ins as ReferenceInstruction).reference as MethodReference
                        if (ref.name !in GETTERS) return@forEachIndexed
                        if (ref.parameterTypes.firstOrNull()?.toString() != "Ljava/lang/String;") return@forEachIndexed
                        val keyRegister = (ins as? FiveRegisterInstruction)?.registerD ?: return@forEachIndexed

                        // Dernière chaîne chargée dans le registre de la clé avant l'appel.
                        val key =
                            (index - 1 downTo maxOf(0, index - 150)).asSequence()
                                .map { instructions[it] }
                                .firstOrNull {
                                    it.opcode == Opcode.CONST_STRING && (it as OneRegisterInstruction).registerA == keyRegister
                                }.string() ?: return@forEachIndexed
                        val value = OVERRIDES[key] ?: return@forEachIndexed

                        val next = instructions.getOrNull(index + 1) ?: return@forEachIndexed
                        if (next.opcode != Opcode.MOVE_RESULT) return@forEachIndexed
                        hits += (index + 1) to value
                    }

                    hits.sortedByDescending { it.first }.forEach { (moveIndex, value) ->
                        val register = method.getInstruction<OneRegisterInstruction>(moveIndex).registerA
                        method.addInstruction(moveIndex + 1, "const v$register, $value")
                        patched++
                    }
                }
            }

            if (patched == 0) throw PatchException("Background reset feature switches not found")
        }
    }
