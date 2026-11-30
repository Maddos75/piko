/*
 * Fork Maddos75/piko — patch pour la nouvelle app X (12.20+, code com.x.*).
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
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

/**
 * Les modèles de médias de la nouvelle app X sont des data classes Kotlin dont le toString()
 * ressemble à "MediaContentVideo(mediaId=..., isDownloadable=..., ...)". Le champ
 * isDownloadable vient du serveur (réglage du créateur) et décide si l'option
 * « Télécharger » apparaît quand on reste appuyé sur un média.
 */
private val MEDIA_MODEL_PREFIXES =
    setOf(
        "MediaContentVideo(mediaId=",
        "MediaContentImage(mediaId=",
        "MediaContentGif(mediaId=",
    )
private const val DOWNLOADABLE_LABEL = ", isDownloadable="

private fun Instruction.stringOrNull(): String? =
    if (opcode == Opcode.CONST_STRING || opcode == Opcode.CONST_STRING_JUMBO) {
        ((this as ReferenceInstruction).reference as? StringReference)?.string
    } else {
        null
    }

private fun Instruction.fieldKeyOrNull(): String? =
    ((this as? ReferenceInstruction)?.reference as? FieldReference)?.let {
        "${it.definingClass}->${it.name}:${it.type}"
    }

private fun Method.signatureKey() = "$name(${parameterTypes.joinToString("")})$returnType"

@Suppress("unused")
val unlockMediaDownloadNewXPatch =
    patch(
        name = "Unlock media download (new X)",
        description =
            "Pour la nouvelle app X (12.20+). Force toutes les vidéos, GIF et images à être " +
                "téléchargeables depuis le menu d'appui long, même quand le créateur l'a désactivé.",
    ) {
        compatibleWith(COMPATIBILITY_X_NEW)

        execute {
            // 1. Trouver le champ isDownloadable de chaque modèle de média.
            val downloadableFields = mutableSetOf<String>()

            classDefForEach { classDef ->
                val toString =
                    classDef.methods.firstOrNull {
                        it.name == "toString" && it.parameterTypes.isEmpty() && it.returnType == "Ljava/lang/String;"
                    } ?: return@classDefForEach
                val instructions = toString.implementation?.instructions?.toList() ?: return@classDefForEach

                if (instructions.none { it.stringOrNull() in MEDIA_MODEL_PREFIXES }) return@classDefForEach

                val labelIndex = instructions.indexOfFirst { it.stringOrNull() == DOWNLOADABLE_LABEL }
                if (labelIndex < 0) return@classDefForEach

                instructions
                    .drop(labelIndex)
                    .firstOrNull { it.opcode == Opcode.IGET_BOOLEAN }
                    ?.fieldKeyOrNull()
                    ?.let(downloadableFields::add)
            }

            if (downloadableFields.isEmpty()) {
                throw PatchException("isDownloadable field not found in media models")
            }

            // 2. Repérer toutes les méthodes qui lisent ce champ.
            val readers = mutableMapOf<String, MutableSet<String>>()

            classDefForEach { classDef ->
                classDef.methods.forEach { method ->
                    val reads =
                        method.implementation?.instructions?.any {
                            it.opcode == Opcode.IGET_BOOLEAN && it.fieldKeyOrNull() in downloadableFields
                        } ?: false
                    if (reads) readers.getOrPut(classDef.type) { mutableSetOf() }.add(method.signatureKey())
                }
            }

            // 3. Après chaque lecture, forcer la valeur lue à true.
            //    Le registre écrasé est celui qui vient de recevoir la valeur : aucun autre effet.
            var patchedReads = 0

            readers.forEach { (classType, signatures) ->
                mutableClassDefBy(classType).methods
                    .filter { it.signatureKey() in signatures }
                    .forEach { method ->
                        val indexes =
                            method.instructions.mapIndexedNotNull { index, instruction ->
                                index.takeIf {
                                    instruction.opcode == Opcode.IGET_BOOLEAN &&
                                        instruction.fieldKeyOrNull() in downloadableFields
                                }
                            }

                        indexes.sortedDescending().forEach { index ->
                            val register = method.getInstruction<TwoRegisterInstruction>(index).registerA
                            method.addInstruction(index + 1, "const/16 v$register, 0x1")
                            patchedReads++
                        }
                    }
            }

            if (patchedReads == 0) {
                throw PatchException("No read of the isDownloadable field was patched")
            }
        }
    }
