/*
 * Fork Maddos75/piko — patch pour la nouvelle app X (12.20+, code com.x.*).
 *
 * Les éléments du fil (posts, comptes, pubs…) sont créés par des fonctions de conversion
 * « réponse serveur -> élément » qui peuvent déjà renvoyer null (élément ignoré). Après chaque
 * appel à ces fonctions, on passe l'élément par XAds.filter, qui renvoie null pour les pubs et
 * le contenu sponsorisé.
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.twitter.xnew

import app.crimera.patches.twitter.misc.extension.sharedExtensionPatch
import app.crimera.patches.twitter.utils.Constants.COMPATIBILITY_X_NEW
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

private const val ADS = "Lapp/morphe/extension/twitter/xnew/XAds;"

private fun ClassDef.toStringStartsWith(prefix: String): Boolean =
    methods.firstOrNull { it.name == "toString" && it.parameterTypes.isEmpty() }
        ?.implementation?.instructions?.any {
            ((it as? ReferenceInstruction)?.reference as? StringReference)?.string?.startsWith(prefix) == true
        } == true

@Suppress("unused")
val hideAdsNewXPatch =
    patch(
        name = "Hide ads (new X)",
        description = "Pour la nouvelle app X (12.20+). Masque les pubs et les posts/comptes sponsorisés du fil.",
    ) {
        compatibleWith(COMPATIBILITY_X_NEW)
        dependsOn(sharedExtensionPatch)

        execute {
            // 1. Classes « post du fil » et « pub » : leur interface commune = type des éléments du fil.
            var postClass: ClassDef? = null
            var adClass: ClassDef? = null
            classDefForEach { classDef ->
                if (postClass == null && classDef.toStringStartsWith("UrtTimelinePost(")) postClass = classDef
                if (adClass == null && classDef.toStringStartsWith("UrtTimelineRtbImageAd(")) adClass = classDef
            }
            val post = postClass ?: throw PatchException("UrtTimelinePost not found")
            val ad = adClass ?: throw PatchException("UrtTimelineRtbImageAd not found")
            val itemType =
                post.interfaces.firstOrNull { it in ad.interfaces }
                    ?: throw PatchException("Timeline item interface not found")

            // 2. Fonctions de conversion : statiques, renvoient un élément du fil, et créent un post du fil.
            val converters = mutableSetOf<String>()
            classDefForEach { classDef ->
                classDef.methods.forEach { m ->
                    if (!AccessFlags.STATIC.isSet(m.accessFlags) || m.returnType != itemType) return@forEach
                    val createsPost =
                        m.implementation?.instructions?.any {
                            it.opcode == Opcode.NEW_INSTANCE &&
                                ((it as ReferenceInstruction).reference as TypeReference).type == post.type
                        } == true
                    if (createsPost) {
                        converters += "${classDef.type}->${m.name}(${m.parameterTypes.joinToString("")})${m.returnType}"
                    }
                }
            }
            if (converters.isEmpty()) throw PatchException("Timeline item converters not found")

            // Fonctions qui délèguent à un convertisseur (ex. élément -> contenu) : on les ajoute aussi.
            classDefForEach { classDef ->
                classDef.methods.forEach { m ->
                    if (!AccessFlags.STATIC.isSet(m.accessFlags) || m.returnType != itemType) return@forEach
                    val callsConverter =
                        m.implementation?.instructions?.any {
                            val ref = (it as? ReferenceInstruction)?.reference as? MethodReference
                            ref != null && "${ref.definingClass}->${ref.name}(${ref.parameterTypes.joinToString("")})${ref.returnType}" in converters
                        } == true
                    if (callsConverter) {
                        converters += "${classDef.type}->${m.name}(${m.parameterTypes.joinToString("")})${m.returnType}"
                    }
                }
            }

            // 3. Après chaque appel à un convertisseur : filtrer le résultat.
            val callerClasses = mutableSetOf<String>()
            classDefForEach { classDef ->
                val calls =
                    classDef.methods.any { m ->
                        m.implementation?.instructions?.any {
                            val ref = (it as? ReferenceInstruction)?.reference as? MethodReference
                            ref != null && "${ref.definingClass}->${ref.name}(${ref.parameterTypes.joinToString("")})${ref.returnType}" in converters
                        } == true
                    }
                if (calls) callerClasses += classDef.type
            }

            var patched = 0
            callerClasses.forEach { type ->
                mutableClassDefBy(type).methods.filter { it.implementation != null }.forEach { method ->
                    val indexes =
                        method.instructions.mapIndexedNotNull { index, ins ->
                            val ref = (ins as? ReferenceInstruction)?.reference as? MethodReference ?: return@mapIndexedNotNull null
                            val sig = "${ref.definingClass}->${ref.name}(${ref.parameterTypes.joinToString("")})${ref.returnType}"
                            index.takeIf { sig in converters }
                        }
                    indexes.sortedDescending().forEach { index ->
                        val next = method.instructions.getOrNull(index + 1) ?: return@forEach
                        if (next.opcode != Opcode.MOVE_RESULT_OBJECT) return@forEach
                        val register = (next as OneRegisterInstruction).registerA
                        // Uniquement là où un null est déjà géré : test de nullité juste après,
                        // ou renvoi direct depuis un convertisseur (dont les appelants testent null).
                        val after = method.instructions.getOrNull(index + 2) ?: return@forEach
                        val methodSig = "${method.definingClass}->${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
                        val nullSafe =
                            ((after.opcode == Opcode.IF_EQZ || after.opcode == Opcode.IF_NEZ) &&
                                (after as OneRegisterInstruction).registerA == register) ||
                                (after.opcode == Opcode.RETURN_OBJECT &&
                                    (after as OneRegisterInstruction).registerA == register &&
                                    methodSig in converters)
                        if (!nullSafe) return@forEach
                        method.addInstructions(
                            index + 2,
                            """
                            invoke-static/range {v$register .. v$register}, $ADS->filter(Ljava/lang/Object;)Ljava/lang/Object;
                            move-result-object v$register
                            check-cast v$register, $itemType
                            """.trimIndent(),
                        )
                        patched++
                    }
                }
            }
            if (patched == 0) throw PatchException("No timeline converter call patched")
        }
    }
