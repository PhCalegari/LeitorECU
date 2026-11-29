package br.leitorecu

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.sin

/** Canal de texto com o ELM327: envia um comando e espera o prompt '>'. */
abstract class Link {
    private val buf = StringBuilder()
    private val lock = Object()

    abstract val connected: Boolean
    protected abstract fun writeBytes(data: ByteArray)
    abstract fun close()

    protected fun onData(s: String) = synchronized(lock) {
        buf.append(s)
        lock.notifyAll()
    }

    protected fun wake() = synchronized(lock) { lock.notifyAll() }

    fun command(cmd: String, timeoutMs: Long): List<String> {
        synchronized(lock) { buf.setLength(0) }
        writeBytes((cmd + "\r").toByteArray(Charsets.US_ASCII))
        val deadline = System.currentTimeMillis() + timeoutMs
        val text: String
        synchronized(lock) {
            while (buf.indexOf(">") < 0) {
                if (!connected) throw IOException("Conexão Bluetooth perdida")
                val rem = deadline - System.currentTimeMillis()
                if (rem <= 0) break
                lock.wait(minOf(rem, 200))
            }
            text = buf.toString()
        }
        val lines = text.replace(">", "").replace("\u0000", "")
            .split(Regex("[\r\n]+")).map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        if (lines.isNotEmpty() && lines[0].replace(" ", "").equals(cmd.replace(" ", ""), true)) {
            lines.removeAt(0) // eco
        }
        return lines
    }
}

/** ELM327 Bluetooth LE (ex.: "OBDBLE": serviço FFF0, recebe em FFF1, envia em FFF2). */
@SuppressLint("MissingPermission")
class BleLink(private val ctx: Context, private val device: BluetoothDevice) : Link() {
    private var gatt: BluetoothGatt? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var noResponse = false
    @Volatile private var up = false
    @Volatile private var ready = CountDownLatch(1)
    @Volatile private var lastStatus = 0
    private val writeDone = Semaphore(0)

    override val connected get() = up

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            CommLog.add("  BLE: estado $newState, status $status")
            lastStatus = status
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                Thread.sleep(400)          // algumas multimídias perdem a descoberta se pedida na hora
                if (!g.discoverServices()) { CommLog.add("  BLE: descoberta de serviços não iniciou"); ready.countDown() }
            } else {
                up = false
                ready.countDown()
                wake()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            CommLog.add("  BLE: serviços (status $status): " + g.services.joinToString(" ") { sv ->
                sv.uuid.toString().substring(4, 8) + "[" + sv.characteristics.joinToString(",") { it.uuid.toString().substring(4, 8) } + "]"
            })
            val chars = g.services.flatMap { it.characteristics }
            val notifyMask = BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE
            val writeMask = BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
            val rx = pick(chars.filter { it.properties and notifyMask != 0 }, listOf("fff1", "ffe1"))
            val t = pick(chars.filter { it.properties and writeMask != 0 }, listOf("fff2", "ffe1"))
            if (rx == null || t == null) {
                CommLog.add("  BLE: não achei onde receber/enviar (não parece um ELM327)")
                ready.countDown(); return
            }
            CommLog.add("  BLE: recebe em ${rx.uuid.toString().substring(4, 8)}, envia em ${t.uuid.toString().substring(4, 8)}")
            tx = t
            noResponse = t.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
            g.setCharacteristicNotification(rx, true)
            val d = rx.getDescriptor(CCCD)
            if (d == null) {
                up = true; ready.countDown(); return
            }
            val v = if (rx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(d, v)
            } else {
                @Suppress("DEPRECATION")
                d.value = v
                @Suppress("DEPRECATION")
                g.writeDescriptor(d)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            CommLog.add("  BLE: notificações ligadas (status $status)")
            up = true
            ready.countDown()
        }

        @Deprecated("API < 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val v = c.value ?: return
            onData(String(v, Charsets.US_ASCII))
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            onData(String(value, Charsets.US_ASCII))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            writeDone.release()
        }
    }

    private fun pick(list: List<BluetoothGattCharacteristic>, pref: List<String>): BluetoothGattCharacteristic? {
        for (p in pref) list.firstOrNull { it.uuid.toString().lowercase().startsWith("0000$p") }?.let { return it }
        return list.firstOrNull()
    }

    /** Até 3 tentativas: o erro 133 (GATT_ERROR) do Android é comum na 1ª conexão BLE e some tentando de novo. */
    fun connect(): BleLink {
        for (n in 1..3) {
            CommLog.add("  BLE: conectando em ${device.address} (tentativa $n/3)")
            ready = CountDownLatch(1)
            lastStatus = 0
            gatt = if (Build.VERSION.SDK_INT >= 23)
                device.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
            else device.connectGatt(ctx, false, cb)
            if (ready.await(15, TimeUnit.SECONDS) && up) return this
            CommLog.add("  BLE: não conectou (status $lastStatus)")
            try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
            gatt = null
            Thread.sleep(1200)
        }
        close()
        throw IOException("Não foi possível conectar ao adaptador BLE (status $lastStatus). Ignição ligada? Outro app/celular conectado nele?")
    }

    override fun writeBytes(data: ByteArray) {
        val g = gatt ?: throw IOException("Sem conexão")
        val c = tx ?: throw IOException("Sem conexão")
        val type = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        var i = 0
        while (i < data.size) {
            val chunk = data.copyOfRange(i, minOf(i + 20, data.size))
            writeDone.drainPermits()
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, chunk, type)
            } else {
                c.writeType = type
                @Suppress("DEPRECATION")
                c.value = chunk
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
            writeDone.tryAcquire(1, TimeUnit.SECONDS)
            i += 20
        }
    }

    override fun close() {
        up = false
        try {
            gatt?.disconnect(); gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
        wake()
    }

    companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}

