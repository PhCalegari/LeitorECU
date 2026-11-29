package br.leitorecu

/**
 * OBD2 padrão (SAE J1979, modo 01), usado por carros com OBDBr-2 como o Logan 2015 1.0 16V Hi-Flex (motor D4D,
 * diagnóstico pela rede CAN). Cada PID vira um "bloco" no mesmo mapa do Clio (chave = número do PID, bytes = A, B...),
 * com as MESMAS chaves de sinal (rpm, map, agua, ar, lambda, corr...): Painel, Gráfico, Pista, mapas, saúde do motor
 * e consumo funcionam sem saber de qual carro vêm os dados.
 *
 * Conversões da norma (A = 1º byte, B = 2º):
 *   0C rotação (256A+B)/4 · 0B pressão do coletor A kPa · 05/0F temperatura A−40 · 0E avanço A/2−64
 *   11/45/49/4A posições A×100/255 · 14/15 sonda A/200 V · 06/07 correção da mistura (A−128)×100/128 %
 *   42 tensão (256A+B)/1000 · 44 lambda comandado (256A+B)×2/65536 · 10 MAF (256A+B)/100 g/s
 */
object ObdMap {
    private fun u8(b: Map<Int, ByteArray>, pid: Int, i: Int = 0): Int? =
        b[pid]?.let { if (it.size > i) it[i].toInt() and 0xFF else null }

    private fun sig(k: String, b: Map<Int, ByteArray>) = SIGNALS.firstOrNull { it.key == k }?.read(b)

    /** Sinal de 1 ou 2 bytes de um PID. */
    private fun p(key: String, name: String, unit: String, pid: Int, len: Int, dec: Int, prov: Boolean = false,
                  conv: (Int) -> Double?) = Signal(key, name, unit, pid, 0, len, dec, prov, conv = conv)

    val SIGNALS: List<Signal> = listOf(
        p("rpm", "Rotação", "rpm", 0x0C, 2, 0) { it / 4.0 },
        p("map", "Pressão coletor", "mbar", 0x0B, 1, 0) { it * 10.0 },
        p("agua", "Temp. motor", "°C", 0x05, 1, 0) { it - 40.0 },
        p("ar", "Temp. ar", "°C", 0x0F, 1, 0) { it - 40.0 },
        p("pedal", "Pedal acelerador", "%", 0x49, 1, 0) { it * 100.0 / 255 },
        p("pedal2", "Pedal pista 2", "%", 0x4A, 1, 0, true) { it * 100.0 / 255 },
        p("borb", "Borboleta", "%", 0x11, 1, 1) { it * 100.0 / 255 },
        p("borb_rel", "Borboleta relativa", "%", 0x45, 1, 1, true) { it * 100.0 / 255 },
        p("avanco", "Avanço ignição", "°", 0x0E, 1, 1) { it / 2.0 - 64 },
        p("carga", "Carga do motor", "%", 0x04, 1, 0) { it * 100.0 / 255 },
        // sonda de banda estreita: 0,1 V pobre … 0,9 V rica (igual ao Clio)
        p("lambda", "Sonda lambda", "V", 0x14, 1, 2) { it / 200.0 },
        p("lambda2", "Sonda traseira", "V", 0x15, 1, 2) { it / 200.0 },
        // correção curta no MESMO formato do PR035 do Clio (byte bruto, 128 = neutro): as médias e a saúde do motor
        // funcionam igual. A longa vem em %.
        p("corr", "Correção riqueza", "128 = neutro", 0x06, 1, 0) { it.toDouble() },
        p("corr_lt", "Correção longa (aprendida)", "%", 0x07, 1, 1) { (it - 128) * 100.0 / 128 },
        p("bat", "Bateria", "V", 0x42, 2, 1) { it / 1000.0 },
        p("maf", "Fluxo de ar (MAF)", "g/s", 0x10, 2, 1) { it / 100.0 },
        p("patm", "Pressão atmosférica", "mbar", 0x33, 1, 0) { it * 10.0 },
        p("comb", "Nível do tanque", "%", 0x2F, 1, 0) { it * 100.0 / 255 },
        p("etanol", "Etanol no combustível", "%", 0x52, 1, 0) { it * 100.0 / 255 },
        p("lambda_cmd", "Lambda pedido pela central", "λ", 0x44, 2, 2, true) { it * 2.0 / 65536 },
        // 03: estado do sistema de combustível (1 = malha aberta motor frio, 2 = malha fechada, 4 = malha aberta por
        // carga/desaceleração, 8 = malha aberta por falha, 16 = malha fechada com falha numa sonda)
        p("st_inj", "Malha fechada (sonda)", "1 = regulando / 0 = malha aberta", 0x03, 1, 0) {
            if (it and 0x12 != 0) 1.0 else 0.0
        },
        // marcha lenta: rotação baixa com o carro parado (a norma não tem esse estado)
        Signal("st_lenta", "Marcha lenta", "1 = sim", 0x0C, 0, 2, 0, true, conv = { null }, custom = lbl@{ b ->
            val rpm = (u8(b, 0x0C) ?: return@lbl null) * 64.0 + (u8(b, 0x0C, 1) ?: 0) / 4.0
            val v = u8(b, 0x0D)
            if (rpm in 500.0..1100.0 && (v == null || v == 0)) 1.0 else 0.0
        }),
    )

    /** PIDs que o app sabe usar (os outros que a central suportar são ignorados). */
    val WANT = listOf(0x0C, 0x0D, 0x0B, 0x11, 0x49, 0x14, 0x03, 0x06, 0x0E, 0x04, 0x10, 0x44,
        0x05, 0x0F, 0x07, 0x15, 0x42, 0x33, 0x2F, 0x52, 0x45, 0x4A)

    /** Lidos em toda volta (o resto a cada 4 voltas). */
    val FAST = setOf(0x0C, 0x0D, 0x0B, 0x11, 0x49, 0x14, 0x03, 0x06, 0x0E, 0x04, 0x10, 0x44)

    /** Velocidade da central (PID 0D, km/h). */
    fun speed(b: Map<Int, ByteArray>): Double? = u8(b, 0x0D)?.toDouble()

    /**
     * Corte de injeção na desaceleração: a central fica em "malha aberta por condição de condução" (03 = 4) e a sonda
     * cai para perto de 0 V (só ar). Sem sonda, usa o vácuo alto do coletor com o motor girando.
     * (Na aceleração forte o estado também é 4, mas aí a sonda fica rica e o coletor perto da atmosfera.)
     */
    fun fuelCut(b: Map<Int, ByteArray>): Boolean {
        val rpm = sig("rpm", b) ?: return false
        if (rpm <= 900) return false
        if (u8(b, 0x03) != 4) return false
        val lam = sig("lambda", b)
        if (lam != null) return lam < 0.2
        val map = sig("map", b) ?: return false
        return map < 300
    }

    fun closedLoop(b: Map<Int, ByteArray>) = sig("st_inj", b) == 1.0
}
