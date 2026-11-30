/*
 * Fork Maddos75/piko — patch pour la nouvelle app X (12.20+, code com.x.*).
 *
 * Ajoute un vrai bouton « Télécharger » dans la barre d'actions sous les posts, juste après
 * le signet, uniquement sur les posts qui contiennent des médias.
 *
 *  - La barre est dessinée à partir d'une liste InlineActionEntry(actionType, count, isEnabled).
 *    On y ajoute une entrée de type « TwitterShare » (type que X sait dessiner mais qu'il
 *    n'affiche pas dans la barre).
 *  - L'icône dessinée pour TwitterShare est remplacée par l'icône de téléchargement de X
 *    (ic_vector_arrow_inbox, la même que dans le menu d'appui long sur un média).
 *  - Un clic sur cette entrée ouvre la fenêtre de téléchargement (XMediaDownloader).
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.twitter.xnew

import app.crimera.patches.twitter.misc.extension.sharedExtensionPatch
import app.crimera.patches.twitter.utils.Constants.COMPATIBILITY_X_NEW
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.resource.ResourceType
import app.morphe.patcher.resource.resourceId
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.instruction.BuilderPackedSwitchPayload
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

private const val EXTENSION = "Lapp/morphe/extension/twitter/xnew/XMediaDownloader;"
private const val MAIN_ACTIVITY = "Lcom/x/android/main/MainActivity;"

/** Type d'action réutilisé pour notre bouton (dessinable par X mais absent de la barre). */
private const val DOWNLOAD_ACTION = "TwitterShare"
private const val DOWNLOAD_ICON = "ic_vector_arrow_inbox"

private fun Instruction.ref() = (this as? ReferenceInstruction)?.reference
private fun FieldReference.smali() = "$definingClass->$name:$type"
private fun MethodReference.smali() = "$definingClass->$name(${parameterTypes.joinToString("")})$returnType"
private fun Method.params() = parameterTypes.map { it.toString() }
private fun Method.isStatic() = AccessFlags.STATIC.isSet(accessFlags)

private fun Instruction.literalOrNull(): Long? =
    when (this) {
        is WideLiteralInstruction -> wideLiteral
        is NarrowLiteralInstruction -> narrowLiteral.toLong()
        else -> null
    }

