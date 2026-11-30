/*
 * Fork Maddos75/piko — patch pour la nouvelle app X (12.20+, code com.x.*).
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.twitter.xnew

import app.crimera.patches.twitter.misc.extension.sharedExtensionPatch
import app.crimera.patches.twitter.utils.Constants.COMPATIBILITY_X_NEW
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

private const val EXTENSION = "Lapp/morphe/extension/twitter/xnew/XMediaDownloader;"
private const val MAIN_ACTIVITY = "Lcom/x/android/main/MainActivity;"

/**
 * Appui sur le compteur de vues (📊) d'un post contenant des médias :
 * ouvre une fenêtre pour tout télécharger ou choisir les médias un par un.
 * Sans média, le bouton garde son comportement normal.
 */
@Suppress("unused")
val downloadButtonNewXPatch =
    patch(
        name = "Download button (new X)",
        description =
            "Pour la nouvelle app X (12.20+). Un appui sur le compteur de vues d'un post avec des " +
                "médias ouvre une fenêtre pour tout télécharger ou choisir photo par photo, en meilleure qualité.",
    ) {
        compatibleWith(COMPATIBILITY_X_NEW)
        dependsOn(sharedExtensionPatch)

        execute {
            // 1. L'enum des actions de post : ses constantes gardent leurs noms (ViewCount, ...).
            var actionEnum: String? = null
            classDefForEach { classDef ->
                if (actionEnum == null &&
                    classDef.superclass == "Ljava/lang/Enum;" &&
                    classDef.fields.any { it.name == "ViewCount" } &&
                    classDef.fields.any { it.name == "ViewTweetAnalytics" } &&
                    classDef.fields.any { it.name == "AddToBookmarks" }
                ) {
                    actionEnum = classDef.type
                }
            }
            val enumType = actionEnum ?: throw PatchException("Post action enum not found")

            // 2. Le gestionnaire d'actions de la barre sous les posts :
            //    méthode statique (presenter, ..., event) qui fait
            //    instance-of event, F ; F->x()O ; iget O->?:Enum
            data class Target(
                val classType: String,
                val methodName: String,
                val parameters: List<String>,
                val eventWrapper: String,
                val getter: MethodReference,
                val actionField: FieldReference,
            )

            val targets = mutableListOf<Target>()

            classDefForEach { classDef ->
                if (classDef.fields.none { it.type == "Landroid/content/Context;" }) return@classDefForEach

                classDef.methods.forEach methods@{ method ->
                    if (!AccessFlags.STATIC.isSet(method.accessFlags) || method.returnType != "V") return@methods
                    val params = method.parameterTypes.map { it.toString() }
                    if (params.firstOrNull() != classDef.type) return@methods
                    val instructions = method.implementation?.instructions?.toList() ?: return@methods

                    for (i in 0 until instructions.size - 2) {
                        val invoke = instructions[i]
                        if (invoke.opcode != Opcode.INVOKE_VIRTUAL) continue
                        if (instructions[i + 1].opcode != Opcode.MOVE_RESULT_OBJECT) continue
                        val iget = instructions[i + 2]
                        if (iget.opcode != Opcode.IGET_OBJECT) continue
                        val field = (iget as ReferenceInstruction).reference as FieldReference
                        if (field.type != enumType) continue
                        val getter = (invoke as ReferenceInstruction).reference as MethodReference
                        val wrapper = getter.definingClass
                        val checked =
                            instructions.subList(0, i).any {
                                it.opcode == Opcode.INSTANCE_OF &&
                                    ((it as ReferenceInstruction).reference as TypeReference).type == wrapper
                            }
                        if (!checked) continue

                        targets += Target(classDef.type, method.name, params, wrapper, getter, field)
                        return@methods
                    }
                }
            }

            val target = targets.singleOrNull()
                ?: throw PatchException("Inline action handler not found (${targets.size} candidates)")

            // Paramètre qui porte l'évènement : celui dont le type est un parent de l'enveloppe.
            val wrapperClass = classDefByOrNull(target.eventWrapper)
                ?: throw PatchException("Event wrapper class not found")
            val wrapperParents = setOf(wrapperClass.superclass) + wrapperClass.interfaces + target.eventWrapper
            val eventParamIndex = target.parameters.indexOfLast { it in wrapperParents }
            if (eventParamIndex < 0) throw PatchException("Event parameter not found")

            val handler =
                mutableClassDefBy(target.classType).methods.first {
                    it.name == target.methodName && it.parameterTypes.map { p -> p.toString() } == target.parameters
                }

            // Méthode statique : p0 = presenter, p<n> = paramètre n.
            // On n'utilise que v0/v1 en tout début de méthode (aucun registre encore vivant).
            handler.addInstructionsWithLabels(
                0,
                """
                move-object/from16 v0, p$eventParamIndex
                instance-of v1, v0, ${target.eventWrapper}
                if-eqz v1, :piko_continue
                check-cast v0, ${target.eventWrapper}
                invoke-virtual {v0}, ${target.getter.let { "${it.definingClass}->${it.name}(${it.parameterTypes.joinToString("")})${it.returnType}" }}
                move-result-object v0
                iget-object v0, v0, ${target.actionField.let { "${it.definingClass}->${it.name}:${it.type}" }}
                sget-object v1, $enumType->ViewCount:$enumType
                if-ne v0, v1, :piko_continue
                move-object/from16 v0, p0
                invoke-static {v0}, $EXTENSION->onViewCountClicked(Ljava/lang/Object;)Z
                move-result v0
                if-eqz v0, :piko_continue
                return-void
                """.trimIndent(),
                ExternalLabel("piko_continue", handler.getInstruction(0)),
            )

            // 3. Garder une référence à l'activité principale pour afficher la fenêtre.
            mutableClassDefBy(MAIN_ACTIVITY).methods
                .first { it.name == "onCreate" && it.parameterTypes.map { p -> p.toString() } == listOf("Landroid/os/Bundle;") }
                .addInstruction(0, "invoke-static/range {p0 .. p0}, $EXTENSION->setActivity(Landroid/app/Activity;)V")
        }
    }
