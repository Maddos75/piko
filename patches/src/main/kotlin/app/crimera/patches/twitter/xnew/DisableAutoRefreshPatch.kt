/*
 * Fork Maddos75/piko — patch pour la nouvelle app X (12.20+, code com.x.*).
 *
 * Les fils (accueil, notifications, profils…) utilisent une politique d'actualisation basée sur
 * le temps : quand on revient dans l'app après un certain délai, le fil se recharge et on perd
 * sa position. Ce patch met ce délai à « infini » : le fil ne se recharge plus tout seul.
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
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference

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
            val policy = mutableClassDefBy(policyType ?: throw PatchException("Refresh policy not found"))

            // Constructeurs (…, délai: Duration (long), …) : délai forcé à Duration.INFINITE (Long.MAX_VALUE).
            var patched = 0
            policy.methods.filter { it.name == "<init>" }.forEach { ctor ->
                val params = ctor.parameterTypes.map { it.toString() }
                if (params.getOrNull(1) != "J") return@forEach
                // p0 = this, p1 = 1er paramètre, p2-p3 = délai (long)
                ctor.addInstructions(0, "const-wide p2, 0x7fffffffffffffffL")
                patched++
            }
            if (patched == 0) throw PatchException("Refresh policy constructor not found")
        }
    }
