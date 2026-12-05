package co.rotalabs.obd.core

/**
 * Quais dados aparecem no Ao vivo.
 *
 * O usuário marca o que quer ver; o app lê só esses PIDs (mais os necessários para os valores
 * calculados), então menos itens marcados significa atualização mais rápida.
 */
object LiveSelection {

    /** Valor calculado, sem PID próprio: pressão do turbo = MAP (0B) − barométrica (33). */
    const val BOOST = 0x100

    /** Consumo estimado agora (km/L andando, L/h parado) e média da viagem; veja [FuelEstimate]. */
    const val CONSUMPTION = 0x101
    const val TRIP_AVG = 0x102

    /** Lambda estimado pelo MAF e pelo diesel do modelo de consumo; veja [TripReport.lambda]. Só com [FuelModel.DieselLoad]. */
    const val LAMBDA = 0x103

    data class Derived(val id: Int, val name: String, val unit: String, val needs: List<Int>, val note: String)

    val derived: Map<Int, Derived> = listOf(
        Derived(BOOST, "Pressão do turbo", "bar", listOf(0x0B, 0x33), "MAP − barométrica"),
        // O que o consumo precisa ler depende do carro: veja [needs] e [FuelModel].
        Derived(CONSUMPTION, "Consumo", "km/L", listOf(0x0C, 0x0D), "estimado"),
        Derived(TRIP_AVG, "Média da viagem", "km/L", listOf(0x0C, 0x0D), "estimada desde a partida"),
        Derived(LAMBDA, "Lambda estimado", "λ", listOf(0x10, 0x04, 0x0C), "ar do MAF ÷ diesel estimado; sem sonda"),
    ).associateBy { it.id }

    /**
     * Ordem de exibição. Os três primeiros marcados ficam grandes no topo. Pensada para diesel:
     * velocidade, rotação e turbo primeiro; depois o que serve de alerta.
     */
    private val preferredOrder = listOf(
        0x0D, 0x0C, BOOST, CONSUMPTION, TRIP_AVG, 0x5E, 0x05, PerfilMitsubishi.ATF, PerfilMitsubishi.GEAR, 0x23, 0x5C, 0x0F, 0x04, 0x42, 0x49, 0x2C, 0x2D, LAMBDA, 0x10, 0x2F,
    )

    fun name(id: Int): String = derived[id]?.name ?: PerfilMitsubishi.name(id) ?: ObdPids.defs[id]?.name ?: "PID %02X".format(id)
    fun unit(id: Int): String = derived[id]?.unit ?: (if (id in PerfilMitsubishi.ids) PerfilMitsubishi.unit(id) else null)
        ?: ObdPids.defs[id]?.unit?.let { if (it == "kPa") "bar" else it } ?: ""

    /** Pressões aparecem em bar (1 bar = 100 kPa); o arquivo da sessão guarda kPa, como o OBD manda. */
    fun shown(id: Int, value: Double?): Double? =
        if (derived[id] == null && ObdPids.defs[id]?.unit == "kPa") value?.div(100.0) else value

    /** PIDs que um valor calculado precisa neste carro; null se o carro não permite calculá-lo. */
    fun needs(id: Int, fuel: FuelModel?): List<Int>? {
        val base = derived[id]?.needs ?: return null
        return when (id) {
            CONSUMPTION, TRIP_AVG -> fuel?.let { (base + it.needs).distinct() }
            // λ estimado só faz sentido no diesel com o volume de referência conhecido.
            LAMBDA -> if (fuel is FuelModel.DieselLoad) base else null
            else -> base
        }
    }

    /** Explicação curta do valor calculado (embaixo do número no Ao vivo e na lista de escolha). */
    fun note(id: Int, fuel: FuelModel?): String? = when (id) {
        CONSUMPTION -> fuel?.note ?: derived[id]?.note
        else -> derived[id]?.note
    }

    /** Tudo o que este carro permite mostrar, na ordem de exibição. Sem [fuel], sem consumo. */
    fun available(supported: Collection<Int>, fuel: FuelModel? = null): List<Int> {
        val readable = supported.filter { it in ObdPids.defs }.toSet()
        val calc = derived.keys.filter { id -> needs(id, fuel)?.all { it in readable } == true }
        return order(readable + calc)
    }

    fun order(ids: Collection<Int>): List<Int> =
        ids.distinct().sortedWith(compareBy({ preferredOrder.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it }))

    /**
     * Seleção efetiva: a salva (só o que existe neste carro) ou, sem escolha, tudo marcado. Na fase
     * de descoberta a sessão gravada precisa de todos os dados; o usuário desmarca o que não quer.
     */
    fun effective(saved: Set<Int>?, available: List<Int>): List<Int> =
        if (saved == null) available else available.filter { it in saved }

    /** PIDs a pedir ao motor para mostrar a seleção. */
    fun pidsToRead(selected: List<Int>, fuel: FuelModel? = null): List<Int> =
        // Ids do perfil do serviço 21 (0x110+) não são PIDs do modo 01.
        selected.flatMap { if (it in derived) needs(it, fuel).orEmpty() else if (it < 0x100) listOf(it) else emptyList() }.distinct()

    /** Pressão do turbo em bar (relativa à atmosfera). */
    fun boostBar(mapKpa: Double?, baroKpa: Double?): Double? =
        if (mapKpa == null || baroKpa == null) null else (mapKpa - baroKpa) / 100.0

    fun encode(ids: Collection<Int>): String = ids.joinToString(",") { "%X".format(it) }

    fun decode(text: String?): Set<Int>? {
        if (text == null) return null
        return text.split(',').mapNotNull { it.trim().takeIf(String::isNotEmpty)?.toIntOrNull(16) }.toSet()
    }
}