/** Link por fluxo de bytes (Bluetooth clássico e Wi-Fi): uma thread lê tudo o que chega. */
abstract class StreamLink : Link() {
    @Volatile protected var up = false
    override val connected get() = up
    protected var input: java.io.InputStream? = null
    protected var output: java.io.OutputStream? = null

    protected fun startReader() {
        up = true
        Thread {
            val buf = ByteArray(512)
            try {
                while (up) {
                    val n = input?.read(buf) ?: -1
                    if (n < 0) break
                    if (n > 0) onData(String(buf, 0, n, Charsets.US_ASCII))
                }
            } catch (_: Exception) {
            }
            up = false
            wake()
        }.apply { isDaemon = true; name = "elm-reader" }.start()
    }

    override fun writeBytes(data: ByteArray) {
        val o = output ?: throw IOException("Sem conexão")
        try { o.write(data); o.flush() } catch (e: Exception) { up = false; throw IOException("Conexão perdida") }
    }
}

/**
 * ELM327 Bluetooth CLÁSSICO (pareado nas configurações do Android, PIN 1234 ou 0000): o tipo mais comum nas
 * multimídias. Perfil serial (SPP); alguns clones só aceitam o canal 1 direto.
 */
@SuppressLint("MissingPermission")
class SppLink(private val device: BluetoothDevice) : StreamLink() {
    private var socket: android.bluetooth.BluetoothSocket? = null

    fun connect(adapter: android.bluetooth.BluetoothAdapter?): SppLink {
        try { adapter?.cancelDiscovery() } catch (_: Exception) {}
        val tries = listOf<() -> android.bluetooth.BluetoothSocket>(
            { device.createRfcommSocketToServiceRecord(SPP) },
            { device.createInsecureRfcommSocketToServiceRecord(SPP) },
            {
                device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    .invoke(device, 1) as android.bluetooth.BluetoothSocket
            },
        )
        var last: Exception? = null
        for (mk in tries) {
            var s: android.bluetooth.BluetoothSocket? = null
            try {
                s = mk()
                s.connect()
                socket = s; input = s.inputStream; output = s.outputStream
                startReader()
                return this
            } catch (e: Exception) {
                last = e
                try { s?.close() } catch (_: Exception) {}
            }
        }
        throw IOException("Não foi possível abrir o Bluetooth do adaptador (${last?.message ?: "erro"}). " +
                "Ele está pareado e ligado? Outro app está usando?")
    }

    override fun close() {
        up = false
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        wake()
    }

    companion object {
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}

/** ELM327 Wi-Fi (rede do adaptador, normalmente 192.168.0.10 porta 35000). */
class WifiLink(private val host: String, private val port: Int) : StreamLink() {
    private var socket: java.net.Socket? = null

