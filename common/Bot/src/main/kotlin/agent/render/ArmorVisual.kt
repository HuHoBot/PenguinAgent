package agent.render

import java.util.EnumMap
import java.util.Locale

enum class ArmorSlot { HEAD, CHEST, LEGS, FEET }

data class ArmorVisualDescriptor(
    val slot: ArmorSlot,
    val equipmentModelKey: String,
    val trimPatternKey: String?,
    val trimMaterialKey: String?,
    val leatherColor: Int?,
    val glint: Boolean
) {
    fun hasTrim(): Boolean = trimPatternKey != null && trimMaterialKey != null
    fun hasGlint(): Boolean = glint
}

class ArmorEquipmentSet private constructor(
    private val equipment: EnumMap<ArmorSlot, ArmorVisualDescriptor>
) {
    fun get(slot: ArmorSlot): ArmorVisualDescriptor? = equipment[slot]
    fun isEmpty(): Boolean = equipment.isEmpty()

    companion object {
        @JvmStatic fun empty(): ArmorEquipmentSet = ArmorEquipmentSet(EnumMap(ArmorSlot::class.java))

        /** 从各槽位描述符构建（平台无关）；Bukkit ItemStack 的解析见平台侧扩展。 */
        @JvmStatic fun fromDescriptors(descriptors: Map<ArmorSlot, ArmorVisualDescriptor>): ArmorEquipmentSet {
            val equipment = EnumMap<ArmorSlot, ArmorVisualDescriptor>(ArmorSlot::class.java)
            equipment.putAll(descriptors)
            return ArmorEquipmentSet(equipment)
        }
    }
}
