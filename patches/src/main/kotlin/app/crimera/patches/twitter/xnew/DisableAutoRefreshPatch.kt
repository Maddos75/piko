/*
 * Fork Maddos75/piko — patch pour la nouvelle app X (12.20+, code com.x.*).
 *
 * Les fils d'accueil utilisent une politique d'actualisation basée sur le temps : quand on revient
 * dans l'app après un certain délai, le fil se recharge et on perd sa position. Ce patch met ce
 * délai à « infini » pour les fils d'accueil uniquement (Pour vous / Abonnements).
 * Le premier chargement et le « tirer pour actualiser » fonctionnent toujours.
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.twitter.xnew

import app.crimera.patches.twitter.utils.Constants.COMPATIBILITY_X_NEW
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

/** Chaîne présente uniquement dans le code qui crée les fils d'accueil. */
private const val HOME_TIMELINE_MARKER = "android_home_timeline_logo_pull_to_refresh_finish_loop_pass_enabled"

@Suppress("unused")
val disableAutoRefreshNewXPatch =
    patch(
        name = "Disable auto refresh (new X)",
        description =
            "Pour la nouvelle app X (12.20+). Le fil ne se recharge plus tout seul quand on revient dans " +
                "l'app : on garde sa position. Tirer vers le bas pour actualiser fonctionne toujours.",
    ) {
        compatibleWith(COMPATIBILITY_X_NEW)

        execute {
            // Politique d'actualisation : classe qui contient ces clés d'état.
            var policyType: String? = null
            classDefForEach { classDef ->
                if (policyType != null) return@classDefForEach
                val strings =
                    classDef.methods.flatMap { m ->
                        m.implementation?.instructions?.mapNotNull {
                            ((it as? ReferenceInstruction)?.reference as? StringReference)?.string
                        } ?: emptyList()
                    }.toSet()
                if ("has_refreshed_atleast_once" in strings && "last_fetched_time" in strings) {
                    policyType = classDef.type
                }
            }
            val policy = policyType ?: throw PatchException("Refresh policy not found")

            // Seulement les fils d'accueil (« Pour vous » et « Abonnements ») : ce sont les seuls dont le
            // contenu est gardé sur le téléphone. Les autres (Explorer, recherche…) doivent pouvoir se
            // recharger, sinon ils restent vides/en erreur après un passage en arrière-plan.
            val homeClasses = mutableSetOf<String>()
            classDefForEach { classDef ->
                val isHome =
                    classDef.methods.any { m ->
                        m.implementation?.instructions?.any {
                            ((it as? ReferenceInstruction)?.reference as? StringReference)?.string ==
                                HOME_TIMELINE_MARKER
                        } == true
                    }
                if (isHome) homeClasses += classDef.type
            }

            // Avant chaque construction de la politique dans ces classes : délai = Duration.INFINITE.
            var patched = 0
            homeClasses.forEach { type ->
                mutableClassDefBy(type).methods.filter { it.implementation != null }.forEach { method ->
                    val indexes =
                        method.instructions.mapIndexedNotNull { index, ins ->
                            val ref = (ins as? ReferenceInstruction)?.reference as? MethodReference
                            index.takeIf {
                                ref != null && ref.definingClass == policy && ref.name == "<init>" &&
                                    ref.parameterTypes.getOrNull(1)?.toString() == "J"
                            }
                        }
                    indexes.sortedDescending().forEach { index ->
                        // registres : this, 1er paramètre, puis le délai (long, 2 registres)
                        val delayRegister =
                            when (val ins = method.getInstruction(index)) {
                                is RegisterRangeInstruction -> ins.startRegister + 2
                                is FiveRegisterInstruction -> ins.registerE
                                else -> return@forEach
                            }
                        method.addInstructions(index, "const-wide v$delayRegister, 0x7fffffffffffffffL")
                        patched++
                    }
                }
            }
            if (patched == 0) throw PatchException("Home timeline refresh policy not found")
    }
    }