@Suppress("unused")
val downloadButtonNewXPatch =
    patch(
        name = "Download button (new X)",
        description =
            "Pour la nouvelle app X (12.20+). Ajoute un bouton de téléchargement après le signet sous " +
                "les posts avec des médias : tout télécharger ou choisir photo par photo, en meilleure qualité.",
    ) {
        compatibleWith(COMPATIBILITY_X_NEW)
        dependsOn(sharedExtensionPatch)

        execute {
            // ------------------------------------------------------------------ repères
            var enumType: String? = null
            var stateClass: ClassDef? = null

            classDefForEach { classDef ->
                if (enumType == null &&
                    classDef.superclass == "Ljava/lang/Enum;" &&
                    classDef.fields.any { it.name == "ViewCount" } &&
                    classDef.fields.any { it.name == DOWNLOAD_ACTION } &&
                    classDef.fields.any { it.name == "AddToBookmarks" }
                ) {
                    enumType = classDef.type
                }
                if (stateClass == null) {
                    val toString = classDef.methods.firstOrNull { it.name == "toString" && it.parameterTypes.isEmpty() }
                    val hasLabel =
                        toString?.implementation?.instructions?.any {
                            (it.ref() as? StringReference)?.string == "InlineActionBarState(entries="
                        } == true
                    if (hasLabel) stateClass = classDef
                }
            }
            val actionEnum = enumType ?: throw PatchException("Post action enum not found")
            val state = stateClass ?: throw PatchException("InlineActionBarState not found")

            val stateCtor =
                state.methods.filter { it.name == "<init>" }.maxByOrNull { it.parameterTypes.size }
                    ?: throw PatchException("InlineActionBarState constructor not found")
            val entriesType = stateCtor.params().first()

            // Convertisseur Iterable -> liste immuable (renvoie la liste telle quelle si déjà immuable).
            var toImmutable: String? = null
            classDefForEach { classDef ->
                if (toImmutable != null) return@classDefForEach
                classDef.methods.firstOrNull { m ->
                    m.isStatic() &&
                        m.params() == listOf("Ljava/lang/Iterable;") &&
                        m.returnType == entriesType &&
                        m.implementation?.instructions?.any {
                            it.opcode == Opcode.INSTANCE_OF && (it.ref() as TypeReference).type == entriesType
                        } == true
                }?.let { toImmutable = "${classDef.type}->${it.name}(Ljava/lang/Iterable;)$entriesType" }
            }
            val toImmutableCall = toImmutable ?: throw PatchException("Immutable list converter not found")

            // ------------------------------------------------------------------ 1. clic
            data class Handler(
                val classType: String,
                val methodName: String,
                val parameters: List<String>,
                val eventWrapper: String,
                val getter: MethodReference,
                val actionField: FieldReference,
            )

            val handlers = mutableListOf<Handler>()
            classDefForEach { classDef ->
                if (classDef.fields.none { it.type == "Landroid/content/Context;" }) return@classDefForEach
                classDef.methods.forEach methods@{ method ->
                    if (!method.isStatic() || method.returnType != "V") return@methods
                    val params = method.params()
                    if (params.firstOrNull() != classDef.type) return@methods
                    val instructions = method.implementation?.instructions?.toList() ?: return@methods
                    for (i in 0 until instructions.size - 2) {
                        if (instructions[i].opcode != Opcode.INVOKE_VIRTUAL) continue
                        if (instructions[i + 1].opcode != Opcode.MOVE_RESULT_OBJECT) continue
                        if (instructions[i + 2].opcode != Opcode.IGET_OBJECT) continue
                        val field = instructions[i + 2].ref() as FieldReference
                        if (field.type != actionEnum) continue
                        val getter = instructions[i].ref() as MethodReference
                        val wrapper = getter.definingClass
                        val checked =
                            instructions.subList(0, i).any {
                                it.opcode == Opcode.INSTANCE_OF && (it.ref() as TypeReference).type == wrapper
                            }
                        if (!checked) continue
                        handlers += Handler(classDef.type, method.name, params, wrapper, getter, field)
                        return@methods
                    }
                }
            }
            val handler = handlers.singleOrNull()
                ?: throw PatchException("Inline action handler not found (${handlers.size} candidates)")

            val wrapperClass = classDefByOrNull(handler.eventWrapper) ?: throw PatchException("Event wrapper not found")
            val wrapperParents = setOf(wrapperClass.superclass) + wrapperClass.interfaces + handler.eventWrapper
            val eventParamIndex = handler.parameters.indexOfLast { it in wrapperParents }
            if (eventParamIndex < 0) throw PatchException("Event parameter not found")

            val presenterClass = mutableClassDefBy(handler.classType)
            val handlerMethod =
                presenterClass.methods.first { it.name == handler.methodName && it.params() == handler.parameters }

            // Méthode statique : p0 = presenter. Seuls v0/v1 sont utilisés, en tout début de méthode.
            handlerMethod.addInstructionsWithLabels(
                0,
                """
                move-object/from16 v0, p$eventParamIndex
                instance-of v1, v0, ${handler.eventWrapper}
                if-eqz v1, :piko_continue
                check-cast v0, ${handler.eventWrapper}
                invoke-virtual {v0}, ${handler.getter.smali()}
                move-result-object v0
                iget-object v0, v0, ${handler.actionField.smali()}
                sget-object v1, $actionEnum->$DOWNLOAD_ACTION:$actionEnum
                if-ne v0, v1, :piko_continue
                move-object/from16 v0, p0
                invoke-static {v0}, $EXTENSION->onDownloadButtonClicked(Ljava/lang/Object;)V
                return-void
                """.trimIndent(),
                ExternalLabel("piko_continue", handlerMethod.getInstruction(0)),
            )

            // ------------------------------------------------------------------ 2. entrée dans la barre
            var injected = 0
            presenterClass.methods.filter { !it.isStatic() && it.implementation != null }.forEach { method ->
                val indexes =
                    method.instructions.mapIndexedNotNull { index, ins ->
                        val ref = ins.ref() as? MethodReference ?: return@mapIndexedNotNull null
                        index.takeIf {
                            (ins.opcode == Opcode.INVOKE_DIRECT || ins.opcode == Opcode.INVOKE_DIRECT_RANGE) &&
                                ref.definingClass == state.type && ref.name == "<init>" &&
                                ref.parameterTypes.firstOrNull()?.toString() == entriesType
                        }
                    }

                indexes.sortedDescending().forEach { index ->
                    val entriesRegister =
                        when (val ins = method.getInstruction(index)) {
                            is RegisterRangeInstruction -> ins.startRegister + 1
                            is FiveRegisterInstruction -> ins.registerD
                            else -> throw PatchException("Unexpected invoke format")
                        }
                    method.addInstructions(
                        index,
                        """
                        invoke-static/range {p0 .. p0}, $EXTENSION->setPendingPresenter(Ljava/lang/Object;)V
                        invoke-static/range {v$entriesRegister .. v$entriesRegister}, $EXTENSION->addDownloadEntry(Ljava/lang/Object;)Ljava/lang/Object;
                        move-result-object v$entriesRegister
                        check-cast v$entriesRegister, Ljava/lang/Iterable;
                        invoke-static/range {v$entriesRegister .. v$entriesRegister}, $toImmutableCall
                        move-result-object v$entriesRegister
                        """.trimIndent(),
                    )
                    injected++
                }
            }
            if (injected == 0) throw PatchException("Inline action bar state construction not found")

            // ------------------------------------------------------------------ 3. icône
            val iconId = resourceId(ResourceType.DRAWABLE, DOWNLOAD_ICON)

            // a) Tables WhenMappings de l'enum qui contiennent TwitterShare : champ [I -> clé.
            val switchMaps = mutableMapOf<String, Int>()
            classDefForEach { classDef ->
                val clinit = classDef.methods.firstOrNull { it.name == "<clinit>" } ?: return@classDefForEach
                val ins = clinit.implementation?.instructions?.toList() ?: return@classDefForEach
                val i =
                    ins.indexOfFirst {
                        it.opcode == Opcode.SGET_OBJECT &&
                            (it.ref() as FieldReference).let { f -> f.definingClass == actionEnum && f.name == DOWNLOAD_ACTION }
                    }
                if (i < 0) return@classDefForEach
                val key = ins.drop(i + 1).firstNotNullOfOrNull { it.literalOrNull() } ?: return@classDefForEach
                classDef.fields.filter { it.type == "[I" && AccessFlags.STATIC.isSet(it.accessFlags) }.forEach {
                    switchMaps["${classDef.type}->${it.name}:[I"] = key.toInt()
                }
            }

            // b) Composable du bouton : static, 1er paramètre = enum, a un Composer, lit une de ces tables.
            var buttonRef: Triple<String, String, List<String>>? = null
            var key = -1
            classDefForEach { classDef ->
                if (buttonRef != null) return@classDefForEach
                classDef.methods.forEach { m ->
                    if (buttonRef != null) return@forEach
                    if (!m.isStatic() || m.params().firstOrNull() != actionEnum) return@forEach
                    if (!m.params().contains("Landroidx/compose/runtime/Composer;")) return@forEach
                    val used =
                        m.implementation?.instructions?.firstNotNullOfOrNull {
                            if (it.opcode != Opcode.SGET_OBJECT) return@firstNotNullOfOrNull null
                            switchMaps[(it.ref() as FieldReference).smali()]
                        } ?: return@forEach
                    buttonRef = Triple(classDef.type, m.name, m.params())
                    key = used
                }
            }
            val (bClass, bName, bParams) = buttonRef ?: throw PatchException("Action button composable not found")
            val buttonMethod = mutableClassDefBy(bClass).methods.first { it.name == bName && it.params() == bParams }

            val payload =
                buttonMethod.instructions.filterIsInstance<BuilderPackedSwitchPayload>().firstOrNull {
                    it.switchElements.any { e -> e.key == key }
                } ?: throw PatchException("Action switch payload not found")
            val caseIndex = payload.switchElements.first { it.key == key }.target.location.index

            // c) Dans la branche TwitterShare : lambdas construites avec un mode (dernier param "B").
            //    On garde celle dont la branche du mode charge une icône du catalogue.
            var replaced = false
            var i = caseIndex
            while (i < buttonMethod.instructions.size && !replaced) {
                val ins = buttonMethod.getInstruction(i)
                if (ins.opcode == Opcode.PACKED_SWITCH || ins.opcode == Opcode.RETURN_VOID) break
                val ref = ins.ref() as? MethodReference
                if (ins.opcode == Opcode.INVOKE_DIRECT && ref != null && ref.name == "<init>" &&
                    ref.parameterTypes.lastOrNull()?.toString() == "B"
                ) {
                    val modeRegister =
                        (ins as FiveRegisterInstruction).let {
                            when (ref.parameterTypes.size) {
                                1 -> it.registerD
                                2 -> it.registerE
                                3 -> it.registerF
                                4 -> it.registerG
                                else -> -1
                            }
                        }
                    val mode =
                        (i - 1 downTo caseIndex).map { buttonMethod.getInstruction(it) }.firstOrNull {
                            it is OneRegisterInstruction && it.registerA == modeRegister && it.literalOrNull() != null
                        }?.literalOrNull()

                    if (mode != null) replaced = replaceLambdaIcon(ref.definingClass, mode, iconId)
                }
                i++
            }
            if (!replaced) throw PatchException("Share icon not found")

            // ------------------------------------------------------------------ 4. activité courante
            mutableClassDefBy(MAIN_ACTIVITY).methods
                .first { it.name == "onCreate" && it.params() == listOf("Landroid/os/Bundle;") }
                .addInstruction(0, "invoke-static/range {p0 .. p0}, $EXTENSION->setActivity(Landroid/app/Activity;)V")
        }
    }

