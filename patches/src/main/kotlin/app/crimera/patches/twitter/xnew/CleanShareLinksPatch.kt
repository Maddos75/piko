/*
 * Fork Maddos75/piko — patch pour la nouvelle app X (12.20+, code com.x.*).
 *
 * Liens de posts propres : à chaque copie dans le presse-papiers (partout dans l'app) et à
 * chaque partage vers une autre app (paquet de partage de X), le texte passe par XLinks :
 * paramètres de pistage retirés et domaine remplacé par fxtwitter.com.
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.twitter.xnew

import app.crimera.patches.twitter.misc.extension.sharedExtensionPatch
import app.crimera.patches.twitter.utils.Constants.COMPATIBILITY_X_NEW
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val LINKS = "Lapp/morphe/extension/twitter/xnew/XLinks;"

/** Appel visé (classe, nom, paramètres). */
private data class Sink(val definingClass: String, val name: String, val params: List<String>, val argIndex: Int)

private val CLIPBOARD_SINK =
    Sink("Landroid/content/ClipData;", "newPlainText", listOf("Ljava/lang/CharSequence;", "Ljava/lang/CharSequence;"), 1)

// putExtra(key, value) : registres = intent, key, value
private val SHARE_SINKS =
    listOf(
        Sink("Landroid/content/Intent;", "putExtra", listOf("Ljava/lang/String;", "Ljava/lang/String;"), 2),
        Sink("Landroid/content/Intent;", "putExtra", listOf("Ljava/lang/String;", "Ljava/lang/CharSequence;"), 2),
    )

@Suppress("unused")
val cleanShareLinksNewXPatch =
    patch(
        name = "Clean share links (new X)",
        description =
            "Pour la nouvelle app X (12.20+). Liens copiés ou partagés sans pistage et en fxtwitter.com " +
                "(aperçu des vidéos et images sur Discord, Telegram, WhatsApp…).",
    ) {
        compatibleWith(COMPATIBILITY_X_NEW)
        dependsOn(sharedExtensionPatch)

        execute {
            fun matches(ref: MethodReference, sink: Sink) =
                ref.definingClass == sink.definingClass && ref.name == sink.name &&
                    ref.parameterTypes.map { it.toString() } == sink.params

            // Classes concernées : presse-papiers partout dans com/x, partage seulement dans com/x/share.
            val targets = mutableMapOf<String, MutableList<Sink>>()
            classDefForEach { classDef ->
                if (!classDef.type.startsWith("Lcom/x/")) return@classDefForEach
                val isShare = classDef.type.startsWith("Lcom/x/share/")
                classDef.methods.forEach { method ->
                    method.implementation?.instructions?.forEach { ins ->
                        val ref = (ins as? ReferenceInstruction)?.reference as? MethodReference ?: return@forEach
                        if (matches(ref, CLIPBOARD_SINK)) targets.getOrPut(classDef.type) { mutableListOf() }.add(CLIPBOARD_SINK)
                        if (isShare) SHARE_SINKS.filter { matches(ref, it) }.forEach {
                            targets.getOrPut(classDef.type) { mutableListOf() }.add(it)
                        }
                    }
                }
            }

            var patched = 0
            targets.forEach { (type, sinks) ->
                val sinkSet = sinks.toSet()
                mutableClassDefBy(type).methods.filter { it.implementation != null }.forEach { method ->
                    val hits =
                        method.instructions.mapIndexedNotNull { index, ins ->
                            val ref = (ins as? ReferenceInstruction)?.reference as? MethodReference ?: return@mapIndexedNotNull null
                            sinkSet.firstOrNull { matches(ref, it) }?.let { index to it }
                        }
                    hits.forEach { (index, sink) ->
                        // On remplace l'appel par notre méthode statique de même signature
                        // (receveur en 1er paramètre pour putExtra) : registres et types inchangés.
                        val ins = method.getInstruction(index)
                        val replacement =
                            if (sink.definingClass == "Landroid/content/ClipData;") {
                                "$LINKS->newPlainText(Ljava/lang/CharSequence;Ljava/lang/CharSequence;)Landroid/content/ClipData;"
                            } else {
                                "$LINKS->putExtra(Landroid/content/Intent;${sink.params.joinToString("")})Landroid/content/Intent;"
                            }
                        val registers =
                            when (ins) {
                                is RegisterRangeInstruction ->
                                    "{v${ins.startRegister} .. v${ins.startRegister + ins.registerCount - 1}}"
                                is FiveRegisterInstruction ->
                                    listOf(ins.registerC, ins.registerD, ins.registerE, ins.registerF, ins.registerG)
                                        .take(ins.registerCount).joinToString(", ", "{", "}") { "v$it" }
                                else -> return@forEach
                            }
                        val opcode = if (ins is RegisterRangeInstruction) "invoke-static/range" else "invoke-static"
                        method.replaceInstruction(index, "$opcode $registers, $replacement")
                        patched++
                    }
                }
            }

            if (patched == 0) throw PatchException("No copy/share call found")
        }
    }