    fun connect(): WifiLink {
        val s = java.net.Socket()
        try {
            s.connect(java.net.InetSocketAddress(host, port), 5000)
        } catch (e: Exception) {
            try { s.close() } catch (_: Exception) {}
            throw IOException("Adaptador Wi-Fi não respondeu em $host:$port. A multimídia está na rede do adaptador?")
        }
        s.tcpNoDelay = true
        socket = s; input = s.getInputStream(); output = s.getOutputStream()
        startReader()
        return this
    }

    override fun close() {
        up = false
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        wake()
    }
}

/** Simula a central SIM 32 do Clio (mesmo layout de bytes do carro real). */
class DemoLink(private val obd: Boolean = false) : Link() {
    private val t0 = System.currentTimeMillis()
    @Volatile private var open = true
    private var dtcs = "0133"
    override val connected get() = open
    override fun close() { open = false }

    override fun writeBytes(data: ByteArray) {
        Thread.sleep(if (obd) 35 else 60)
        // aceita também o pedido com o número de respostas no fim ("21A2 1" -> "21A2", "010C 1" -> "010C")
        val c = String(data, Charsets.US_ASCII).trim().uppercase().replace(Regex("^((21|01)[0-9A-F]{2}) +1$"), "$1")
            .replace(" ", "")
        onData((if (obd) obdResp(c) else resp(c)) + "\r\r>")
    }

    private fun hex(b: IntArray) = b.joinToString("") { "%02X".format(it and 0xFF) }

    /** Mapa de PIDs suportados (bit 31 = base+1), como a central responde ao 0100/0120/0140. */
    private fun bitmap(base: Int, pids: Set<Int>): String {
        var bits = 0L
        for (p in pids) if (p in base + 1..base + 32) bits = bits or (1L shl (32 - (p - base)))
        return "41%02X%08X".format(base, bits)
    }

    private val OBD_PIDS = setOf(0x03, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x11, 0x14, 0x15, 0x20,
        0x2F, 0x33, 0x40, 0x42, 0x44, 0x45, 0x49, 0x4A)

    /** Central OBD2 padrão em CAN (como um carro OBDBr-2, ex.: Logan 2015). */
    private fun obdResp(c: String): String {
        val t = (System.currentTimeMillis() - t0) / 1000.0
        val rev = max(0.0, sin(t / 5.0))
        val decel = sin(t / 5.0) < 0 && sin(t / 5.0) > -0.35   // logo depois de soltar: corte de injeção
        val rpm = if (decel) 1300 + (400 * (1 + sin(t / 5.0))).toInt() else (760 + 2400 * rev).toInt()
        val kmh = (rpm / 1000.0 * (if (rpm > 2000) 26.0 else 13.0)).toInt()
        fun r(pid: Int, vararg v: Int) = "41%02X".format(pid) + hex(v)
        return when {
            c == "ATZ" -> "ELM327 v1.5 (DEMO OBD2)"
            c == "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)"
            c.startsWith("AT") -> "OK"
            c == "0100" -> bitmap(0x00, OBD_PIDS)
            c == "0120" -> bitmap(0x20, OBD_PIDS)
            c == "0140" -> bitmap(0x40, OBD_PIDS)
            c == "010C" -> (rpm * 4).let { r(0x0C, it shr 8, it) }
            c == "010D" -> r(0x0D, kmh)
            c == "010B" -> r(0x0B, if (decel) 22 else (33 + 60 * rev).toInt())
            c == "0111" -> r(0x11, if (decel) 0 else (8 + 200 * rev * 0.4).toInt())
            c == "0149" -> r(0x49, if (decel) 38 else (38 + 160 * rev * 0.5).toInt())
            c == "014A" -> r(0x4A, if (decel) 19 else (19 + 80 * rev * 0.5).toInt())
            c == "0145" -> r(0x45, if (decel) 0 else (180 * rev * 0.4).toInt())
            c == "0114" -> r(0x14, if (decel) 8 else if (rev > 0.85) 170 else if ((t * 2).toInt() % 2 == 0) 30 else 160, 0x80)
            c == "0115" -> r(0x15, 140, 0xFF)
            c == "0103" -> r(0x03, if (decel || rev > 0.85) 4 else 2, 0)
            c == "0106" -> r(0x06, if (decel) 128 else 136)
            c == "0107" -> r(0x07, 131)
            c == "010E" -> r(0x0E, ((8 + 22 * rev + 64) * 2).toInt())
            c == "0104" -> r(0x04, if (decel) 15 else (60 + 180 * rev).toInt())
            c == "0105" -> r(0x05, (minOf(92.0, 70 + t / 6) + 40).toInt())
            c == "010F" -> r(0x0F, 36 + 40)
            c == "0142" -> 13900.let { r(0x42, it shr 8, it) }
            c == "0133" -> r(0x33, 92)
            c == "012F" -> r(0x2F, 150)
            c == "0144" -> (if (rev > 0.85) 29500 else 32768).let { r(0x44, it shr 8, it) }
            c.startsWith("01") -> "NO DATA"
            c == "03" -> "430101330000"
            c == "07" -> "470000"
            c == "04" -> { dtcs = "0000"; "44" }
            // VIN em vários quadros CAN: tamanho + "0:" "1:" "2:"
            c == "0902" -> "014\r0:49020139334C\r1:53524C30303046\r2:4A303030303031"
            c == "0904" -> "013\r0:490401323337\r1:31304430303030\r2:31000000000000"
            c == "090A" -> "017\r0:490A01454D53\r1:2D333132300000\r2:00000000000000"
            else -> "NO DATA"
        }
    }