/**
 * Dans le lambda [lambdaType], branche [mode] du switch de invoke() : remplace la 1re icône
 * chargée depuis le catalogue d'icônes par celle dont la ressource est [iconId].
 */
private fun replaceLambdaIcon(lambdaType: String, mode: Long, iconId: Long): Boolean {
    val lambda = mutableClassDefBy(lambdaType)
    val invoke = lambda.methods.firstOrNull { it.name == "invoke" && it.parameterTypes.size == 2 } ?: return false
    val payload = invoke.instructions.filterIsInstance<BuilderPackedSwitchPayload>().firstOrNull() ?: return false
    val element = payload.switchElements.firstOrNull { it.key.toLong() == mode } ?: return false
    val start = element.target.location.index

    for (index in start until invoke.instructions.size) {
        val ins = invoke.getInstruction(index)
        if (ins.opcode == Opcode.RETURN_OBJECT || ins.opcode == Opcode.RETURN_VOID) return false
        if (ins.opcode != Opcode.SGET_OBJECT) continue
        val field = ins.ref() as FieldReference
        val catalog = classDefByOrNull(field.definingClass) ?: continue
        if (catalog.fields.count { it.type == field.type } < 100) continue

        // Champ du catalogue initialisé avec la ressource voulue.
        val init = catalog.methods.firstOrNull { it.name == "<clinit>" }?.implementation?.instructions?.toList() ?: return false
        val idIndex = init.indexOfFirst { it.literalOrNull() == iconId }
        if (idIndex < 0) throw PatchException("Download icon not in icon catalog")
        val target =
            init.drop(idIndex).first {
                it.opcode == Opcode.SPUT_OBJECT && (it.ref() as FieldReference).type == field.type
            }.ref() as FieldReference

        val register = (ins as OneRegisterInstruction).registerA
        invoke.replaceInstruction(index, "sget-object v$register, ${target.smali()}")
        return true
    }
    return false
}