    private fun resp(c: String): String {
        val t = (System.currentTimeMillis() - t0) / 1000.0
        val rev = max(0.0, sin(t / 5.0))                // acelera e solta em ciclos
        val rpm = (750 + 1900 * rev).toInt()
        return when {
            c == "ATZ" -> "ELM327 v1.5 (DEMO)"
            c == "ATDP" -> "AUTO, ISO 14230-4 (KWP FAST)"
            c.startsWith("AT") -> "OK"
            c == "0100" -> "410000000000"
            c.startsWith("01") -> "7F0112"
            c == "03" -> "43" + (dtcs + "00000000").take(12)
            c == "07" -> "47000000000000"
            c == "04" -> { dtcs = "0000"; "44" }
            c == "2180" -> "6180820053915204303031820040024600D450000203E2FF0000"
            c == "21A0" -> {
                val b = IntArray(24)
                val map = ((350 + 60 * rev - 103) / 0.0578125).toInt()
                b[12] = map shr 8; b[13] = map; hex(b).let { "61A0$it" }
            }
            c == "21A2" -> {
                val b = IntArray(22)
                b[0] = if (rev < 0.05) 0xF0 else 0x80   // pé levantado (bit 6), como no carro
                b[7] = rpm shr 8; b[8] = rpm
                b[2] = if (rev < 0.05) 0xD6 else 0x96
                b[11] = if ((t * 2).toInt() % 2 == 0) 15 else 80          // lambda oscilando
                b[13] = ((minOf(90.0, 70 + t / 6) + 40) / 0.625).toInt()  // água
                b[14] = ((46 + 40) / 0.625).toInt()                          // ar
                b[15] = ((13.7 - 8) / 0.032).toInt()                         // bateria
                b[16] = 138
                b[17] = 2; b[18] = 240                                         // PR041 = 752
                b[20] = (36 + 193 * rev * 0.4).toInt(); b[21] = b[20] + 2           // pistas do pedal
                "61A2" + hex(b)
            }
            c == "21A3" -> {
                val b = IntArray(24); b[15] = (36 + 193 * rev * 0.4).toInt(); b[18] = (32 + 10 * rev).toInt(); b[16] = 36; "61A3" + hex(b)
            }
            c == "21A4" -> {
                val b = IntArray(24)
                val inj = ((4.0 + 1.5 * rev) / 0.004).toInt()
                b[13] = inj shr 8; b[14] = inj
                b[15] = ((1.5 + 28 * rev + 23.625) / 0.375).toInt()
                "61A4" + hex(b)
            }
            c == "21A1" -> "61A1" + hex(IntArray(24))
            c.startsWith("21") -> "7F2112"
            else -> "?"
        }
    }
}
